package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Payroll, staff loans, assets, documents, tasks, blood, immunisation, kitchen and HMO prices, with the money checked by hand. */
class ManagementTest extends HospitalTest {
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

    /** Debits less credits on one of the accounts the system uses. */
    private BigDecimal balance(Hospital h, String key) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :t AND a.system_key = :k", Map.of("t", h.id, "k", key), BigDecimal.class);
    }

    private void same(BigDecimal got, String want) {
        assertThat(got).isEqualByComparingTo(want);
    }

    @Test
    void a_month_of_salaries_and_a_loan() throws Exception {
        Hospital h = hospital();
        h.hire("hr", "OFFICE", "HR_OFFICER");
        h.hire("nurse", "WARD", "NURSE");
        long nurse = h.employee.get("nurse");
        var month = TODAY.withDayOfMonth(1);
        assertStatus(h.get("nurse", "/payroll/runs"), 403);

        // The nurse asks; HR cannot decide their own, but decides this one.
        long loan = h.made(h.post("nurse", "/loans", m("amount", 30000, "months", 3, "reason", "School fees")));
        refused(h.post("nurse", "/loans", m("amount", 30000, "months", 3, "reason", "School fees again")), "ALREADY_ASKED");
        ok(h.post("hr", "/loans/" + loan + "/decide", m("approve", true)));
        ok(h.post("hr", "/loans/" + loan + "/pay-out", m("on", TODAY.toString())));
        same(balance(h, "STAFF_LOANS"), "30000");

        Map<String, Object> pay = m("basic", 200000, "allowances", List.of(m("name", "Uniform", "amount", 10000, "taxed", false)), "deductions", List.of(m("name", "Cooperative", "amount", 5000)), "annualRent", 600000, "pension", true, "taxed", true, "bankName", "Test Bank", "accountNo", "0123456789", "status", "ACTIVE");
        refused(h.put("hr", "/payroll/people/" + h.employee.get("hr"), pay), "OWN_RECORD");
        ok(h.put("hr", "/payroll/people/" + nurse, pay));
        long run = h.made(h.post("hr", "/payroll/runs", m("month", month.toString(), "branchId", h.branch, "changes", List.of(m("employeeId", nurse, "name", "Night duty", "amount", 20000)))));
        refused(h.post("hr", "/payroll/runs", m("month", month.toString(), "branchId", h.branch)), "ALREADY_PREPARED");
        JsonNode l = ok(h.get("hr", "/payroll/runs/" + run)).path("lines").path(0);
        // Taxed 220,000 less pension 16,000, a year: 2,448,000, less rent relief 120,000 = 2,328,000. 15% above 800,000 = 229,200; a month 19,100.
        same(l.path("gross").decimalValue(), "230000");
        same(l.path("pensionEmployee").decimalValue(), "16000");
        same(l.path("pensionEmployer").decimalValue(), "20000");
        same(l.path("tax").decimalValue(), "19100");
        same(l.path("loan").decimalValue(), "10000");
        same(l.path("net").decimalValue(), "179900");

        assertStatus(h.post("hr", "/payroll/runs/" + run + "/approve", null), 403);
        refused(h.post("owner", "/payroll/runs/" + run + "/approve", null), "CONFIRM_TAX");
        JsonNode s = ok(h.get("owner", "/payroll/settings"));
        ok(h.put("owner", "/payroll/settings", m("pensionEmployeePercent", 8, "pensionEmployerPercent", 10, "rentReliefPercent", 20, "rentReliefCap", 500000, "taxBands", s.path("taxBands"), "confirmed", true)));
        ok(h.post("owner", "/payroll/runs/" + run + "/approve", null));
        refused(h.post("owner", "/payroll/runs/" + run + "/approve", null), "NOT_DRAFT");
        same(balance(h, "SALARIES"), "230000");
        same(balance(h, "EMPLOYER_PENSION"), "20000");
        same(balance(h, "PAYROLL_DEDUCTIONS"), "-24100");
        same(balance(h, "PENSION_PAYABLE"), "-36000");
        same(balance(h, "SALARIES_PAYABLE"), "-179900");
        same(balance(h, "STAFF_LOANS"), "20000");

        // Cancelling gives everything back, the loan included; then it is done again.
        ok(h.post("owner", "/payroll/runs/" + run + "/cancel", m("reason", "Wrong overtime")));
        for (String k : List.of("SALARIES", "EMPLOYER_PENSION", "PAYROLL_DEDUCTIONS", "PENSION_PAYABLE", "SALARIES_PAYABLE")) same(balance(h, k), "0");
        same(balance(h, "STAFF_LOANS"), "30000");
        long again = h.made(h.post("hr", "/payroll/runs", m("month", month.toString(), "branchId", h.branch)));
        ok(h.post("owner", "/payroll/runs/" + again + "/approve", null));
        assertThat(ok(h.get("nurse", "/my-pay")).path("slips").size()).as("only once it is paid").isZero();
        ok(h.post("hr", "/payroll/runs/" + again + "/paid", m("paidOn", TODAY.toString())));
        same(balance(h, "SALARIES_PAYABLE"), "0");
        refused(h.post("owner", "/payroll/runs/" + again + "/cancel", m("reason", "Too late")), "CANNOT_CANCEL");
        long slip = ok(h.get("nurse", "/my-pay")).path("slips").path(0).path("id").asLong();
        assertThat(new String(h.get("nurse", "/payslips/" + slip + ".pdf").raw().getResponse().getContentAsByteArray(), 0, 5)).isEqualTo("%PDF-");
        h.hire("other", "WARD", "NURSE");
        assertStatus(h.get("other", "/payslips/" + slip + ".pdf"), 404);

        ok(h.post("hr", "/loans/" + loan + "/repay", m("amount", 20000, "on", TODAY.toString())));
        assertThat(ok(h.get("hr", "/loans")).path(0).path("status").asText()).isEqualTo("CLEARED");
        same(balance(h, "STAFF_LOANS"), "0");
        refused(h.post("owner", "/payroll/remit", m("kind", "PENSION", "amount", 36001, "paidOn", TODAY.toString())), "MORE_THAN_OWED");
        ok(h.post("owner", "/payroll/remit", m("kind", "PENSION", "amount", 36000, "paidOn", TODAY.toString())));
        same(balance(h, "PENSION_PAYABLE"), "0");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE payroll_lines SET net = 1 WHERE tenant_id = :t", Map.of("t", h.id))).isInstanceOf(Exception.class);
    }

    @Test
    void an_asset_from_purchase_to_sale() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "NURSE");
        var bought = TODAY.withDayOfMonth(1).minusMonths(2);
        long a = h.made(h.post("owner", "/assets", m("name", "Ultrasound machine", "category", "MEDICAL", "branchId", h.branch, "departmentId", h.department.get("WARD"), "boughtOn", bought.toString(), "cost", 1300000, "residual", 100000, "lifeMonths", 12, "serviceEveryDays", 90, "how", "PAID")));
        assertStatus(h.post("nurse", "/assets", m()), 403);
        same(balance(h, "FIXED_ASSETS"), "1300000");
        // 1,200,000 over 12 months is 100,000 a month; three months so far, whether asked for once or twice.
        same(ok(h.post("owner", "/assets/depreciate", m("month", TODAY.toString()))).path("amount").decimalValue(), "300000");
        same(ok(h.post("owner", "/assets/depreciate", m("month", TODAY.toString()))).path("amount").decimalValue(), "0");
        same(balance(h, "DEPRECIATION"), "300000");
        long old = h.made(h.post("owner", "/assets", m("name", "Generator", "category", "POWER", "branchId", h.branch, "boughtOn", bought.minusYears(2).toString(), "cost", 500000, "lifeMonths", 60, "alreadyDepreciated", 200000, "how", "OWNED")));
        same(balance(h, "OPENING_EQUITY"), "-300000");
        ok(h.post("owner", "/assets/" + old + "/move", m("branchId", h.branch, "departmentId", h.department.get("OFFICE"), "custodianId", h.employee.get("nurse"), "location", "Yard")));
        ok(h.post("owner", "/assets/" + a + "/service", m("on", TODAY.toString(), "details", "Probe changed", "cost", 15000)));
        ok(h.post("owner", "/assets/" + a + "/dispose", m("lost", false, "on", TODAY.toString(), "proceeds", 900000, "reason", "Sold to another clinic")));
        // Worth 1,000,000, sold for 900,000: a loss of 100,000.
        same(balance(h, "ASSET_DISPOSALS"), "100000");
        same(balance(h, "FIXED_ASSETS"), "500000");
        same(balance(h, "ACCUMULATED_DEPRECIATION"), "-200000");
        refused(h.post("owner", "/assets/" + a + "/service", m("on", TODAY.toString(), "details", "Again")), "ASSET_GONE");
        assertThat(ok(h.get("owner", "/assets/" + a)).path("events").size()).isEqualTo(4);
    }

    private Res upload(Hospital h, String who, String path, String details, String name, byte[] bytes) throws Exception {
        var b = MockMvcRequestBuilders.multipart("/api/hospital" + path).file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
        if (details != null) b.file(new MockMultipartFile("details", "", "application/json", details.getBytes()));
        var r = mvc.perform(b.header("Authorization", "Bearer " + h.t(who))).andReturn();
        String body = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), body.isEmpty() ? json.nullNode() : json.readTree(body), r);
    }

    @Test
    void policies_are_read_and_tasks_are_done() throws Exception {
        Hospital h = hospital();
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("clerk", "OFFICE", "FRONT_DESK");
        byte[] pdf = "%PDF-1.4 test".getBytes();
        String ward = json.writeValueAsString(m("title", "Hand washing", "folder", "Infection control", "audience", "DEPARTMENT", "departmentId", h.department.get("WARD"), "mustRead", true));
        assertStatus(upload(h, "nurse", "/library", ward, "a.pdf", pdf), 403);
        assertThat(upload(h, "admin", "/library", ward, "a.pdf", "<script>".getBytes()).code()).isEqualTo("UNSUPPORTED_FILE");
        long d = ok(upload(h, "admin", "/library", ward, "a.pdf", pdf)).asLong();
        assertThat(ok(h.get("clerk", "/library")).size()).as("for the ward only").isZero();
        assertStatus(h.get("clerk", "/library/" + d + "/file"), 404);
        assertThat(ok(h.get("nurse", "/library")).path(0).path("readIt").asBoolean()).isFalse();
        ok(h.post("nurse", "/library/" + d + "/read", null));
        ok(h.post("nurse", "/library/" + d + "/read", null));
        JsonNode row = ok(h.get("admin", "/library")).path(0);
        assertThat(row.path("readers").asInt()).isEqualTo(1);
        assertThat(row.path("meantFor").asInt()).isEqualTo(1);
        ok(upload(h, "admin", "/library/" + d + "/version", null, "b.pdf", pdf));
        assertThat(ok(h.get("nurse", "/library")).path(0).path("readIt").asBoolean()).as("the new version is not read yet").isFalse();
        assertThat(ok(h.get("admin", "/library/" + d)).path("people").path(0).path("readAt").isNull()).isTrue();

        refused(h.post("nurse", "/tasks", m("title", "Do my work", "assigneeId", h.employee.get("clerk"))), "NOT_PERMITTED");
        ok(h.post("nurse", "/tasks", m("title", "Check the fridge")));
        long t = ok(h.post("admin", "/tasks", m("title", "Order gloves", "priority", "URGENT", "assigneeId", h.employee.get("clerk"), "dueOn", TODAY.toString()))).asLong();
        assertStatus(h.get("nurse", "/tasks/" + t), 404);
        ok(h.post("clerk", "/tasks/" + t + "/notes", m("body", "Waiting for the price")));
        refused(h.post("clerk", "/tasks/" + t + "/status", m("status", "CANCELLED")), "NOT_YOURS");
        ok(h.post("clerk", "/tasks/" + t + "/status", m("status", "DONE")));
        assertThat(ok(h.get("admin", "/tasks?view=GIVEN&status=DONE")).size()).isEqualTo(1);
        assertThat(ok(h.get("clerk", "/tasks/" + t)).path("history").size()).isEqualTo(3);
    }

    @Test
    void blood_diet_vaccines_and_hmo_prices() throws Exception {
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("nurse2", "WARD", "NURSE");
        h.hire("bank", "WARD", "BLOOD_BANK_OFFICER");
        h.hire("cook", "OFFICE", "KITCHEN_STAFF");
        h.hire("hmo", "OFFICE", "HMO_OFFICER");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("WARD"), "w", h.store));
        ok(h.post("owner", "/clinical/wards", m("name", "Ward A", "kind", "WARD", "departmentId", h.department.get("WARD"), "warehouseId", h.store, "beds", List.of("A1"))));
        long ada = h.made(h.post("desk", "/patients", m("fullName", "Ada Obi", "sex", "FEMALE", "dateOfBirth", TODAY.minusDays(50).toString(), "bloodGroup", "A+", "allergies", "Groundnut")));
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", ada, "sendTo", "DOCTOR", "clinicianId", h.employee.get("doctor"))));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", m()));
        long wardId = jdbc.queryForObject("SELECT id FROM wards WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Pale"), "disposition", "ADMIT", "admit", m("wardId", wardId, "reason", "Anaemia"))));

        // Blood: tested, matched, given by two people.
        long unit = ok(h.post("bank", "/blood/units", m("unitNo", "U-1", "bloodGroup", "O-", "component", "RED_CELLS", "source", "DONOR", "collectedOn", TODAY.minusDays(3).toString(), "expiresOn", TODAY.plusDays(20).toString()))).asLong();
        long bad = ok(h.post("bank", "/blood/units", m("unitNo", "U-2", "bloodGroup", "A+", "component", "RED_CELLS", "source", "DONOR", "collectedOn", TODAY.minusDays(3).toString(), "expiresOn", TODAY.plusDays(20).toString()))).asLong();
        long ask = h.made(h.post("doctor", "/blood/requests", m("patientId", ada, "component", "RED_CELLS", "units", 1, "urgency", "URGENT", "reason", "Haemoglobin 5")));
        refused(h.post("bank", "/blood/requests/" + ask + "/match", m("unitId", unit, "compatible", true)), "UNIT_BUSY");
        ok(h.post("bank", "/blood/units/" + unit + "/tests", m("tests", List.of(m("name", "HIV", "result", "Not reactive", "clear", true)), "groupConfirmed", true)));
        ok(h.post("bank", "/blood/units/" + bad + "/tests", m("tests", List.of(m("name", "HIV", "result", "Reactive", "clear", false)), "groupConfirmed", true)));
        refused(h.post("bank", "/blood/requests/" + ask + "/match", m("unitId", bad, "compatible", true)), "UNIT_BUSY");
        refused(h.post("bank", "/blood/requests/" + ask + "/match", m("unitId", unit, "compatible", true)), "GROUP_DIFFERS");
        long issue = ok(h.post("bank", "/blood/requests/" + ask + "/match", m("unitId", unit, "compatible", true, "groupNote", "No A+ in stock; cross-match clear"))).asLong();
        refused(h.post("nurse", "/blood/issues/" + issue + "/start", m("checkedById", h.employee.get("nurse2"))), "NOT_ISSUED");
        ok(h.post("bank", "/blood/issues/" + issue + "/hand-over", m("receivedBy", "Staff nurse")));
        refused(h.post("nurse", "/blood/issues/" + issue + "/start", m("checkedById", h.employee.get("nurse"))), "SECOND_CHECK");
        ok(h.post("nurse", "/blood/issues/" + issue + "/start", m("checkedById", h.employee.get("nurse2"))));
        ok(h.post("nurse", "/blood/issues/" + issue + "/end", m()));
        assertThat(ok(h.get("bank", "/blood/units/" + unit)).path("status").asText()).isEqualTo("TRANSFUSED");

        // Kitchen: sees the diet and allergies, no illness; nothing by mouth is obeyed.
        ok(h.post("nurse", "/kitchen/diets", m("patientId", ada, "diet", "Soft", "nilByMouth", false)));
        JsonNode tray = ok(h.get("cook", "/kitchen/tray?meal=LUNCH")).path(0);
        assertThat(tray.path("allergies").asText()).isEqualTo("Groundnut");
        assertThat(tray.toString()).doesNotContain("Anaemia").doesNotContain("Pale");
        long admission = tray.path("admissionId").asLong();
        assertThat(ok(h.post("cook", "/kitchen/meals", m("admissionIds", List.of(admission), "on", TODAY.toString(), "meal", "LUNCH", "dish", "Pap"))).asInt()).isEqualTo(1);
        ok(h.post("nurse", "/kitchen/diets", m("patientId", ada, "diet", "Nothing", "nilByMouth", true)));
        assertThat(ok(h.get("cook", "/kitchen/tray?meal=LUNCH")).path(0).path("mealStatus").asText()).isEqualTo("NOT_GIVEN");
        refused(h.post("cook", "/kitchen/meals", m("admissionIds", List.of(admission), "on", TODAY.toString(), "meal", "DINNER", "dish", "Rice")), "NIL_BY_MOUTH");

        // Vaccines: the hospital's own schedule, and stock used once.
        long vial = h.item("Pentavalent vaccine", "PHARMACEUTICALS", true, 500);
        h.open(vial, 5, "V-1", TODAY.plusYears(1));
        long dose = ok(h.post("owner", "/immunisation/schedule", m("vaccine", "Pentavalent", "doseLabel", "First", "dueDays", 42, "lateDays", 3, "productId", vial, "source", "National schedule"))).asLong();
        assertThat(ok(h.get("nurse", "/immunisation/patients/" + ada)).path("due").path(0).path("state").asText()).isEqualTo("LATE");
        Map<String, Object> give = m("patientId", ada, "scheduleId", dose, "givenOn", TODAY.toString(), "elsewhere", false, "batchNo", "V-1", "warehouseId", h.store);
        ok(h.post("nurse", "/immunisation", give));
        refused(h.post("nurse", "/immunisation", give), "ALREADY_GIVEN");
        assertThat(h.held(vial)).isEqualByComparingTo("4");
        assertThat(ok(h.get("nurse", "/immunisation/patients/" + ada)).path("due").size()).isZero();

        // HMO: the agreed price, cover, claim and payment.
        long scan = ok(h.post("owner", "/bills/prices", m("kind", "IMAGING", "name", "Ultrasound", "price", 10000))).asLong(), spa = ok(h.post("owner", "/bills/prices", m("kind", "OTHER", "name", "Private room", "price", 50000))).asLong();
        long hmo = ok(h.post("hmo", "/hmo", m("name", "Good Health HMO", "payDays", 30))).asLong();
        ok(h.put("hmo", "/hmo/" + hmo + "/prices", m("lines", List.of(m("serviceId", scan, "price", 8000, "covered", true, "needsAuthorisation", true), m("serviceId", spa, "covered", false)))));
        Map<String, Object> bill = m("patientId", ada, "payer", "HMO", "hmoId", hmo, "lines", List.of(m("serviceId", scan, "quantity", 1)));
        refused(h.post("desk", "/bills", bill), "NO_COVER");
        ok(h.put("desk", "/hmo/covers/" + ada, m("hmoId", hmo, "memberNo", "GH/123")));
        refused(h.post("desk", "/bills", bill), "AUTHORISATION");
        bill.put("authorisation", "AUTH-9");
        long b = h.made(h.post("desk", "/bills", bill));
        assertThat(ok(h.get("desk", "/bills/" + b)).path("total").decimalValue()).isEqualByComparingTo("8000");
        refused(h.post("desk", "/bills", m("patientId", ada, "payer", "HMO", "hmoId", hmo, "authorisation", "X", "lines", List.of(m("serviceId", spa, "quantity", 1)))), "NOT_COVERED");
        long claim = h.made(h.post("hmo", "/hmo/claims", m("hmoId", hmo, "from", TODAY.toString(), "to", TODAY.toString())));
        refused(h.post("hmo", "/hmo/claims", m("hmoId", hmo, "from", TODAY.toString(), "to", TODAY.toString())), "NOTHING_TO_CLAIM");
        refused(h.post("owner", "/bills/" + b + "/cancel", m("reason", "Wrong")), "ON_A_CLAIM");
        ok(h.post("hmo", "/hmo/claims/" + claim + "/sent", m("on", TODAY.toString())));
        refused(h.post("hmo", "/hmo/claims/" + claim + "/settle", m("bills", List.of(m("billId", b, "paid", 7000)))), "REASON_REQUIRED");
        ok(h.post("hmo", "/hmo/claims/" + claim + "/settle", m("bills", List.of(m("billId", b, "paid", 7000, "refusedReason", "Above the limit", "patientPays", true)))));
        JsonNode done = ok(h.get("desk", "/bills/" + b));
        assertThat(done.path("payer").asText()).isEqualTo("PATIENT");
        assertThat(done.path("balance").decimalValue()).isEqualByComparingTo("1000");
        assertThat(balance(h, "ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("1000");
        assertThat(ok(h.get("hmo", "/hmo/claims")).path(0).path("status").asText()).isEqualTo("SETTLED");
    }
}
