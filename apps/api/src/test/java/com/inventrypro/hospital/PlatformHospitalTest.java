package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PlatformHospitalTest extends HospitalTest {
    @Autowired DataSource source;

    @Test
    void theTwoProductsStayApart() throws Exception {
        Hospital h = hospital();
        Business b = register("STARTER");
        assertThat(h.get("owner", "/dashboard").status()).isEqualTo(200);
        assertThat(get("/api/hospital/dashboard", b.token()).code()).isEqualTo("WRONG_PRODUCT");
        assertThat(get("/api/sales", h.owner).code()).isEqualTo("WRONG_PRODUCT");
        // Plans belong to one product.
        assertThat(call("PUT", "/api/platform/tenants/" + h.id + "/plan", admin(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY", "reason", "Wrong one")).status()).isEqualTo(422);
        assertThat(call("PUT", "/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("HOSPITAL_STARTER"), "cycle", "MONTHLY", "reason", "Wrong one")).status()).isEqualTo(422);
        assertThat(post("/api/public/register", null, registration("Sneaky", UUID.randomUUID() + "@example.test", planId("HOSPITAL_STARTER"), "MONTHLY", OWNER_PASSWORD)).status()).isEqualTo(422);
        for (JsonNode p : get("/api/public/plans", null).body()) assertThat(p.path("code").asText()).doesNotStartWith("HOSPITAL");
        assertThat(get("/api/public/plans?product=HOSPITAL", null).body()).hasSize(3);
        // One hospital cannot reach another's records by guessing ids.
        Hospital other = hospital();
        long patient = h.made(h.post("owner", "/patients", Map.of("fullName", "Private Person")));
        assertStatus(other.get("owner", "/patients/" + patient), 404);
        assertThat(other.get("owner", "/patients?q=Private").body().path("total").asInt()).isZero();
        assertStatus(h.get("owner", "/staff"), 200);
        // Tenants never reach Super Admin.
        assertStatus(get("/api/platform/dashboard", h.owner), 403);
        assertStatus(call("PUT", "/api/platform/tenants/" + h.id + "/modules", h.owner, Map.of("modules", Map.of("HOSPITAL_LEAVE", true), "reason", "Mine")), 403);
    }

    @Test
    void theLifetimePlanIsHiddenAndOnlyASuperAdminGivesIt() throws Exception {
        Hospital h = hospital();
        long lifetime = planId("HOSPITAL_LIFETIME");
        String plan = "/api/platform/tenants/" + h.id + "/plan";
        for (JsonNode p : get("/api/public/plans?product=HOSPITAL", null).body()) assertThat(p.path("code").asText()).isNotEqualTo("HOSPITAL_LIFETIME");
        assertThat(get("/api/billing/plans", h.owner).body().toString()).doesNotContain("Lifetime");
        assertThat(post("/api/billing/checkout", h.owner, Map.of("planId", lifetime, "cycle", "MONTHLY")).code()).isEqualTo("PLAN_UNAVAILABLE");

        String mail = UUID.randomUUID() + "@inventrypro.test", first = "Billing-First-7731", then = "Billing-Second-8842";
        assertStatus(post("/api/platform/admins", admin(), Map.of("email", mail, "fullName", "Bill Staff", "role", "BILLING", "temporaryPassword", first)), 200);
        String t = post("/api/platform/auth/login", null, Map.of("email", mail, "password", first)).body().path("accessToken").asText();
        assertStatus(post("/api/platform/auth/password", t, Map.of("currentPassword", first, "newPassword", then)), 200);
        String billing = post("/api/platform/auth/login", null, Map.of("email", mail, "password", then)).body().path("accessToken").asText();
        assertThat(put(plan, billing, Map.of("planId", lifetime, "reason", "A favour")).code()).isEqualTo("SUPER_ADMIN_ONLY");
        assertStatus(put(plan, billing, Map.of("planId", planId("HOSPITAL_PROFESSIONAL"), "cycle", "MONTHLY", "reason", "Upgrade")), 200);

        assertStatus(put(plan, admin(), Map.of("planId", lifetime, "reason", "Founding hospital")), 200);
        Map<String, Object> s = jdbc.queryForMap("SELECT status, billing_cycle, price_amount, current_period_end FROM subscriptions WHERE tenant_id = :t", Map.of("t", h.id));
        assertThat(s.get("status")).isEqualTo("ACTIVE");
        assertThat(s.get("billing_cycle")).isEqualTo("LIFETIME");
        assertThat(s.get("current_period_end")).isNull();
        assertStatus(h.get("owner", "/reports/STAFF_REGISTER"), 200);
        assertThat(post("/api/platform/tenants/" + h.id + "/extend", admin(), Map.of("trial", false, "endsOn", TODAY.plusDays(40).toString(), "reason", "No need")).status()).isEqualTo(422);
    }

    @Test
    void modulesSuspensionExpiryAndPaymentAreControlledByThePlatform() throws Exception {
        Hospital h = hospital();
        String admin = admin(), base = "/api/platform/tenants/" + h.id;
        assertStatus(put(base + "/modules", admin, Map.of("modules", Map.of("HOSPITAL_DISPENSING", false), "reason", "Not agreed")), 200);
        assertThat(h.post("owner", "/patients", Map.of("fullName", "A B")).code()).isEqualTo("FEATURE_NOT_IN_PLAN");
        Map<String, Object> back = new HashMap<>();
        back.put("HOSPITAL_DISPENSING", null);
        assertStatus(put(base + "/modules", admin, Map.of("modules", back, "reason", "Agreed")), 200);
        h.made(h.post("owner", "/patients", Map.of("fullName", "A B")));

        jdbc.update("UPDATE subscriptions SET status = 'EXPIRED' WHERE tenant_id = :t", Map.of("t", h.id));
        assertThat(h.post("owner", "/patients", Map.of("fullName", "C D")).status()).isEqualTo(402);
        assertThat(h.get("owner", "/patients").body().path("total").asInt()).isEqualTo(1);
        assertStatus(h.get("owner", "/reports/STAFF_REGISTER/export?format=csv"), 200);
        Res pay = post(base + "/manual-payment", admin, Map.of("amount", 1, "reference", "TRF-1", "channel", "BANK_TRANSFER"));
        assertThat(pay.status()).as("A payment that does not match an invoice is refused").isEqualTo(422);
        assertStatus(post(base + "/extend", admin, Map.of("trial", false, "endsOn", TODAY.plusDays(40).toString(), "reason", "Paid by transfer")), 200);
        h.made(h.post("owner", "/patients", Map.of("fullName", "C D")));

        assertStatus(post(base + "/suspend", admin, Map.of("reason", "Test")), 200);
        assertThat(h.get("owner", "/dashboard").status()).isIn(401, 403);
        assertStatus(post(base + "/reactivate", admin, Map.of("reason", "Test")), 200);
        assertThat(get(base + "/setup", admin).body().path("counts").path("patients").asInt()).isEqualTo(2);
        assertStatus(put(base + "/details", admin, Map.of("name", "Renamed Hospital", "hospitalType", "CLINIC", "phone", "+234 801 234 5678", "email", "new@staff.test", "addressLine", "2 New Road", "country", "NG", "timezone", "Africa/Lagos")), 200);
        assertThat(get(base, admin).body().path("tenant").path("name").asText()).isEqualTo("Renamed Hospital");
    }

    @Test
    void administratorsAreInvitedAndOwnersReplaced() throws Exception {
        Hospital h = hospital();
        String base = "/api/platform/tenants/" + h.id + "/users", mail = "second." + h.key + "@staff.test";
        Res r = post(base, admin(), Map.of("fullName", "Second Owner", "email", mail, "owner", true, "reason", "Board decision"));
        assertStatus(r, 201);
        long user = r.body().path("id").asLong();
        assertThat(jdbc.queryForMap("SELECT status, is_owner, password_hash FROM users WHERE id = :u", Map.of("u", user))).containsEntry("status", "INVITED").containsEntry("is_owner", true).containsEntry("password_hash", null);
        assertThat(post(base + "/" + user + "/status", admin(), Map.of("active", false, "reason", "Mistake")).code()).isEqualTo("OWNER_ACCOUNT");
        assertThat(get("/api/platform/people?owners=true&product=HOSPITAL&q=" + mail, admin()).body().path("total").asInt()).isEqualTo(1);
        // Workflow support, on the record in both logs.
        assertStatus(post("/api/platform/tenants/" + h.id + "/workflows/starter?type=REQUISITION", admin(), null), 200);
        assertThat(get("/api/platform/tenants/" + h.id + "/workflows", admin()).body().path("workflows")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_audit_logs WHERE tenant_id = :t AND action = 'WORKFLOW_SUPPORT'", Map.of("t", h.id), Long.class)).isEqualTo(1);
    }

    @Test
    void theDemoHospitalIsCompleteResettableAndEveryReportRuns() throws Exception {
        Hospital real = hospital();
        real.made(real.post("owner", "/patients", Map.of("fullName", "Real Person")));
        String password = "Sample-Tour-Password-26";
        java.math.BigDecimal before = hospitalMrr();
        assertThat(post("/api/platform/demo-hospital", admin(), Map.of("password", "short")).status()).isEqualTo(400);
        Res made = post("/api/platform/demo-hospital", admin(), Map.of("password", password));
        assertStatus(made, 200);
        long id = made.body().path("tenant").path("id").asLong();
        assertThat(count("employees", id)).isEqualTo(28);
        for (String t : List.of("attendance_records", "shift_assignments", "leave_requests", "dispensings", "stock_movements", "suppliers", "purchase_requisitions", "supplier_quotations", "purchase_orders", "goods_receipts",
                "supplier_invoices", "approval_actions", "expense_requests", "notifications", "audit_logs")) assertThat(count(t, id)).as(t).isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_transactions WHERE tenant_id = :t", Map.of("t", id), Long.class)).as("no invented payments").isZero();
        assertThat(jdbc.queryForObject("SELECT string_agg(DISTINCT status, ',' ORDER BY status) FROM purchase_requisitions WHERE tenant_id = :t", Map.of("t", id), String.class)).isEqualTo("ORDERED,REJECTED,RETURNED,SUBMITTED");
        String owner = login("owner@demo-hospital.example", password);
        assertThat(get("/api/auth/me", owner).body().path("demo").asBoolean()).isTrue();
        assertStatus(get("/api/hospital/dashboard", owner), 200);
        JsonNode reports = get("/api/hospital/reports", owner).body();
        assertThat(reports).hasSize(20);
        for (JsonNode k : reports) {
            String path = "/api/hospital/reports/" + k.path("key").asText();
            Res r = get(path + "?from=" + TODAY.minusDays(20) + "&to=" + TODAY.plusDays(30), owner);
            assertStatus(r, 200);
            assertThat(r.body().path("rows")).as(path).isNotEmpty();
            for (String f : List.of("csv", "xlsx", "pdf")) {
                Res x = get(path + "/export?format=" + f + "&from=" + TODAY.minusDays(20) + "&to=" + TODAY.plusDays(30), owner);
                assertThat(x.raw().getResponse().getStatus()).as(path + " " + f).isEqualTo(200);
                assertThat(x.raw().getResponse().getContentAsByteArray().length).isGreaterThan(50);
            }
        }
        // Each person sees their own part; nothing fails for want of a permission.
        for (String who : List.of("admin", "hr", "nursing", "pharmacy", "store", "procurement", "accounts", "auditor", "nurse")) {
            String t = login(who + "@demo-hospital.example", password);
            assertStatus(get("/api/hospital/dashboard", t), 200);
            assertStatus(get("/api/hospital/approvals/inbox", t), 200);
        }
        Res again = post("/api/platform/demo-hospital", admin(), Map.of("password", password));
        assertStatus(again, 200);
        assertThat(again.body().path("tenant").path("id").asLong()).isNotEqualTo(id);
        assertThat(count("audit_logs", id)).isZero();
        assertThat(real.get("owner", "/patients").body().path("total").asInt()).isEqualTo(1);
        // Demo money never reaches the platform's figures.
        assertThat(hospitalMrr()).isEqualByComparingTo(before);
        assertStatus(call("DELETE", "/api/platform/demo-hospital", admin(), null), 200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenants WHERE is_demo", Map.of(), Long.class)).isZero();
    }

    private java.math.BigDecimal hospitalMrr() throws Exception {
        for (JsonNode p : get("/api/platform/dashboard", admin()).body().path("products")) if ("HOSPITAL".equals(p.path("product").asText())) return p.path("mrr").decimalValue();
        throw new AssertionError("No hospital figures");
    }

    private long count(String table, long tenant) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE tenant_id = :t", Map.of("t", tenant), Long.class);
    }

    @Test
    void demoRequestsReachTheAdministratorsOnce() throws Exception {
        String mail = "ask-" + UUID.randomUUID() + "@clinic.test";
        for (int i = 0; i < 2; i++) assertStatus(post("/api/public/demo-requests", null, Map.of("fullName", "Dr Ask", "organisation", "Clinic", "email", mail, "staffCount", "26-100")), 201);
        int seen = 0;
        for (JsonNode d : get("/api/platform/demo-requests", admin()).body()) if (mail.equals(d.path("email").asText())) seen++;
        assertThat(seen).isEqualTo(1);
    }

    /** The second wall: a database user who is not the owner sees only the tenant it names, whatever the query forgets. */
    @Test
    void rowLevelSecurityHidesOtherTenants() throws Exception {
        Hospital a = hospital(), b = hospital();
        a.made(a.post("owner", "/patients", Map.of("fullName", "Patient of A")));
        b.made(b.post("owner", "/patients", Map.of("fullName", "Patient of B")));
        String role = "rls_probe_" + UUID.randomUUID().toString().substring(0, 8), schema = jdbc.queryForObject("SELECT current_schema()", Map.of(), String.class);
        jdbc.getJdbcOperations().execute("CREATE ROLE " + role + " NOLOGIN");
        jdbc.getJdbcOperations().execute("GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        jdbc.getJdbcOperations().execute("GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA " + schema + " TO " + role);
        try (Connection c = source.getConnection(); var s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("SET LOCAL ROLE " + role);
            try (var r = s.executeQuery("SELECT COUNT(*) FROM patients")) {
                r.next();
                assertThat(r.getInt(1)).as("no tenant named").isZero();
            }
            s.execute("SELECT set_config('inventrypro.tenant_id', '" + a.id + "', true)");
            try (var r = s.executeQuery("SELECT string_agg(full_name, ',') FROM patients")) {
                r.next();
                assertThat(r.getString(1)).isEqualTo("Patient of A");
            }
            for (String t : List.of("dispensings", "attendance_records", "approval_requests", "employees", "users")) {
                try (var r = s.executeQuery("SELECT COUNT(*) FROM " + t + " WHERE tenant_id = " + b.id)) {
                    r.next();
                    assertThat(r.getInt(1)).as(t).isZero();
                }
            }
            c.rollback();
        } finally {
            jdbc.getJdbcOperations().execute("DROP OWNED BY " + role);
            jdbc.getJdbcOperations().execute("DROP ROLE " + role);
        }
    }
}
