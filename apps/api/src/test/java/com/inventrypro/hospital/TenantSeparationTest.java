package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * One hospital, signed in as its owner with every permission, tries every address of the system with the record numbers of another
 * hospital that has data in every module. It must be shown none of it and change none of it.
 */
class TenantSeparationTest extends HospitalTest {
    private static final String MARK = "Zqx7";

    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;

    private List<String> tables() {
        return jdbc.queryForList("SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE' WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id' ORDER BY 1", Map.of(), String.class);
    }

    /** What the other hospital holds, table by table. */
    private Map<String, String> held(long tenant) {
        Map<String, String> out = new TreeMap<>();
        for (String t : tables()) out.put(t, jdbc.queryForObject("SELECT COUNT(*) || ':' || COALESCE(md5(string_agg(md5(x::text), '' ORDER BY md5(x::text))), '') FROM " + t + " x WHERE tenant_id = :t", Map.of("t", tenant), String.class));
        return out;
    }

    private record Address(String method, String path) {}

    private List<Address> addresses(boolean read) {
        List<Address> out = new ArrayList<>();
        mappings.getHandlerMethods().forEach((info, h) -> {
            if (!h.getBeanType().getName().startsWith("com.inventrypro")) return;
            for (String p : info.getPatternValues()) {
                if (!p.startsWith("/api/") || p.startsWith("/api/platform") || p.startsWith("/api/public") || p.startsWith("/api/auth") || p.startsWith("/api/webhooks") || p.startsWith("/api/internal")) continue;
                for (RequestMethod m : info.getMethodsCondition().getMethods()) if (read == (m == RequestMethod.GET)) out.add(new Address(m.name(), p));
            }
        });
        return out;
    }

    @Test
    void one_hospital_can_never_read_or_change_another() throws Exception {
        Res made = post("/api/platform/demo-hospital", admin(), Map.of("password", "Show-Room-Secret-2027!"));
        assertStatus(made, 200);
        long a = made.body().path("tenant").path("id").asLong();
        // Every name and text of the first hospital that can be changed carries a mark nobody else has.
        for (Map<String, Object> c : jdbc.queryForList("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = current_schema() AND column_name IN ('full_name','name','title','patient_name','product_name','employee_name','description','notes','reason','label','test_name') AND table_name = ANY(string_to_array(:t, ',')) AND data_type = 'character varying' AND character_maximum_length >= 60",
                Map.of("t", String.join(",", tables())))) {
            try {
                jdbc.update("UPDATE " + c.get("table_name") + " SET " + c.get("column_name") + " = LEFT(" + c.get("column_name") + ", 50) || ' " + MARK + "' WHERE tenant_id = :t", Map.of("t", a));
            } catch (Exception permanent) {
                // Records that can never be rewritten keep their own words.
            }
        }
        List<String> names = jdbc.queryForList("SELECT DISTINCT full_name FROM patients WHERE tenant_id = :t", Map.of("t", a), String.class);
        assertThat(names).hasSizeGreaterThan(20).allMatch(n -> n.endsWith(MARK));

        Map<String, Long> sample = new LinkedHashMap<>();
        for (String t : tables()) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = :t AND column_name = 'id' AND data_type = 'bigint'", Map.of("t", t), Long.class) == 0) continue;
            Long id = jdbc.queryForObject("SELECT MAX(id) FROM " + t + " WHERE tenant_id = :t", Map.of("t", a), Long.class);
            if (id != null) sample.put(t, id);
        }
        assertThat(sample.size()).as("tables with data to try").isGreaterThan(100);
        Hospital b = hospital();
        TreeSet<Long> ids = new TreeSet<>(sample.values());
        String filters = "patientId=" + sample.get("patients") + "&employeeId=" + sample.get("employees") + "&departmentId=" + sample.get("departments") + "&warehouseId=" + sample.get("warehouses") + "&productId=" + sample.get("products") + "&branchId=" + sample.get("branches") + "&wardId=" + sample.get("wards")
                + "&from=" + TODAY.minusDays(20) + "&to=" + TODAY + "&date=" + TODAY + "&meal=LUNCH&month=" + TODAY + "&q=" + MARK;
        // The words searched for come back in no answer, so a mark in an answer is the other hospital's.
        int tried = 0;
        List<String> leaks = new ArrayList<>();
        for (Address x : addresses(true)) {
            List<String> paths = new ArrayList<>();
            if (!x.path().contains("{")) {
                paths.add(x.path());
                paths.add(x.path() + "?" + filters);
                paths.add(x.path() + "?from=" + TODAY.minusDays(20) + "&to=" + TODAY + "&meal=LUNCH");
            } else for (Long id : ids) paths.add(fill(x.path(), id));
            for (String p : paths) {
                tried++;
                var r = call(x.method(), p, b.owner, null).raw().getResponse();
                byte[] body = r.getContentAsByteArray();
                if (r.getStatus() / 100 == 5) leaks.add("failed " + r.getStatus() + " " + p);
                else if (r.getStatus() / 100 == 2 && new String(body, java.nio.charset.StandardCharsets.UTF_8).replace("\"" + MARK + "\"", "").contains(MARK)) leaks.add("shown " + p);
                else if (r.getStatus() / 100 == 2 && x.path().contains("{") && String.valueOf(r.getContentType()).matches(".*(pdf|image|octet|sheet).*") && !x.path().contains("/reports/")) leaks.add("file " + p);
            }
        }
        assertThat(leaks).isEmpty();
        assertThat(tried).isGreaterThan(3000);

