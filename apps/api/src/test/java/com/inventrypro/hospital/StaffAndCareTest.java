package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Accounts made by the hospital and by InventryPro, who may see and change a patient's record, and papers sent to patients. */
class StaffAndCareTest extends HospitalTest {
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private void refused(Res r, String code) {
        assertThat(r.code()).as(String.valueOf(r.body())).isEqualTo(code);
    }

    private String firstSignIn(String email, String temporary, String chosen) throws Exception {
        String t = login(email, temporary);
        assertThat(get("/api/auth/me", t).body().path("user").path("mustChangePassword").asBoolean()).isTrue();
        assertThat(get("/api/hospital/dashboard", t).status()).as("nothing opens before the password is changed").isEqualTo(403);
        ok(post("/api/auth/password/change", t, m("currentPassword", temporary, "newPassword", chosen)));
        return login(email, chosen);
    }

    @Test
    void owners_administrators_and_inventrypro_make_staff_accounts_and_reset_passwords() throws Exception {
        Hospital h = hospital();
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("desk", "OFFICE", "FRONT_DESK");
        String mail = "new.doctor." + h.key + "@staff.test";
        Map<String, Object> f = m("fullName", "Dr New", "email", mail, "jobTitle", "Medical officer", "departmentId", h.department.get("WARD"), "roleIds", List.of(h.role.get("DOCTOR")), "allBranches", false, "branchIds", List.of(h.branch), "temporaryPassword", "First-Secret-2027");
        assertStatus(h.post("desk", "/accounts", f), 403);
        long user = h.made(h.post("admin", "/accounts", f));
        assertThat(jdbc.queryForObject("SELECT job_title FROM employees WHERE user_id = :u AND tenant_id = :t", Map.of("u", user, "t", h.id), String.class)).isEqualTo("Medical officer");
        String doctor = firstSignIn(mail, "First-Secret-2027", "Chosen-By-Doctor-1!");
        ok(get("/api/hospital/clinical/queue", doctor));

        ok(post("/api/users/" + user + "/password", h.t("admin"), m("password", "Second-Secret-2027")));
        assertThat(get("/api/hospital/dashboard", doctor).status()).as("signed out everywhere").isEqualTo(401);
        firstSignIn(mail, "Second-Secret-2027", "Chosen-By-Doctor-2!");
        ok(post("/api/users/" + user + "/password-link", h.owner, null));
        assertStatus(post("/api/users/" + user + "/password", h.t("desk"), m("password", "Third-Secret-2027")), 403);
        long ownerId = jdbc.queryForObject("SELECT id FROM users WHERE tenant_id = :t AND is_owner", Map.of("t", h.id), Long.class);
        refused(post("/api/users/" + ownerId + "/password", h.t("admin"), m("password", "Third-Secret-2027")), "OWNER_ACCOUNT");

        // InventryPro, in any hospital.
        String base = "/api/platform/tenants/" + h.id;
        assertThat(ok(get(base + "/access-options", admin())).path("roles").size()).isGreaterThan(10);
        String nurseMail = "new.nurse." + h.key + "@staff.test";
        long nurse = ok(post(base + "/staff", admin(), m("account", m("fullName", "Nurse New", "email", nurseMail, "roleIds", List.of(h.role.get("NURSE")), "allBranches", true, "temporaryPassword", "Platform-Secret-1"), "reason", "Asked by the owner"))).path("id").asLong();
        firstSignIn(nurseMail, "Platform-Secret-1", "Chosen-By-Nurse-1!");
        ok(post(base + "/users/" + nurse + "/password", admin(), m("password", "Platform-Secret-2", "reason", "Forgot it")));
        firstSignIn(nurseMail, "Platform-Secret-2", "Chosen-By-Nurse-2!");
        ok(put(base + "/staff/" + nurse, admin(), m("access", m("fullName", "Nurse New", "roleIds", List.of(h.role.get("LAB_SCIENTIST")), "allBranches", false, "branchIds", List.of(h.branch), "status", "ACTIVE"), "reason", "Moved to the laboratory")));
        refused(post(base + "/users/" + ownerId + "/password", admin(), m("password", "Platform-Secret-3", "reason", "Not allowed")), "OWNER_ACCOUNT");
        ok(post(base + "/users/" + ownerId + "/password", admin(), m("reason", "Lost the password")));
        assertStatus(post(base + "/staff", h.owner, m("account", f, "reason", "Mine")), 403);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND (summary LIKE '%Secret%')", Map.of("t", h.id), Long.class)).as("no password in the log").isZero();
        // Another hospital's administrator cannot touch them.
        Hospital other = hospital();
        assertStatus(post("/api/users/" + user + "/password", other.owner, m("password", "Third-Secret-2027")), 404);
    }

