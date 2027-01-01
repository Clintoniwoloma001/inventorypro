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
        assertThat(count("employees", id)).isEqualTo(46);
        assertThat(made.body().path("clinical").asBoolean()).isTrue();
        assertThat(post("/api/platform/demo-hospital/clinic", admin(), Map.of("password", password)).code()).isEqualTo("ALREADY_ADDED");
        clinicalWeek(id, password);
        for (String t : List.of("attendance_records", "shift_assignments", "leave_requests", "dispensings", "stock_movements", "suppliers", "purchase_requisitions", "supplier_quotations", "purchase_orders", "goods_receipts",
                "supplier_invoices", "approval_actions", "expense_requests", "notifications", "audit_logs")) assertThat(count(t, id)).as(t).isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_transactions WHERE tenant_id = :t", Map.of("t", id), Long.class)).as("no invented payments").isZero();
        assertThat(jdbc.queryForObject("SELECT string_agg(DISTINCT status, ',' ORDER BY status) FROM purchase_requisitions WHERE tenant_id = :t", Map.of("t", id), String.class)).isEqualTo("ORDERED,REJECTED,RETURNED,SUBMITTED");
        String owner = login("owner@demo-hospital.example", password);
        // An expired batch is there to be seen, marked as expired and left out of what can be given.
        JsonNode metformin = get("/api/hospital/stock?q=Metformin", owner).body().path("items").path(0);
        assertThat(metformin.path("expiredQuantity").asInt()).isEqualTo(180);
        assertThat(metformin.path("daysLeft").asInt()).isPositive();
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
        // Lateness reaches the payroll waiting for the owner, and maternity and fertility have every stage to show.
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(l.lateness), 0) FROM payroll_lines l JOIN payroll_runs r ON r.id = l.run_id WHERE l.tenant_id = :t AND r.status = 'DRAFT'", Map.of("t", id), java.math.BigDecimal.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lateness_penalties WHERE tenant_id = :t AND method = 'LEAVE' AND leave_type_id IS NOT NULL", Map.of("t", id), Long.class)).isPositive();
        JsonNode jobs = get("/api/hospital/recruitment/jobs", owner).body().path("jobs"), nurses = get("/api/hospital/recruitment/applications?q=Cole", owner).body();
        assertThat(jobs).hasSize(2);
        assertThat(nurses.path(0).path("matchPercent").asInt()).isEqualTo(100);
        assertThat(nurses.path(0).path("stage").asText()).isEqualTo("INTERVIEW");
        String midwife = login("midwife@demo-hospital.example", password), embryologist = login("embryologist@demo-hospital.example", password);
        assertThat(get("/api/hospital/maternity", midwife).body()).hasSize(4);
        assertThat(get("/api/hospital/maternity?show=LABOUR", midwife).body()).hasSize(1);
        assertThat(get("/api/hospital/fertility?show=CYCLE", embryologist).body()).hasSize(2);
        assertThat(get("/api/hospital/fertility/store", embryologist).body()).hasSize(3);
        // Each person sees their own part; nothing fails for want of a permission.
        for (String who : List.of("admin", "hr", "nursing", "pharmacy", "store", "procurement", "accounts", "auditor", "nurse", "midwife", "fertility", "embryologist")) {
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

    /** The demo's clinical week: every feature has something to show, and its stock adds up like anybody else's. */
    private void clinicalWeek(long id, String password) throws Exception {
        for (String t : List.of("encounters", "admissions", "clinical_notes", "observations", "diagnoses", "medication_lines", "medication_administrations", "medication_losses", "lab_results", "lab_controls", "order_reports", "procedures", "stock_usages", "handovers", "escalations", "day_reports", "stock_variances",
                "variance_explanations", "clock_out_exceptions", "appointments", "appointment_waitlist", "patient_access_grants")) assertThat(count(t, id)).as(t).isPositive();
        String doctor = login("doctor@demo-hospital.example", password), desk = login("frontdesk@demo-hospital.example", password), admin = login("admin@demo-hospital.example", password);
        java.util.Set<String> kinds = new java.util.HashSet<>();
        for (JsonNode p : get("/api/hospital/clinical/board", admin).body().path("patients")) kinds.add(p.path("category").asText());
        assertThat(kinds).contains("INPATIENT", "OUTPATIENT", "EMERGENCY", "IN_THEATRE", "POST_THEATRE");
        assertThat(get("/api/hospital/clinical/board?referred=true", admin).body().path("patients").size()).isGreaterThanOrEqualTo(3);
        assertThat(get("/api/hospital/appointments/need-time", desk).body().size()).isEqualTo(2);
        java.util.Set<String> states = new java.util.HashSet<>(jdbc.queryForList("SELECT DISTINCT status FROM stock_variances WHERE tenant_id = :t", Map.of("t", id), String.class));
        assertThat(states).contains("OPEN", "EXPLANATION_REQUESTED", "RESOLVED");
        // Shelf by shelf, the ledger and the balances agree, nothing is below zero, and doses never outrun what was supplied.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT product_id, warehouse_id, SUM(quantity) AS q FROM stock_movements WHERE tenant_id = :t GROUP BY 1, 2) m FULL JOIN (SELECT product_id, warehouse_id, quantity AS q FROM stock_balances WHERE tenant_id = :t) b USING (product_id, warehouse_id) WHERE COALESCE(m.q, 0) <> COALESCE(b.q, 0) OR COALESCE(b.q, 0) < 0", Map.of("t", id), Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dispensing_lines l WHERE l.tenant_id = :t AND l.original_line_id IS NULL AND l.quantity < (SELECT COALESCE(SUM(u.quantity), 0) FROM medication_uses u WHERE u.tenant_id = l.tenant_id AND u.dispensing_line_id = l.id)", Map.of("t", id), Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements m WHERE m.tenant_id = :t AND m.source_type = 'DISPENSING' GROUP BY m.source_id, m.source_line_id, m.batch_no ORDER BY 1 DESC LIMIT 1", Map.of("t", id), Long.class)).as("one movement for one dispensed line").isEqualTo(1);
        for (String path : List.of("/clinical/analytics?step=day", "/clinical/quality", "/clinical/usage/analysis", "/clinical/home", "/clinical/rules", "/clinical/people?can=clinical.consult", "/accountability/centre", "/accountability/management?from=" + TODAY.minusDays(7) + "&to=" + TODAY)) assertStatus(get("/api/hospital" + path, admin), 200);
        for (String f : List.of("xlsx", "pdf")) assertThat(get("/api/hospital/accountability/management/file?format=" + f + "&from=" + TODAY.minusDays(7) + "&to=" + TODAY, admin).raw().getResponse().getStatus()).isEqualTo(200);
        assertThat(get("/api/hospital/clinical/rules", desk).status()).isEqualTo(403);
        Map<String, Object> rules = new java.util.HashMap<>(Map.of("restrictCharts", true, "administrationChecks", "Right patient", "overdueDoseMinutes", 45, "missedDoseMinutes", 240, "highVarianceValue", 20000, "waitlistEnabled", true, "bookingWindowDays", 60, "bookingNoticeMinutes", 120));
        assertThat(call("PUT", "/api/hospital/clinical/rules", admin, rules).body().path("overdueDoseMinutes").asInt()).isEqualTo(45);
        rules.put("overdueDoseMinutes", 1);
        assertStatus(call("PUT", "/api/hospital/clinical/rules", admin, rules), 400);
        // A new store: the department's staff work from it, and it closes only when it is empty.
        Res store = post("/api/hospital/stock/stores", admin, Map.of("name", "Night cupboard"));
        assertStatus(store, 200);
        assertThat(post("/api/hospital/stock/stores", admin, Map.of("name", "night cupboard")).code()).isEqualTo("NAME_IN_USE");
        assertStatus(call("PUT", "/api/hospital/stock/stores/" + store.body().asLong(), admin, Map.of("name", "Night cupboard", "status", "INACTIVE")), 200);
        long pharmacy = jdbc.queryForObject("SELECT id FROM warehouses WHERE tenant_id = :t AND name = 'Pharmacy store'", Map.of("t", id), Long.class);
        assertThat(call("PUT", "/api/hospital/stock/stores/" + pharmacy, admin, Map.of("name", "Pharmacy store", "status", "INACTIVE")).code()).isEqualTo("STORE_HAS_STOCK");
        assertStatus(post("/api/hospital/stock/stores", doctor, Map.of("name", "Mine")), 403);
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
