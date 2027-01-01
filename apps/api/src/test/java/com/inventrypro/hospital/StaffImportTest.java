package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** A list of staff from a file, and accounts for the people on it. */
class StaffImportTest extends HospitalTest {
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private Res read(Hospital h, String who, String name, byte[] bytes) throws Exception {
        var r = mvc.perform(MockMvcRequestBuilders.multipart("/api/hospital/staff/import/read").file(new MockMultipartFile("file", name, "application/octet-stream", bytes)).header("Authorization", "Bearer " + h.t(who))).andReturn();
        String body = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), body.isEmpty() ? json.nullNode() : json.readTree(body), r);
    }

    private static byte[] word(List<List<List<String>>> tables, String... lines) throws Exception {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String l : lines) d.createParagraph().createRun().setText(l);
            for (var rows : tables) {
                var t = d.createTable(rows.size(), rows.get(0).size());
                for (int i = 0; i < rows.size(); i++) for (int j = 0; j < rows.get(i).size(); j++) t.getRow(i).getCell(j).setText(rows.get(i).get(j));
                d.createParagraph();
            }
            d.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void the_same_list_is_read_from_every_kind_of_file() throws Exception {
        Hospital h = hospital();
        List<String> head = List.of("Name", "Job"), ada = List.of("Ada Obi", "Nurse"), ben = List.of("Ben Eze", "Porter");
        JsonNode want = json.valueToTree(List.of(head, ada, ben));
        assertThat(ok(read(h, "owner", "s.csv", "Name,Job\nAda Obi,Nurse\n\nBen Eze,Porter\n".getBytes()))).isEqualTo(want);
        // Headings repeated over the page, and a small table that is not the list.
        assertThat(ok(read(h, "owner", "s.docx", word(List.of(List.of(List.of("Approved by", "Date", "Sign")), List.of(head, ada), List.of(head, ben)), "Staff list")))).hasSize(3).isEqualTo(want);
        assertThat(ok(read(h, "owner", "s.docx", word(List.of(), "Name,Job", "Ada Obi,Nurse", "Ben Eze,Porter")))).isEqualTo(want);
        assertThat(read(h, "owner", "s.docx", word(List.of(), "A letter", "with no list")).code()).isEqualTo("NO_TABLE");
        try (XSSFWorkbook b = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var sheet = b.createSheet();
            for (var r : List.of(head, ada, ben)) {
                var row = sheet.createRow(sheet.getPhysicalNumberOfRows());
                for (String c : r) row.createCell(Math.max(0, row.getLastCellNum())).setCellValue(c);
            }
            b.write(out);
            assertThat(ok(read(h, "owner", "s.xlsx", out.toByteArray()))).isEqualTo(want);
        }
        assertThat(read(h, "owner", "s.doc", new byte[] {(byte) 0xD0, (byte) 0xCF, 0, 0}).code()).isEqualTo("UNREADABLE_FILE");
    }

    @Test
    void a_list_is_added_once_and_one_bad_row_holds_nobody_up() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "NURSE");
        h.hire("hr", "OFFICE", "HR_OFFICER");
        int before = count(h);
        List<Map<String, Object>> people = List.of(
                m("fullName", "Ada Obi", "jobTitle", "Staff Nurse", "department", "ward", "phone", "08031112222", "email", "ada." + h.key + "@staff.test", "employmentType", "FULL_TIME", "hiredOn", "2024-02-01", "gender", "FEMALE"),
                m("fullName", "Ben Eze", "department", "Dialysis Unit", "employeeNo", "SV-7"),
                m("fullName", "Cy Uba", "email", "not an address"),
                m("fullName", "", "jobTitle", "Porter"),
                m("fullName", "Obi, Ada", "phone", "+234 803 111 2222"),
                m("fullName", "Dan Ike", "employeeNo", "sv-7"),
                m("fullName", "Eve Ojo", "site", "Nowhere"),
                m("fullName", "Ada Obi", "phone", "08099998888"));
        Map<String, Object> sheet = m("branchId", h.branch, "addDepartments", true, "checkOnly", true, "people", people);
        List<String> want = List.of("NEW", "NEW", "PROBLEM", "PROBLEM", "PROBLEM", "PROBLEM", "PROBLEM", "NEW");
        JsonNode check = ok(h.post("hr", "/staff/import", sheet));
        assertThat(states(check)).isEqualTo(want);
        assertThat(check.path("missingDepartments").toString()).isEqualTo("[\"Dialysis Unit\"]");
        assertThat(count(h)).isEqualTo(before);

        assertStatus(h.post("nurse", "/staff/import", sheet), 403);
        sheet.put("checkOnly", false);
        JsonNode done = ok(h.post("hr", "/staff/import", sheet));
        assertThat(states(done)).isEqualTo(want.stream().map(x -> x.equals("NEW") ? "ADDED" : x).toList());
        assertThat(done.path("people").get(5).path("why").asText()).contains("already belongs to Ben Eze");
        assertThat(count(h)).isEqualTo(before + 3);
        JsonNode ada = ok(h.get("owner", "/staff/" + done.path("people").get(0).path("id").asLong()));
        assertThat(ada.path("departmentId").asLong()).isEqualTo(h.department.get("WARD"));
        assertThat(ada.path("hiredOn").asText()).isEqualTo("2024-02-01");
        assertThat(ok(h.get("owner", "/staff/" + done.path("people").get(1).path("id").asLong())).path("departmentName").asText()).isEqualTo("Dialysis Unit");

        // The same file again adds nobody.
        List<String> again = states(ok(h.post("hr", "/staff/import", sheet)));
        assertThat(again).doesNotContain("ADDED");
        assertThat(again.get(0)).isEqualTo("KNOWN");
        assertThat(count(h)).isEqualTo(before + 3);

        // Another hospital has its own register.
        Hospital other = hospital();
        sheet.put("branchId", other.branch);
        assertThat(states(ok(other.post("owner", "/staff/import", sheet))).get(0)).isEqualTo("ADDED");
        sheet.put("branchId", h.branch);
        assertThat(states(ok(other.post("owner", "/staff/import", m("branchId", h.branch, "addDepartments", false, "checkOnly", false, "people", List.of(m("fullName", "Zed Zed"))))))).containsExactly("PROBLEM");
    }

    @Test
    void people_on_the_register_are_given_accounts() throws Exception {
        Hospital h = hospital();
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("hr", "OFFICE", "HR_OFFICER");
        String mail = "ada." + h.key + "@staff.test";
        JsonNode done = ok(h.post("hr", "/staff/import", m("branchId", h.branch, "addDepartments", false, "checkOnly", false, "people", List.of(m("fullName", "Ada Obi", "email", mail), m("fullName", "Ben Eze"), m("fullName", "Cy Uba")))));
        long ada = done.path("people").get(0).path("id").asLong(), ben = done.path("people").get(1).path("id").asLong(), cy = done.path("people").get(2).path("id").asLong();
        assertThat(ok(h.get("admin", "/staff?withoutAccount=true")).path("total").asInt()).isEqualTo(3);

        List<Long> nurse = List.of(h.role.get("NURSE"));
        assertStatus(h.post("hr", "/staff/" + ada + "/account", m("roleIds", nurse)), 403);
        assertStatus(h.post("admin", "/staff/" + ada + "/account", m("roleIds", List.of())), 400);
        ok(h.post("admin", "/staff/" + ada + "/account", m("roleIds", nurse)));
        assertThat(ok(h.get("admin", "/staff/" + ada)).path("userStatus").asText()).isEqualTo("INVITED");
        assertThat(h.post("admin", "/staff/" + ada + "/account", m("roleIds", nurse)).code()).isEqualTo("HAS_ACCOUNT");
        assertThat(h.post("admin", "/staff/" + ben + "/account", m("roleIds", nurse)).code()).isEqualTo("EMAIL_REQUIRED");
        assertThat(h.post("admin", "/staff/" + ben + "/account", m("roleIds", nurse, "email", mail)).code()).isEqualTo("ACCOUNT_LINKED");
        ok(h.post("admin", "/staff/" + ben + "/account", m("roleIds", nurse, "email", "ben." + h.key + "@staff.test", "temporaryPassword", "Temporary-Pass-2026")));
        login("ben." + h.key + "@staff.test", "Temporary-Pass-2026");
        assertThat(ok(h.get("admin", "/staff?withoutAccount=true")).path("total").asInt()).isEqualTo(1);

        // Somebody who already signs in here is joined to their record, not given a second account.
        long alone = ok(h.post("admin", "/accounts", m("fullName", "Cy Uba", "email", "cy." + h.key + "@staff.test", "roleIds", nurse, "allBranches", false, "branchIds", List.of(h.branch)))).path("id").asLong();
        jdbc.update("UPDATE employees SET user_id = NULL WHERE tenant_id = :t AND user_id = :u", Map.of("t", h.id, "u", alone));
        assertThat(ok(h.post("admin", "/staff/" + cy + "/account", m("roleIds", nurse, "email", "cy." + h.key + "@staff.test"))).path("joined").asBoolean()).isTrue();

        // Two accounts, one notice.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications n JOIN users u ON u.id = n.user_id WHERE n.tenant_id = :t AND n.title = 'Accounts created for staff' AND u.is_owner", Map.of("t", h.id), Integer.class)).isEqualTo(1);
        // Nobody reaches another hospital's staff.
        Hospital other = hospital();
        assertStatus(other.post("owner", "/staff/" + cy + "/account", m("roleIds", List.of(other.role.get("NURSE")), "email", "x." + h.key + "@staff.test")), 404);
    }

    private int count(Hospital h) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM employees WHERE tenant_id = :t", Map.of("t", h.id), Integer.class);
    }

    private static List<String> states(JsonNode r) {
        List<String> out = new ArrayList<>();
        for (JsonNode p : r.path("people")) out.add(p.path("state").asText());
        return out;
    }
}