        Map<String, String> before = held(a);
        Map<String, Object> body = new LinkedHashMap<>(Map.of("reason", "Trying another hospital", "note", "Trying another hospital", "status", "ACTIVE", "on", TODAY.toString(), "paidOn", TODAY.toString(), "approve", true, "amount", 1, "password", "Another-Hospital-1!", "body", "Trying", "receivedBy", "Somebody"));
        body.put("name", "Taken over");
        body.put("title", "Taken over");
        body.put("patientId", sample.get("patients"));
        body.put("employeeId", sample.get("employees"));
        TreeSet<Long> some = new TreeSet<>();
        for (String t : List.of("patients", "employees", "users", "payroll_runs", "staff_loans", "assets", "library_documents", "staff_tasks", "blood_requests", "blood_issues", "blood_units", "immunisations", "patient_bills", "patient_payments", "hmos", "hmo_claims", "encounters", "admissions", "appointments", "lab_items", "clinical_notes",
                "medication_lines", "patient_assignments", "patient_messages", "departments", "roles", "products", "warehouses", "purchase_orders", "approval_requests")) if (sample.get(t) != null) some.add(sample.get(t));
        for (Address x : addresses(false)) {
            if (!x.path().contains("{")) continue;
            for (Long id : some) {
                int s = call(x.method(), fill(x.path(), id), b.owner, body).status();
                if (s / 100 == 5) leaks.add("failed " + s + " " + x.method() + " " + fill(x.path(), id));
            }
        }
        Map<String, String> after = held(a);
        before.forEach((t, v) -> {
            if (!v.equals(after.get(t))) leaks.add("changed " + t);
        });
        assertThat(leaks).isEmpty();
        assertStatus(call("DELETE", "/api/platform/demo-hospital", admin(), null), 200);
    }

    private static String fill(String path, long id) {
        return path.replaceAll("\\{(type|kind|format|key|code|provider|entityType)(:[^/]*)?}", "PATIENT").replaceAll("\\{[^/]+?}", String.valueOf(id));
    }

    /** The database itself refuses too: every table that belongs to a hospital is behind row-level security, and every link stays inside it. */
    @Test
    void every_table_of_a_hospital_is_locked_to_it() {
        assertThat(jdbc.queryForList("SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_attribute x ON x.attrelid = c.oid AND x.attname = 'tenant_id' WHERE n.nspname = current_schema() AND c.relkind = 'r' AND (NOT c.relrowsecurity OR NOT EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))", Map.of(), String.class)).isEmpty();
        // A link between two tenant tables that leaves out the tenant could point at another hospital's record.
        assertThat(jdbc.queryForList("""
                SELECT k.conrelid::regclass || '.' || k.conname FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid JOIN pg_namespace n ON n.oid = c.relnamespace
                 WHERE k.contype = 'f' AND n.nspname = current_schema() AND k.confrelid <> 'tenants'::regclass AND array_length(k.conkey, 1) = 1
                   AND EXISTS (SELECT 1 FROM pg_attribute x WHERE x.attrelid = k.conrelid AND x.attname = 'tenant_id') AND EXISTS (SELECT 1 FROM pg_attribute x WHERE x.attrelid = k.confrelid AND x.attname = 'tenant_id')""", Map.of(), String.class)).isEmpty();
    }
}