    @Test
    void doctors_and_nurses_see_their_own_patients_and_change_only_what_they_wrote() throws Exception {
        Hospital h = hospital();
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("other", "WARD", "DOCTOR");
        long ada = h.made(h.post("desk", "/patients", m("fullName", "Ada Obi", "sex", "FEMALE", "dateOfBirth", "1988-04-12", "phone", "08031234567", "email", "ada@patient.test")));
        long ben = h.made(h.post("desk", "/patients", m("fullName", "Ben Musa", "sex", "MALE", "phone", "08037654321")));
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", ada, "complaint", "Fever", "sendTo", "DOCTOR", "clinicianId", h.employee.get("doctor"))));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", m()));
        ok(h.post("doctor", "/clinical/vitals", m("patientId", ada, "encounterId", visit, "readings", List.of(m("code", "TEMP", "value", 38.4)))));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Three days of fever"), "disposition", "OUTPATIENT", "diagnoses", List.of(m("title", "Fever", "certainty", "PROVISIONAL")))));

        assertThat(ok(h.get("doctor", "/patients")).path("total").asInt()).isEqualTo(1);
        assertThat(ok(h.get("other", "/patients")).path("total").asInt()).as("same department, not their patient").isZero();
        assertThat(ok(h.get("other", "/patients?q=Ada")).path("total").asInt()).isZero();
        assertThat(ok(h.get("owner", "/patients")).path("total").asInt()).isEqualTo(2);
        assertThat(ok(h.get("owner", "/patients?mine=true")).path("total").asInt()).isZero();
        refused(h.get("other", "/clinical/patients/" + ada + "/chart"), "CHART_RESTRICTED");
        refused(h.get("other", "/patients/" + ada), "CHART_RESTRICTED");
        assertStatus(h.get("admin", "/clinical/patients/" + ada + "/chart"), 403);

        // The front desk gives the patient to the other doctor, who then sees everything before them and changes none of it.
        refused(h.post("other", "/clinical/patients/" + ada + "/team", m("employeeId", h.employee.get("other"), "kind", "DOCTOR")), "NOT_YOUR_PATIENT");
        refused(h.post("desk", "/clinical/patients/" + ada + "/team", m("employeeId", h.employee.get("desk"), "kind", "DOCTOR")), "NOT_CLINICAL");
        long given = h.made(h.post("desk", "/clinical/patients/" + ada + "/team", m("employeeId", h.employee.get("other"), "kind", "DOCTOR", "reason", "Dr away")));
        assertThat(ok(h.get("other", "/clinical/patients/" + ada + "/timeline")).toString()).contains("Three days of fever");
        long note = jdbc.queryForObject("SELECT id FROM clinical_notes WHERE patient_id = :p", Map.of("p", ada), Long.class);
        refused(h.post("other", "/clinical/notes/" + note + "/amend", m("content", m("history", "Changed"), "reason", "I disagree with it")), "NOT_YOURS");
        refused(h.post("owner", "/clinical/notes/" + note + "/amend", m("content", m("history", "Changed"), "reason", "I disagree with it")), "NOT_YOURS");
        long temp = jdbc.queryForObject("SELECT MIN(id) FROM observations WHERE patient_id = :p", Map.of("p", ada), Long.class);
        ok(h.post("other", "/clinical/notes", m("patientId", ada, "kind", "PROGRESS", "content", m("note", "Seen, improving"))));
        refused(h.post("other", "/clinical/vitals/" + temp + "/correct", m("value", 37.0, "reason", "It looks wrong")), "NOT_YOURS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_access_log WHERE tenant_id = :t AND basis = 'ASSIGNED'", Map.of("t", h.id), Long.class)).isPositive();

        // A nurse given the patient sees the record; before that, not.
        h.hire("far", "OFFICE", "NURSE");
        refused(h.get("far", "/clinical/patients/" + ada + "/chart"), "CHART_RESTRICTED");
        ok(h.post("admin", "/clinical/patients/" + ada + "/team", m("employeeId", h.employee.get("far"), "kind", "NURSE")));
        ok(h.get("far", "/clinical/patients/" + ada + "/chart"));

        // Taken away again: the record closes, and the history of who had the patient stays.
        long plain = h.made(h.post("desk", "/clinical/patients/" + ben + "/team", m("employeeId", h.employee.get("other"), "kind", "DOCTOR")));
        ok(h.get("other", "/clinical/patients/" + ben + "/chart"));
        ok(h.post("desk", "/clinical/patients/" + ben + "/team", m("employeeId", h.employee.get("doctor"), "kind", "DOCTOR", "instead", true, "reason", "Moved clinic")));
        refused(h.get("other", "/clinical/patients/" + ben + "/chart"), "CHART_RESTRICTED");
        JsonNode team = ok(h.get("desk", "/clinical/patients/" + ben + "/team"));
        assertThat(team.path("current").size()).isEqualTo(1);
        assertThat(team.path("past").size()).isEqualTo(1);
        refused(h.post("desk", "/clinical/team/" + plain + "/end", m("reason", "Twice")), "ALREADY_ENDED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("DELETE FROM patient_assignments WHERE id = :id", Map.of("id", given))).hasMessageContaining("cannot be deleted");

        // The owner works as a doctor too, with their own list beside everybody's.
        long self = h.made(h.post("owner", "/staff/self", m("jobTitle", "Medical director", "departmentId", h.department.get("WARD"))));
        h.employee.put("owner", self);
        ok(h.post("desk", "/clinical/patients/" + ben + "/team", m("employeeId", self, "kind", "DOCTOR")));
        assertThat(ok(h.get("owner", "/patients?mine=true")).path("total").asInt()).isEqualTo(1);
        long second = h.made(h.post("desk", "/clinical/visits", m("patientId", ben, "sendTo", "DOCTOR", "clinicianId", self)));
        ok(h.post("owner", "/clinical/visits/" + second + "/start", m()));
        refused(h.post("doctor", "/clinical/visits/" + second + "/finish", m("note", m("history", "x"), "disposition", "OUTPATIENT")), "WITH_ANOTHER_DOCTOR");
        ok(h.post("owner", "/clinical/visits/" + second + "/finish", m("note", m("history", "Well"), "disposition", "OUTPATIENT")));
    }

    @Test
    void patients_are_sent_their_own_papers() throws Exception {
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("scientist", "WARD", "LAB_SUPERVISOR");
        h.hire("scan", "WARD", "IMAGING_OFFICER");
        long ada = h.made(h.post("desk", "/patients", m("fullName", "Ada Obi", "sex", "FEMALE", "dateOfBirth", "1988-04-12", "phone", "08031234567", "email", "ada@patient.test")));
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", ada, "sendTo", "DOCTOR", "clinicianId", h.employee.get("doctor"))));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", m()));
        ok(h.post("scientist", "/lab/tests", m("code", "HB-1", "name", "Haemoglobin", "category", "HAEMATOLOGY", "specimen", "Blood", "parameters", List.of(m("key", "hb", "label", "Haemoglobin", "type", "NUMBER", "unit", "g/dL", "low", 12, "high", 16)))));
        long test = jdbc.queryForObject("SELECT id FROM lab_tests WHERE tenant_id = :t AND code = 'HB-1'", Map.of("t", h.id), Long.class);
        ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Tired"), "disposition", "OUTPATIENT", "tests", m("tests", List.of(m("testId", test))), "orders", List.of(m("kind", "IMAGING", "title", "Chest X-ray", "priority", "ROUTINE", "indication", "Cough")))));
        assertThat(ok(h.get("desk", "/patient-messages")).size()).as("nothing before it is released").isZero();
        long item = jdbc.queryForObject("SELECT id FROM lab_items WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        JsonNode spec = ok(h.post("scientist", "/lab/collect", m("itemIds", List.of(item), "specimen", "Blood")));
        ok(h.post("scientist", "/lab/specimens/" + spec.path("id").asLong() + "/receive", m("accept", true)));
        ok(h.post("scientist", "/lab/items/" + item + "/start", m()));
        ok(h.post("scientist", "/lab/items/" + item + "/result", m("values", m("hb", "9.4"))));
        assertThat(ok(h.get("desk", "/patient-messages")).size()).as("nothing before it is verified").isZero();
        h.hire("checker", "WARD", "LAB_SUPERVISOR");
        ok(h.post("checker", "/lab/items/" + item + "/verify", m()));
        long scan = jdbc.queryForObject("SELECT id FROM clinical_orders WHERE tenant_id = :t AND kind = 'IMAGING'", Map.of("t", h.id), Long.class);
        ok(h.post("scan", "/clinical/orders/" + scan + "/report", m("findings", "Clear lung fields", "conclusion", "Normal")));

        JsonNode ready = ok(h.get("desk", "/patient-messages"));
        assertThat(ready.size()).isEqualTo(2);
        assertThat(ready.toString()).contains("Haemoglobin").doesNotContain("9.4").doesNotContain("Clear lung");
        long lab = jdbc.queryForObject("SELECT order_id FROM lab_items WHERE id = :i", Map.of("i", item), Long.class);
        List<Map<String, Object>> both = List.of(m("kind", "LAB", "id", lab), m("kind", "SCAN", "id", scan));
        assertStatus(h.post("scientist", "/patient-messages/send", m("items", both, "channel", "EMAIL")), 403);
        for (JsonNode r : ok(h.post("desk", "/patient-messages/send", m("items", both, "channel", "EMAIL")))) assertThat(r.path("status").asText()).as(r.toString()).isEqualTo("QUEUED");
        Map<String, Object> mail = jdbc.queryForMap("SELECT * FROM email_outbox WHERE tenant_id = :t AND to_address = 'ada@patient.test' ORDER BY id LIMIT 1", Map.of("t", h.id));
        assertThat(new String((byte[]) mail.get("attachment"), 0, 5)).isEqualTo("%PDF-");
        assertThat(mail.get("html_body").toString()).contains("Test Hospital").doesNotContain("9.4");

        JsonNode wa = ok(h.post("desk", "/patient-messages/send", m("items", both.subList(0, 1), "channel", "WHATSAPP"))).path(0);
        assertThat(wa.path("status").asText()).isEqualTo("READY");
        assertThat(wa.path("link").asText()).startsWith("https://wa.me/2348031234567");
        ok(h.post("desk", "/patient-messages/" + wa.path("messageId").asLong() + "/sent", null));
        String link = java.net.URLDecoder.decode(wa.path("link").asText(), java.nio.charset.StandardCharsets.UTF_8), token = link.replaceAll("(?s).*/document/([A-Za-z0-9_-]+).*", "$1");
        JsonNode gate = ok(get("/api/public/document/" + token, null));
        assertThat(gate.path("asks").asText()).isEqualTo("BIRTH");
        assertThat(gate.toString()).doesNotContain("Ada");
        assertThat(ok(post("/api/public/document/" + token, null, m("answer", "1990-01-01"))).path("left").asInt()).isEqualTo(4);
        assertThat(ok(post("/api/public/document/" + token, null, m("answer", "1988-04-12"))).path("pdf").asText()).startsWith("JVBERi");
        for (int i = 0; i < 5; i++) ok(post("/api/public/document/" + token, null, m("answer", "1990-01-01")));
        assertThat(ok(post("/api/public/document/" + token, null, m("answer", "1988-04-12"))).path("ok").asBoolean()).as("closed after five wrong answers").isFalse();
        assertStatus(get("/api/public/document/" + token.replace(token.charAt(3), token.charAt(3) == 'x' ? 'y' : 'x'), null), 404);
        JsonNode after = ok(h.get("desk", "/patient-messages?kind=LAB")).path(0);
        assertThat(after.path("messages").size()).isEqualTo(2);
        assertThat(h.get("desk", "/patient-messages/LAB/" + lab + "/pdf").raw().getResponse().getContentType()).contains("pdf");
        // Another hospital's desk cannot send it.
        Hospital other = hospital();
        assertThat(ok(other.post("owner", "/patient-messages/send", m("items", both, "channel", "EMAIL"))).path(0).path("status").asText()).isEqualTo("FAILED");
    }
}
