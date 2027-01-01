package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What patients are charged, and the patients a hospital brings from the system it used before. */
class BillingAndImportTest extends HospitalTest {
    private Hospital clinic() throws Exception {
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("cashier", "OFFICE", "HOSPITAL_CASHIER");
        return h;
    }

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
        assertThat(r.body().path("code").asText()).as(r.status() + ": " + r.body()).isEqualTo(code);
    }

    private long patient(Hospital h, String name) throws Exception {
        return h.made(h.post("desk", "/patients", m("fullName", name, "phone", "0803" + (1000000 + (int) (Math.random() * 8999999)))));
    }

    private long count(String sql, Hospital h) {
        return jdbc.queryForObject(sql, Map.of("t", h.id), Long.class);
    }

    /** Every account's debits less credits for what patients owe. */
    private BigDecimal owed(Hospital h) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :t AND a.system_key = 'ACCOUNTS_RECEIVABLE'", Map.of("t", h.id), BigDecimal.class);
    }

    private Res file(Hospital h, String who, String patient, String ref) throws Exception {
        byte[] pdf = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes();
        var r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/hospital/imports/files").file(new org.springframework.mock.web.MockMultipartFile("file", "scan.pdf", "application/pdf", pdf))
                .param("source", "Old EMR").param("patientRef", patient).param("ref", ref).param("title", "Scan").param("on", "2026-05-01").header("Authorization", "Bearer " + h.t(who))).andReturn();
        return new Res(r.getResponse().getStatus(), json.readTree(r.getResponse().getContentAsString()), r);
    }

    private Map<String, Object> give(Hospital h, long patient, long item, int quantity) {
        return m("patientId", patient, "warehouseId", h.store, "lines", List.of(m("productId", item, "quantity", quantity)), "receivedByName", "Same person", "receivedByRelation", "Self");
    }

    @Test
    void scanned_items_are_dispensed_charged_and_receipted_once() throws Exception {
        Hospital h = clinic();
        long gauze = h.item("Sterile gauze", "MEDICAL_CONSUMABLES", false, 100), p = patient(h, "Ada Obi");
        h.open(gauze, 50, null, null);
        jdbc.update("UPDATE products SET selling_price = 250 WHERE id = :p", Map.of("p", gauze));

        JsonNode sold = ok(h.post("pharmacist", "/bills/checkout", m("dispense", give(h, p, gauze, 4), "payment", m("amount", 1000, "method", "CASH", "tendered", 2000))));
        assertThat(h.held(gauze)).isEqualByComparingTo("46");
        JsonNode bill = ok(h.get("cashier", "/bills/" + sold.path("id").asLong()));
        assertThat(bill.path("patientName").asText()).isEqualTo("Ada Obi");
        assertThat(bill.path("total").decimalValue()).isEqualByComparingTo("1000");
        assertThat(bill.path("status").asText()).isEqualTo("PAID");
        assertThat(owed(h)).isEqualByComparingTo("0");
        assertThat(count("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :t AND movement_type <> 'OPENING'", h)).isEqualTo(1);

        // The same hand-over cannot be charged twice, and an item is never charged without being handed over.
        long line = jdbc.queryForObject("SELECT id FROM dispensing_lines WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        refused(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(m("productId", gauze, "sourceType", "DISPENSED", "sourceId", line, "quantity", 4)))), "ALREADY_BILLED");
        refused(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(m("productId", gauze, "quantity", 1)))), "DISPENSE_FIRST");

        // Both or neither: too much money given for the bill leaves the stock where it was.
        refused(h.post("pharmacist", "/bills/checkout", m("dispense", give(h, p, gauze, 1), "payment", m("amount", 9000, "method", "CASH"))), "OVERPAID");
        assertThat(h.held(gauze)).isEqualByComparingTo("46");
        assertThat(count("SELECT COUNT(*) FROM patient_bills WHERE tenant_id = :t", h)).isEqualTo(1);
        // A cashier takes money but does not hand out stock.
        assertStatus(h.post("cashier", "/bills/checkout", m("dispense", give(h, p, gauze, 1))), 403);
    }

    @Test
    void the_hospitals_books_balance_and_only_money_staff_read_them() throws Exception {
        Hospital h = clinic();
        h.hire("accountant", "OFFICE", "ACCOUNTS_OFFICER");
        long gauze = h.item("Sterile gauze", "MEDICAL_CONSUMABLES", false, 100), p = patient(h, "Ada Obi");
        h.open(gauze, 50, null, null);
        jdbc.update("UPDATE products SET selling_price = 250 WHERE id = :p", Map.of("p", gauze));
        ok(h.post("pharmacist", "/bills/checkout", m("dispense", give(h, p, gauze, 4), "payment", m("amount", 600, "method", "CASH"))));
        String token = h.token.get("accountant"), from = java.time.LocalDate.now().minusDays(2).toString(), to = java.time.LocalDate.now().plusDays(1).toString();
        assertThat(ok(get("/api/accounting/profit-and-loss?from=" + from + "&to=" + to, token)).path("totalRevenue").decimalValue()).isEqualByComparingTo("1000");
        assertThat(ok(get("/api/accounting/balance-sheet?asOf=" + to, token)).path("balanced").asBoolean()).isTrue();
        assertStatus(get("/api/accounting/balance-sheet?asOf=" + to, h.token.get("doctor")), 403);
        assertStatus(get("/api/accounting/balance-sheet?asOf=" + to, h.token.get("pharmacist")), 403);
    }

    @Test
    void an_item_with_no_price_is_never_given_away_by_mistake() throws Exception {
        Hospital h = clinic();
        long gauze = h.item("Unpriced gauze", "MEDICAL_CONSUMABLES", false, 100), p = patient(h, "Ada Obi");
        h.open(gauze, 50, null, null);
        jdbc.update("UPDATE products SET selling_price = 0 WHERE id = :p", Map.of("p", gauze));

        refused(h.post("pharmacist", "/bills/checkout", m("dispense", give(h, p, gauze, 2))), "NO_PRICE");
        assertThat(h.held(gauze)).isEqualByComparingTo("50");
        // The price asked at the counter is accepted without the right to change prices, since there is none to change.
        JsonNode sold = ok(h.post("pharmacist", "/bills/checkout", m("dispense", give(h, p, gauze, 2), "prices", m(String.valueOf(gauze), 300))));
        assertThat(ok(h.get("cashier", "/bills/" + sold.path("id").asLong())).path("total").decimalValue()).isEqualByComparingTo("600");
        assertThat(h.held(gauze)).isEqualByComparingTo("48");
    }

    @Test
    void the_same_number_and_name_with_another_birthday_is_another_person() throws Exception {
        Hospital h = clinic();
        for (String[] x : new String[][] {{"System A", "1980-01-01"}, {"System B", "1999-05-05"}}) {
            long i = ok(h.post("admin", "/imports", m("source", x[0], "fileName", "f.json", "patients", 1, "records", 0))).path("id").asLong();
            ok(h.post("admin", "/imports/" + i + "/parts", m("patients", List.of(m("ref", "1", "patientNo", "OLD-7", "fullName", "Musa Bello", "dateOfBirth", x[1])))));
        }
        assertThat(count("SELECT COUNT(*) FROM patients WHERE tenant_id = :t AND full_name = 'Musa Bello'", h)).isEqualTo(2);
    }

    @Test
    void a_bill_is_paid_in_parts_reversed_and_cancelled_without_touching_stock() throws Exception {
        Hospital h = clinic();
        long drug = h.item("Paracetamol 500mg", "MEDICAL_CONSUMABLES", false, 10), p = patient(h, "Bisi Ade"), other = patient(h, "Chidi Eze");
        h.open(drug, 100, null, null);
        ok(h.post("pharmacist", "/dispensing/patient", give(h, p, drug, 20)));
        long consultation = ok(h.post("admin", "/bills/prices", m("kind", "CONSULTATION", "name", "Consultation", "price", 5000))).asLong();
        assertStatus(h.post("cashier", "/bills/prices", m("kind", "OTHER", "name", "Card", "price", 1)), 403);

        JsonNode waiting = ok(h.get("cashier", "/bills/unbilled?patientId=" + p));
        assertThat(waiting.size()).isEqualTo(1);
        long line = waiting.path(0).path("sourceId").asLong();
        Map<String, Object> given = m("productId", drug, "sourceType", "DISPENSED", "sourceId", line, "quantity", 20);
        refused(h.post("cashier", "/bills", m("patientId", other, "lines", List.of(given))), "ALREADY_BILLED");
        assertStatus(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(given), "discount", 50, "discountReason", "Friend")), 403);
        refused(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(given), "payer", "HMO")), "PAYER_REQUIRED");

        long bill = h.made(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(given, m("serviceId", consultation, "quantity", 1)))));
        assertThat(owed(h)).isEqualByComparingTo("5200");
        refused(h.post("cashier", "/bills/" + bill + "/payments", m("amount", 5201, "method", "CASH")), "OVERPAID");
        ok(h.post("cashier", "/bills/" + bill + "/payments", m("amount", 200, "method", "CASH")));
        ok(h.post("cashier", "/bills/" + bill + "/payments", m("amount", 5000, "method", "BANK_TRANSFER", "reference", "T1")));
        JsonNode paid = ok(h.get("cashier", "/bills/" + bill));
        assertThat(paid.path("status").asText()).isEqualTo("PAID");
        assertThat(owed(h)).isEqualByComparingTo("0");
        assertThat(ok(h.get("admin", "/bills/summary")).path("received").decimalValue()).isEqualByComparingTo("5200");

        refused(h.post("admin", "/bills/" + bill + "/cancel", m("reason", "Wrong patient")), "HAS_PAYMENTS");
        assertStatus(h.post("cashier", "/bills/payments/" + paid.path("payments").path(0).path("id").asLong() + "/reverse", m("reason", "Mistake")), 403);
        for (JsonNode x : paid.path("payments")) ok(h.post("admin", "/bills/payments/" + x.path("id").asLong() + "/reverse", m("reason", "Mistake")));
        refused(h.post("admin", "/bills/payments/" + paid.path("payments").path(0).path("id").asLong() + "/reverse", m("reason", "Mistake")), "ALREADY_REVERSED");
        ok(h.post("admin", "/bills/" + bill + "/cancel", m("reason", "Wrong patient")));
        assertThat(owed(h)).isEqualByComparingTo("0");
        assertThat(h.held(drug)).isEqualByComparingTo("80");
        // What it charged for can be charged again.
        assertThat(ok(h.get("cashier", "/bills/unbilled?patientId=" + p)).size()).isEqualTo(1);
        h.made(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(given))));

        // The database itself refuses a change to what was charged, and any deletion.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE patient_bill_lines SET amount = 1 WHERE tenant_id = :t", Map.of("t", h.id))).hasMessageContaining("cannot be changed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("DELETE FROM patient_payments WHERE tenant_id = :t", Map.of("t", h.id))).hasMessageContaining("permanent");
    }

    @Test
    void another_hospital_sees_and_pays_nothing_here() throws Exception {
        Hospital a = clinic(), b = clinic();
        long p = patient(a, "Ada Obi"), s = ok(a.post("admin", "/bills/prices", m("kind", "OTHER", "name", "Card", "price", 500))).asLong();
        long bill = a.made(a.post("cashier", "/bills", m("patientId", p, "lines", List.of(m("serviceId", s, "quantity", 1)))));
        assertStatus(b.get("cashier", "/bills/" + bill), 404);
        assertStatus(b.post("cashier", "/bills/" + bill + "/payments", m("amount", 500, "method", "CASH")), 404);
        assertStatus(b.post("cashier", "/bills", m("patientId", p, "lines", List.of(m("serviceId", s, "quantity", 1)))), 404);
        assertThat(ok(b.get("cashier", "/bills")).path("total").asInt()).isZero();
        long i = ok(a.post("admin", "/imports", m("source", "Old", "patients", 0, "records", 0))).path("id").asLong();
        assertStatus(b.get("admin", "/imports/" + i), 404);
        assertStatus(b.post("admin", "/imports/" + i + "/parts", m("patients", List.of())), 404);
    }

    // ------------------------------------------------------------------ patients from before

    private static Map<String, Object> person(String ref, String no, String name) {
        return m("ref", ref, "patientNo", no, "fullName", name, "sex", "Female", "dateOfBirth", "1990-02-03", "phone", "08030000" + ref, "allergies", List.of("Penicillin"), "other", "Occupation: Trader", "registeredOn", "2026-04-01");
    }

    private static Map<String, Object> entry(String ref, String patient, String kind, String title, String details) {
        return m("ref", ref, "patientRef", patient, "kind", kind, "happenedAt", "2026-05-01T09:30:00", "title", title, "details", details, "recordedBy", "Dr Before");
    }

    @Test
    void patients_and_history_come_in_once_and_nothing_is_lost() throws Exception {
        Hospital h = clinic();
        long already = h.made(h.post("desk", "/patients", m("patientNo", "ABC-00002", "fullName", "Somebody Else", "phone", "08091112223")));
        String big = "Long note. ".repeat(3000);
        Map<String, Object> part = m("patients", List.of(person("101", "ABC-00001 ", "Ngozi  Bello"), person("102", "ABC-00002", "Ify Nwosu"), person("103", "", "No Number")),
                "records", List.of(entry("7", "101", "NOTE", "Consultation", big), entry("7", "101", "LAB", "Full blood count", "Hb 12.1"), entry("8", "102", "VITALS", "Observations", "BP 120/80"), entry("9", "999", "NOTE", "Orphan", "x")));

        JsonNode check = ok(h.post("admin", "/imports/check", m("source", "Old EMR", "patients", List.of(m("ref", "101", "patientNo", "ABC-00001", "fullName", "Ngozi Bello"), m("ref", "102", "patientNo", "ABC-00002", "fullName", "Ify Nwosu")))));
        assertThat(check.path("findings").toString()).contains("NUMBER_TAKEN").contains("Somebody Else");
        assertStatus(h.post("desk", "/imports", m("source", "Old EMR", "patients", 3, "records", 4)), 403);
        assertStatus(h.post("doctor", "/imports", m("source", "Old EMR", "patients", 3, "records", 4)), 403);

        long i = ok(h.post("admin", "/imports", m("source", "Old EMR", "fileName", "old.json", "patients", 3, "records", 4))).path("id").asLong();
        JsonNode first = ok(h.post("admin", "/imports/" + i + "/parts", part));
        assertThat(first.path("patientsAdded").asInt()).isEqualTo(3);
        assertThat(first.path("recordsAdded").asInt()).isEqualTo(3 + 3);   // three entries and three registrations
        assertThat(first.path("problems").toString()).contains("already has this number").contains("not in the file");
        // The same part again, as after a dropped connection.
        JsonNode second = ok(h.post("admin", "/imports/" + i + "/parts", part));
        assertThat(second.path("patientsAdded").asInt()).isZero();
        assertThat(second.path("recordsAdded").asInt()).isZero();
        JsonNode done = ok(h.post("admin", "/imports/" + i + "/finish", Map.of()));
        assertThat(done.path("heldPatients").asInt()).isEqualTo(3);
        refused(h.post("admin", "/imports/" + i + "/parts", part), "IMPORT_FINISHED");
        assertThat(count("SELECT COUNT(*) FROM patients WHERE tenant_id = :t", h)).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM patient_allergies WHERE tenant_id = :t", h)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT full_name FROM patients WHERE id = :p", Map.of("p", already), String.class)).isEqualTo("Somebody Else");

        // The patient keeps the number they know and is seen straight away, with the history in front of the doctor.
        JsonNode found = ok(h.get("desk", "/patients?q=ABC-00001"));
        long ngozi = found.path("items").path(0).path("id").asLong();
        assertThat(found.path("items").path(0).path("fullName").asText()).isEqualTo("Ngozi Bello");
        assertStatus(h.get("admin", "/imports/patients/" + ngozi), 403);
        refused(h.get("doctor", "/imports/patients/" + ngozi), "CHART_RESTRICTED");
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", ngozi, "complaint", "Cough", "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        // Opening either first writes the access log, so neither may be a read-only request.
        jdbc.update("TRUNCATE patient_access_log", Map.of());
        assertThat(ok(h.get("doctor", "/imports/patients/" + ngozi + "/kinds")).size()).isEqualTo(3);
        jdbc.update("TRUNCATE patient_access_log", Map.of());
        JsonNode before = ok(h.get("doctor", "/imports/patients/" + ngozi));
        assertThat(before.path("items").toString()).contains(big.trim()).contains("Hb 12.1").contains("Occupation: Trader").contains("Old EMR");
        assertThat(ok(h.get("doctor", "/clinical/patients/" + ngozi + "/timeline")).toString()).contains("From Old EMR").contains("Full blood count");

        // A last run on the day of the change: only what is new or changed comes in, and the earlier version is kept.
        long again = ok(h.post("admin", "/imports", m("source", "Old EMR", "patients", 3, "records", 2))).path("id").asLong();
        List<Object> later = new ArrayList<>(List.of(entry("7", "101", "LAB", "Full blood count", "Hb 12.1, corrected to 11.9"), entry("10", "101", "NOTE", "Review", "Better\nPLAN: continue, see in a week")));
        JsonNode r = ok(h.post("admin", "/imports/" + again + "/parts", m("patients", part.get("patients"), "records", later)));
        assertThat(r.path("recordsAdded").asInt()).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM previous_records WHERE tenant_id = :t AND kind = 'LAB'", h)).isEqualTo(2);
        JsonNode care = ok(h.get("doctor", "/imports/patients/" + ngozi + "/summary"));
        assertThat(care.path("plan").path("details").asText()).contains("see in a week");
        assertThat(care.path("note").isNull()).isTrue();
        assertStatus(h.get("admin", "/imports/patients/" + ngozi + "/summary"), 403);
        assertThat(ok(h.get("doctor", "/imports/patients/" + ngozi + "?kind=LAB")).path("total").asInt()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE previous_records SET title = 'x' WHERE tenant_id = :t", Map.of("t", h.id))).hasMessageContaining("cannot be changed");
    }

    @Test
    void old_bills_stock_and_files_reach_the_accounts_the_store_and_the_chart_once() throws Exception {
        Hospital h = clinic(), other = clinic();
        long i = ok(h.post("admin", "/imports", m("source", "Old EMR", "patients", 1, "records", 5))).path("id").asLong();
        ok(h.post("admin", "/imports/" + i + "/parts", m("patients", List.of(m("ref", "7", "patientNo", "OLD-00007", "fullName", "Bisi Ade")), "records", List.of(
                m("ref", "b1", "patientRef", "7", "kind", "BILL", "happenedAt", "2026-05-03T10:00:00", "title", "Invoice INV-77aa", "details", "Lab Test Request: 1 x 20,000.00 = 20,000.00", "state", "Pending", "amount", 20000, "balance", 20000),
                m("ref", "b2", "patientRef", "7", "kind", "BILL", "happenedAt", "2026-06-03T10:00:00", "title", "Invoice INV-78", "details", "Scan: 1 x 9,000.00 = 9,000.00", "amount", 9000, "balance", 4000),
                m("ref", "b3", "patientRef", "7", "kind", "BILL", "happenedAt", "2026-06-04T10:00:00", "title", "Provisional bill P-1", "amount", 50000, "balance", 50000),
                m("ref", "b4", "patientRef", "7", "kind", "BILL", "title", "Invoice INV-79", "amount", 100, "balance", 100),
                m("ref", "n1", "patientRef", "7", "kind", "NOTE", "happenedAt", "2026-06-04T10:00:00", "title", "Seen")))));
        JsonNode held = ok(h.get("admin", "/imports/bills")).get(0);
        assertThat(List.of(held.path("found").asInt(), held.path("estimates").asInt(), held.path("unclear").asInt(), held.path("remaining").asInt(), held.path("brought").asInt())).containsExactly(4, 1, 1, 2, 0);
        BigDecimal before = owed(h);
        assertStatus(h.post("desk", "/imports/bills", m("source", "Old EMR")), 403);
        JsonNode put = ok(h.post("admin", "/imports/bills", m("source", "Old EMR")));
        assertThat(put.path("added").asInt()).isEqualTo(2);
        assertThat(put.path("broughtTotal").decimalValue()).isEqualByComparingTo("29000");
        assertThat(ok(h.post("admin", "/imports/bills", m("source", "Old EMR"))).path("added").asInt()).isZero();
        // What was still owed there is owed here, in the books and on the bills alike; what was paid there is not today's money.
        assertThat(owed(h).subtract(before)).isEqualByComparingTo("24000");
        JsonNode s = ok(h.get("admin", "/bills/summary?from=2026-05-01&to=2026-06-30"));
        assertThat(s.path("billed").decimalValue()).isEqualByComparingTo("29000");
        assertThat(s.path("billedImported").decimalValue()).isEqualByComparingTo("29000");
        assertThat(s.path("owedImported").decimalValue()).isEqualByComparingTo("24000");
        assertThat(s.path("received").decimalValue()).isEqualByComparingTo("0");
        assertThat(s.path("sources").get(0).path("kind").asText()).isEqualTo("Imported from Old EMR");
        JsonNode bills = ok(h.get("admin", "/bills?status=IMPORTED")).path("items");
        assertThat(bills.size()).isEqualTo(2);
        JsonNode first = bills.get(0).path("billNo").asText().equals("INV-77aa") ? bills.get(0) : bills.get(1);
        assertThat(first.path("billedOn").asText()).isEqualTo("2026-05-03");
        ok(h.post("cashier", "/bills/" + first.path("id").asLong() + "/payments", m("amount", 20000, "method", "CASH")));
        assertThat(owed(h).subtract(before)).isEqualByComparingTo("4000");
        // Nobody is reminded in bulk of a debt they may have settled before.
        assertThat(ok(h.get("desk", "/patient-messages?from=2026-01-01")).toString()).doesNotContain("INV-78");

        var list = m("source", "Old EMR", "warehouseId", h.store, "checkOnly", false, "items", List.of(m("name", "KETAMINE 500MG", "category", "DRUGS", "quantity", 8, "expiryDate", "2030-03-07"),
                m("name", "UTEROGESTAN 100MG", "category", "DRUGS", "quantity", 12, "expiryDate", "2026-02-20"), m("name", "TAB ZINC 20MG", "category", "DRUGS")));
        JsonNode items = ok(h.post("admin", "/imports/items", list));
        assertThat(List.of(items.path("added").asInt(), items.path("expired").asInt(), items.path("unpriced").asInt())).containsExactly(3, 1, 3);
        assertThat(ok(h.post("admin", "/imports/items", list)).path("known").asInt()).isEqualTo(3);
        JsonNode stock = ok(h.get("admin", "/stock?q=KETAMINE")).path("items").get(0);
        assertThat(stock.path("quantity").decimalValue()).isEqualByComparingTo("8");
        assertThat(stock.path("importedFrom").asText()).isEqualTo("Old EMR");
        long p = jdbc.queryForObject("SELECT id FROM patients WHERE tenant_id = :t AND patient_no = 'OLD-00007'", Map.of("t", h.id), Long.class);
        long gone = ok(h.get("admin", "/stock?q=UTEROGESTAN")).path("items").get(0).path("id").asLong();
        refused(h.post("pharmacist", "/dispensing/patient", m("patientId", p, "warehouseId", h.store, "lines", List.of(m("productId", gone, "quantity", 1, "daysSupply", 5)), "receivedByName", "Same person", "receivedByRelation", "Self")), "INSUFFICIENT_STOCK");

        // A file goes on the chart of the patient it names, once, and never on another hospital's.
        assertThat(file(h, "admin", "7", "f1").status()).isEqualTo(403);
        JsonNode one = ok(file(h, "owner", "7", "f1"));
        assertThat(one.path("added").asBoolean()).isTrue();
        assertThat(ok(file(h, "owner", "OLD-00007", "f1")).path("added").asBoolean()).isFalse();
        assertThat(ok(h.get("admin", "/imports/files?source=Old EMR")).toString()).isEqualTo("[\"f1\"]");
        JsonNode kept = ok(h.get("owner", "/attachments/PATIENT/" + p));
        assertThat(kept.size()).isEqualTo(1);
        assertThat(kept.get(0).path("importedFrom").asText()).isEqualTo("Old EMR");
        refused(file(h, "owner", "404", "f2"), "PATIENT_NOT_HERE");
        // The papers can be the first thing opened for a patient, which is itself written in the record of who read the chart.
        long unread = jdbc.queryForObject("INSERT INTO patients (tenant_id, patient_no, full_name, status, created_at, updated_at) SELECT tenant_id, 'NEVER-1', 'Never Opened', status, created_at, updated_at FROM patients WHERE id = :p RETURNING id", Map.of("p", p), Long.class);
        assertThat(ok(h.get("owner", "/attachments/PATIENT/" + unread)).size()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_access_log WHERE patient_id = :p", Map.of("p", unread), Long.class)).isEqualTo(1);
        refused(file(other, "owner", "7", "f1"), "PATIENT_NOT_HERE");

        assertThat(ok(other.get("admin", "/imports/bills")).size()).isZero();
        assertThat(ok(other.get("admin", "/bills?status=IMPORTED")).path("items").size()).isZero();
    }

    @Test
    void restocking_writes_off_what_expired_and_brings_in_new_batches() throws Exception {
        Hospital h = clinic(), other = clinic();
        h.hire("store", "OFFICE", "HOSPITAL_STOREKEEPER");
        ok(h.post("admin", "/imports/items", m("source", "Old EMR", "warehouseId", h.store, "checkOnly", false, "items", List.of(m("name", "UTEROGESTAN 100MG", "category", "DRUGS", "quantity", 12, "expiryDate", "2026-02-20"), m("name", "TAB ZINC", "category", "DRUGS")))));
        JsonNode need = ok(h.get("admin", "/stock/restock")).get(0);
        long drug = need.path("id").asLong();
        assertThat(need.path("name").asText()).isEqualTo("UTEROGESTAN 100MG");
        assertThat(need.path("usable").decimalValue()).isEqualByComparingTo("0");
        assertThat(need.path("suggested").decimalValue()).isEqualByComparingTo("12");
        String later = TODAY.plusYears(2).toString();
        java.util.function.BiFunction<Map<String, Object>, Integer, Map<String, Object>> form = (line, n) -> m("warehouseId", h.store, "supplierName", "Good Pharma", "invoiceNo", "GP-" + n, "removeExpired", true, "lines", List.of(line));
        // Nobody goes round the approval chain, and nothing expired, undated or wrongly dated comes in.
        refused(h.post("store", "/stock/restock", form.apply(m("productId", drug, "quantity", 30, "unitCost", 100, "batchNo", "N1", "expiryDate", later), 1)), "REQUISITION_REQUIRED");
        refused(h.post("admin", "/stock/restock", form.apply(m("productId", drug, "quantity", 30, "unitCost", 100, "batchNo", "N1", "expiryDate", TODAY.toString()), 1)), "ALREADY_EXPIRED");
        refused(h.post("admin", "/stock/restock", form.apply(m("productId", drug, "quantity", 30, "unitCost", 100, "batchNo", "N1"), 1)), "EXPIRY_REQUIRED");
        refused(h.post("admin", "/stock/restock", form.apply(m("productId", drug, "quantity", 30, "unitCost", 100, "batchNo", "OLD-STOCK", "expiryDate", later), 1)), "BATCH_DIFFERS");
        assertThat(ok(h.get("admin", "/stock?q=UTEROGESTAN")).path("items").get(0).path("quantity").decimalValue()).isEqualByComparingTo("12");

        JsonNode done = ok(h.post("admin", "/stock/restock", form.apply(m("productId", drug, "quantity", 30, "unitCost", 100, "sellingPrice", 150, "batchNo", "N1", "expiryDate", later), 1)));
        assertThat(done.path("writtenOff").asText()).isNotBlank();
        assertThat(done.path("billNo").asText()).isNotBlank();
        JsonNode now = ok(h.get("admin", "/stock?q=UTEROGESTAN")).path("items").get(0);
        assertThat(now.path("quantity").decimalValue()).isEqualByComparingTo("30");
        assertThat(now.path("expiredQuantity").decimalValue()).isEqualByComparingTo("0");
        assertThat(now.path("sellingPrice").decimalValue()).isEqualByComparingTo("150");
        BigDecimal payable = jdbc.queryForObject("SELECT SUM(l.credit - l.debit) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :t AND a.system_key = 'ACCOUNTS_PAYABLE'", Map.of("t", h.id), BigDecimal.class);
        assertThat(payable).isEqualByComparingTo("3000");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(debit - credit), 0) FROM journal_lines WHERE tenant_id = :t", Map.of("t", h.id), BigDecimal.class)).isEqualByComparingTo("0");
        // The same supplier is not added twice, and the item is no longer on the list.
        ok(h.post("owner", "/stock/restock", form.apply(m("productId", drug, "quantity", 5, "unitCost", 110, "batchNo", "N2", "expiryDate", later), 2)));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suppliers WHERE tenant_id = :t AND name = 'Good Pharma'", Map.of("t", h.id), Long.class)).isEqualTo(1);
        assertThat(ok(h.get("admin", "/stock/restock")).toString()).doesNotContain("UTEROGESTAN").contains("TAB ZINC");
        assertStatus(other.post("admin", "/stock/restock", m("warehouseId", other.store, "supplierName", "X", "removeExpired", false, "lines", List.of(m("productId", drug, "quantity", 1, "unitCost", 1, "batchNo", "Z", "expiryDate", later)))), 404);
    }
}
