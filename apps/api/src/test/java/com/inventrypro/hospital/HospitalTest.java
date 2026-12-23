package com.inventrypro.hospital;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A hospital set up the way InventryPro sets one up, with staff who sign in for themselves. */
abstract class HospitalTest extends IntegrationTest {
    protected static final String STAFF_PASSWORD = "Ward-Round-Password-26!";
    protected static final double LAT = 6.4541, LNG = 3.3947;
    protected static final LocalDate TODAY = LocalDate.now(ZoneId.of("Africa/Lagos"));

    protected final class Hospital {
        final long id;
        final String owner;
        final Map<String, String> token = new HashMap<>();
        final Map<String, Long> user = new HashMap<>();
        final Map<String, Long> employee = new HashMap<>();
        final Map<String, Long> department = new HashMap<>();
        final Map<String, Long> role = new HashMap<>();
        final String key = UUID.randomUUID().toString().substring(0, 6);
        long branch;
        long store;

        Hospital(long id, String owner) {
            this.id = id;
            this.owner = owner;
        }

        String t(String who) {
            return "owner".equals(who) ? owner : token.get(who);
        }

        Res get(String who, String path) throws Exception {
            return HospitalTest.this.get("/api/hospital" + path, t(who));
        }

        Res post(String who, String path, Object body) throws Exception {
            return postOnce("/api/hospital" + path, t(who), body);
        }

        Res put(String who, String path, Object body) throws Exception {
            return HospitalTest.this.put("/api/hospital" + path, t(who), body);
        }

        long made(Res r) {
            if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
            return r.body().path("id").asLong();
        }

        /** A member of staff with an account and a changed password, signed in. */
        void hire(String who, String dep, String roleCode) throws Exception {
            String email = who + "." + key + "@staff.test";
            Map<String, Object> e = new LinkedHashMap<>(Map.of("fullName", "Staff " + who, "departmentId", department.get(dep), "branchId", branch, "email", email));
            long id = made(post("owner", "/staff", Map.of("employee", e, "account", Map.of("roleIds", List.of(role.get(roleCode)), "temporaryPassword", "Temporary-Pass-2026"))));
            employee.put(who, id);
            user.put(who, jdbc.queryForObject("SELECT user_id FROM employees WHERE id = :id", Map.of("id", id), Long.class));
            String first = login(email, "Temporary-Pass-2026");
            assertStatus(HospitalTest.this.post("/api/auth/password/change", first, Map.of("currentPassword", "Temporary-Pass-2026", "newPassword", STAFF_PASSWORD)), 200);
            token.put(who, login(email, STAFF_PASSWORD));
        }

        void head(String dep, String who) throws Exception {
            made(put("owner", "/departments/" + department.get(dep), Map.of("code", dep, "name", dep, "headEmployeeId", employee.get(who), "status", "ACTIVE")));
        }

        long item(String name, String supplyType, boolean batch, long cost) throws Exception {
            JsonNode o = get("owner", "/stock/options").body();
            long cat = 0, unit = 0;
            for (JsonNode c : o.path("categories")) if (supplyType.equals(c.path("supplyType").asText())) cat = c.path("id").asLong();
            for (JsonNode u : o.path("units")) if ("TAB".equals(u.path("code").asText())) unit = u.path("id").asLong();
            return made(post("owner", "/stock/items", Map.of("name", name, "categoryId", cat, "unitId", unit, "unitCost", cost, "reorderLevel", 10, "trackBatch", batch)));
        }

        void open(long item, int quantity, String batch, LocalDate expiry) throws Exception {
            Map<String, Object> l = new LinkedHashMap<>(Map.of("productId", item, "quantity", quantity));
            if (batch != null) l.putAll(Map.of("batchNo", batch, "expiryDate", expiry.toString()));
            made(post("owner", "/stock/opening", Map.of("warehouseId", store, "lines", List.of(l))));
        }

        BigDecimal held(long item) {
            return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :t AND product_id = :p", Map.of("t", id, "p", item), BigDecimal.class);
        }
    }

    protected String login(String email, String password) throws Exception {
        Res r = post("/api/auth/login", null, Map.of("email", email, "password", password));
        assertStatus(r, 200);
        return r.body().path("accessToken").asText();
    }

    protected Map<String, Object> wizard(String name, String ownerEmail) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("hospital", Map.of("name", name, "hospitalType", "GENERAL", "phone", "+234 801 234 5678", "email", ownerEmail, "addressLine", "1 Clinic Road", "city", "Lagos", "state", "Lagos", "country", "NG", "timezone", "Africa/Lagos"));
        f.put("owner", Map.of("fullName", "Olu Owner", "email", ownerEmail));
        f.put("planId", planId("HOSPITAL_ENTERPRISE"));
        f.put("billingCycle", "MONTHLY");
        f.put("start", "TRIAL");
        f.put("endsOn", TODAY.plusDays(30).toString());
        f.put("startReason", "Pilot");
        f.put("departments", List.of(Map.of("code", "WARD", "name", "Ward"), Map.of("code", "PHARM", "name", "Pharmacy"), Map.of("code", "OFFICE", "name", "Office")));
        f.put("locations", List.of(Map.of("name", "Main gate", "latitude", LAT, "longitude", LNG, "radiusM", 150)));
        return f;
    }

    /** The owner joins through the emailed invitation, as a real owner would. */
    protected Hospital hospital() throws Exception {
        String email = "hospital-owner-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
        Res r = post("/api/platform/hospitals", admin(), wizard("Test Hospital " + email.substring(15, 23), email));
        assertStatus(r, 201);
        long id = r.body().path("tenantId").asLong();
        String mail = jdbc.queryForObject("SELECT html_body FROM email_outbox WHERE to_address = :e ORDER BY id DESC LIMIT 1", Map.of("e", email), String.class);
        Matcher m = Pattern.compile("token=([A-Za-z0-9_-]+)").matcher(mail);
        if (!m.find()) throw new AssertionError("No invitation link in: " + mail);
        assertStatus(post("/api/auth/password/reset", null, Map.of("token", m.group(1), "password", OWNER_PASSWORD)), 200);
        Hospital h = new Hospital(id, login(email, OWNER_PASSWORD));
        h.branch = jdbc.queryForObject("SELECT id FROM branches WHERE tenant_id = :t", Map.of("t", id), Long.class);
        h.store = jdbc.queryForObject("SELECT id FROM warehouses WHERE tenant_id = :t", Map.of("t", id), Long.class);
        jdbc.query("SELECT id, code FROM departments WHERE tenant_id = :t", Map.of("t", id), rs -> {
            h.department.put(rs.getString(2), rs.getLong(1));
        });
        jdbc.query("SELECT id, code FROM roles WHERE tenant_id = :t", Map.of("t", id), rs -> {
            h.role.put(rs.getString(2), rs.getLong(1));
        });
        return h;
    }
}
