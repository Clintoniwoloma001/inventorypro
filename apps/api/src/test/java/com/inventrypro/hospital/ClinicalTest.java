package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The clinical side, run the way staff run it: every step is a real request by the person whose job it is. */
class ClinicalTest extends HospitalTest {
    private static final List<String> CHECKS = List.of("Right patient", "Right medicine", "Right dose", "Right route", "Right time");

    private Hospital clinic() throws Exception {
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        return h;
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private long patient(Hospital h, String name) throws Exception {
        return h.made(h.post("desk", "/patients", m("fullName", name, "sex", "FEMALE", "dateOfBirth", "1988-04-12", "phone", "0803" + (1000000 + (int) (Math.random() * 8999999)), "allergies", "")));
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private void refused(Res r, String code) {
        assertThat(r.body().path("code").asText()).as(r.status() + ": " + r.body()).isEqualTo(code);
    }

    private long ward(Hospital h) throws Exception {
        long store = jdbc.queryForObject("INSERT INTO warehouses (tenant_id, branch_id, code, name, status, is_default, created_at, updated_at) SELECT tenant_id, branch_id, 'WARD-A', 'Ward A store', 'ACTIVE', FALSE, created_at, updated_at FROM warehouses WHERE id = :w RETURNING id", Map.of("w", h.store), Long.class);
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("WARD"), "w", store));
        h.department.put("wardStore", store);
        return ok(h.post("owner", "/clinical/wards", m("name", "Ward A", "kind", "WARD", "departmentId", h.department.get("WARD"), "warehouseId", store, "beds", List.of("A1", "A2")))).asLong();
    }

    private BigDecimal at(Hospital h, long item, long store) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :t AND product_id = :p AND warehouse_id = :w", Map.of("t", h.id, "p", item, "w", store), BigDecimal.class);
    }

    private long movements(Hospital h, long item) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :t AND product_id = :p AND movement_type <> 'OPENING'", Map.of("t", h.id, "p", item), Long.class);
    }

    private Map<String, Object> visitOf(long patient, Object... more) {
        Map<String, Object> f = m("patientId", patient, "complaint", "Fever for three days");
        f.putAll(m(more));
        return f;
    }

    @Test
    void from_the_front_desk_to_the_doctor_and_home() throws Exception {
        Hospital h = clinic();
        long para = h.item("Paracetamol 500mg", "PHARMACEUTICALS", true, 10);
        h.open(para, 100, "P-1", TODAY.plusYears(1));
        long p = patient(h, "Ada Obi");
        long visit = h.made(h.post("desk", "/clinical/visits", visitOf(p)));
        refused(h.post("desk", "/clinical/visits", visitOf(p)), "ALREADY_HERE");
        // The front desk runs the queue but never opens the chart.
        assertStatus(h.get("desk", "/clinical/visits/" + visit), 403);
        // The owner is also a doctor here, so the owner opens every chart and each opening is on record. An administrator opens none.
        ok(h.get("owner", "/clinical/patients/" + p + "/chart"));
        assertThat(jdbc.queryForObject("SELECT basis FROM patient_access_log WHERE tenant_id = :t AND patient_id = :p ORDER BY id DESC LIMIT 1", Map.of("t", h.id, "p", p), String.class)).isEqualTo("OWNER");

        assertThat(ok(h.get("nurse", "/clinical/queue?stage=VITALS")).size()).isEqualTo(1);
        ok(h.post("nurse", "/clinical/vitals", m("patientId", p, "encounterId", visit, "readings", List.of(m("code", "TEMP", "value", 38.4), m("code", "WEIGHT", "value", 64), m("code", "HEIGHT", "value", 160)))));
        refused(h.post("nurse", "/clinical/vitals", m("patientId", p, "encounterId", visit, "readings", List.of(m("code", "TEMP", "value", 384)))), "CHECK_VALUE");
        ok(h.post("nurse", "/clinical/visits/" + visit + "/send", m("stage", "DOCTOR", "clinicianId", h.employee.get("doctor"))));

        JsonNode open = ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        assertThat(open.path("complaint").asText()).isEqualTo("Fever for three days");
        assertThat(open.path("patient").path("vitals").toString()).contains("38.4").contains("BMI");
        ok(h.put("doctor", "/clinical/visits/" + visit + "/draft", m("history", "Fever and headache")));
        assertThat(ok(h.get("doctor", "/clinical/visits/" + visit)).path("draft").path("history").asText()).isEqualTo("Fever and headache");

        refused(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("disposition", "OUTPATIENT")), "EMPTY_NOTE");
        JsonNode done = ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Fever and headache", "examination", "Looks well"), "diagnoses", List.of(m("system", "ICD10", "code", "R50.9", "title", "x")),
                "medicines", List.of(m("productId", para, "dose", 2, "doseUnit", "tablet", "unitsPerDose", 2, "route", "Oral", "frequency", "TDS", "durationDays", 3), m("name", "Herbal Syrup X", "form", "SYRUP", "dose", 10, "doseUnit", "ml", "route", "Oral", "frequency", "BD", "durationDays", 5, "quantity", 1)),
                "disposition", "OUTPATIENT", "followUpOn", TODAY.plusDays(21).toString(), "followUp", "Review")));
        assertThat(done.path("waiting").asBoolean()).isFalse();
        // Prescribing moves nothing.
        assertThat(h.held(para)).isEqualByComparingTo("100");
        assertThat(movements(h, para)).isZero();

        // A typed medicine is in the list next time.
        assertThat(ok(h.get("doctor", "/clinical/medicines?q=herbal")).toString()).contains("Herbal Syrup X");

        // Next visit: the last one is there in full.
        long again = h.made(h.post("desk", "/clinical/visits", visitOf(p, "sendTo", "DOCTOR", "complaint", "Review")));
        JsonNode second = ok(h.post("doctor", "/clinical/visits/" + again + "/start", Map.of()));
        String last = second.path("lastVisits").path(0).toString();
        assertThat(last).contains("Fever and headache").contains("Looks well").contains("Fever, unspecified").contains("Paracetamol 500mg").contains("38.4").contains(TODAY.plusDays(21).toString());

        // A signed note is amended, never overwritten.
        long note = second.path("lastVisits").path(0).path("notes").path(0).path("id").asLong();
        ok(h.post("doctor", "/clinical/notes/" + note + "/amend", m("content", m("history", "Fever, headache and cough"), "reason", "Cough was left out")));
        JsonNode versions = ok(h.get("doctor", "/clinical/notes/" + note + "/versions"));
        assertThat(versions.size()).isEqualTo(2);
        assertThat(versions.path(1).toString()).contains("Fever and headache");
        assertThat(ok(h.get("doctor", "/clinical/patients/" + p + "/timeline")).toString()).contains("Registered as").contains("PRESCRIPTION").contains("VITALS").contains("DIAGNOSIS");
    }

    @Test
    void a_dispensed_medicine_given_by_a_nurse_leaves_stock_exactly_once() throws Exception {
        Hospital h = clinic();
        long ward = ward(h), wardStore = h.department.get("wardStore");
        long amox = h.item("Amoxicillin 500mg", "PHARMACEUTICALS", true, 50);
        h.open(amox, 100, "AMX-1", TODAY.plusYears(1));
        long p = patient(h, "Bisi Ade");
        long visit = h.made(h.post("desk", "/clinical/visits", visitOf(p, "arrival", "EMERGENCY", "triage", "RED", "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        long bed = ok(h.get("doctor", "/clinical/wards")).path(0).path("beds").path(0).path("id").asLong();
        JsonNode out = ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Chest infection"), "disposition", "ADMIT", "admit", m("wardId", ward, "bedId", bed, "reason", "Pneumonia"),
                "medicines", List.of(m("productId", amox, "dose", 500, "doseUnit", "mg", "unitsPerDose", 1, "route", "Oral", "frequency", "AS_NEEDED", "durationDays", 5, "quantity", 10)))));
        long order = out.path("prescription").path("id").asLong(), admission = out.path("admission").path("id").asLong();
        assertThat(h.held(amox)).isEqualByComparingTo("100");

        // 10 prescribed, 8 dispensed: exactly 8 leave, 2 stay outstanding.
        long line = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines").path(0).path("id").asLong();
        Map<String, Object> eight = m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 8)));
        long dispensing = h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", eight));
        assertThat(h.held(amox)).isEqualByComparingTo("92");
        assertThat(movements(h, amox)).isEqualTo(1);
        refused(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 3)))), "MORE_THAN_PRESCRIBED");

        // Giving five doses changes no stock at all.
        Map<String, Object> dose = m("outcome", "GIVEN", "identityCheck", "WRISTBAND", "checks", CHECKS);
        for (int i = 0; i < 5; i++) ok(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", dose));
        assertThat(h.held(amox)).isEqualByComparingTo("92");
        assertThat(movements(h, amox)).isEqualTo(1);
        refused(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", m("outcome", "GIVEN", "checks", CHECKS)), "IDENTITY");

        // One spilled: a clinical loss of medicine that already left stock.
        ok(h.post("nurse", "/clinical/losses", m("medicationLineId", line, "kind", "SPILLAGE", "quantity", 1, "reason", "Dropped on the floor")));
        assertThat(h.held(amox)).isEqualByComparingTo("92");

        // Two left: one is given, one returned sealed and put back only after the pharmacist inspects it.
        ok(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", dose));
        long loss = ok(h.post("nurse", "/clinical/losses", m("medicationLineId", line, "kind", "RETURN", "quantity", 1, "reason", "Patient improved"))).path(0).asLong();
        assertThat(h.held(amox)).isEqualByComparingTo("92");
        refused(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", dose), "NOT_DISPENSED");
        assertStatus(h.post("nurse", "/clinical/losses/" + loss + "/inspect", m("restock", true, "note", "Sealed")), 403);
        ok(h.post("pharmacist", "/clinical/losses/" + loss + "/inspect", m("restock", true, "note", "Sealed and in date")));
        assertThat(h.held(amox)).isEqualByComparingTo("93");
        assertThat(movements(h, amox)).isEqualTo(2);

        // The books and the bedside agree: 8 out = 6 given + 1 spilled + 1 back.
        JsonNode t = ok(h.get("pharmacist", "/clinical/prescription-lines/" + line + "/trace"));
        assertThat(t.path("dispensed").asInt()).isEqualTo(8);
        assertThat(t.path("administered").asInt()).isEqualTo(6);
        assertThat(t.path("wasted").asInt()).isEqualTo(1);
        assertThat(t.path("returned").asInt()).isEqualTo(1);
        assertThat(t.path("remaining").asInt()).isZero();
        assertThat(t.path("outstanding").asInt()).isEqualTo(3);
        assertThat(t.path("supplied").path(0).path("givenByName").asText()).isEqualTo("Staff pharmacist");
        assertThat(t.path("supplied").path(0).path("receivedByName").asText()).isEqualTo("Staff nurse");
        assertThat(t.path("supplied").path(0).path("batchNo").asText()).isEqualTo("AMX-1");
        assertThat(t.path("given").path(0).path("nurseName").asText()).isEqualTo("Staff nurse");

        // Ward stock is the other way a dose can reach a patient: moved to the ward (no use), then used once when given.
        h.made(h.post("owner", "/stock/transfers", m("fromWarehouseId", h.store, "toWarehouseId", wardStore, "lines", List.of(m("productId", amox, "quantity", 5, "batchNo", "AMX-1")))));
        assertThat(h.held(amox)).isEqualByComparingTo("93");
        Map<String, Object> fromWard = new LinkedHashMap<>(dose);
        fromWard.put("fromWardStock", true);
        ok(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", fromWard));
        assertThat(h.held(amox)).isEqualByComparingTo("92");
        assertThat(at(h, amox, wardStore)).isEqualByComparingTo("4");
        assertThat(at(h, amox, h.store)).isEqualByComparingTo("88");
        // Every unit missing from the shelves is one dose or one loss.
        BigDecimal used = jdbc.queryForObject("SELECT (SELECT SUM(quantity) FROM medication_administrations WHERE tenant_id = :t) + (SELECT SUM(quantity) FROM medication_losses WHERE tenant_id = :t AND status = 'RECORDED')", Map.of("t", h.id), BigDecimal.class);
        assertThat(new BigDecimal(100).subtract(h.held(amox))).isEqualByComparingTo(used);

        JsonNode board = ok(h.get("nurse", "/clinical/board"));
        assertThat(board.path("patients").path(0).path("category").asText()).isEqualTo("INPATIENT");
        assertThat(board.path("patients").path(0).path("cameAsEmergency").asBoolean()).isTrue();
        JsonNode left = ok(h.post("doctor", "/clinical/admissions/" + admission + "/discharge", m("outcome", "HOME", "summary", m("course", "Treated"))));
        assertThat(left.path("unused").size()).isZero();
    }

    /** Expired medicine is shown everywhere with its date, and neither the pharmacy, a department nor a nurse can give it out. */
    @Test
    void expired_medicine_is_shown_and_never_given() throws Exception {
        Hospital h = clinic();
        long ward = ward(h);
        long amox = h.item("Amoxicillin 500mg", "PHARMACEUTICALS", true, 50);
        h.open(amox, 30, "OLD-1", TODAY.plusDays(40));
        h.open(amox, 20, "NEW-1", TODAY.plusDays(200));
        long p = patient(h, "Dayo Bello");
        h.made(h.post("doctor", "/clinical/admissions", m("patientId", p, "wardId", ward, "reason", "Observation", "source", "REFERRED", "referredFrom", "Hope Clinic", "clinicianId", h.employee.get("doctor"))));
        long order = h.made(h.post("doctor", "/clinical/prescriptions", m("patientId", p, "lines", List.of(m("productId", amox, "dose", 500, "doseUnit", "mg", "unitsPerDose", 1, "route", "Oral", "frequency", "AS_NEEDED", "durationDays", 5, "quantity", 40)))));
        JsonNode l = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines").path(0);
        assertThat(l.path("nextExpiry").asText()).isEqualTo(TODAY.plusDays(40).toString());
        assertThat(l.path("daysLeft").asInt()).isEqualTo(40);
        assertThat(l.path("available").asInt()).isEqualTo(50);
        long line = l.path("id").asLong();
        h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 2)))));

        // Forty-one days pass for the first batch, on the shelf and on the ward.
        jdbc.getJdbcTemplate().execute("DO $$ BEGIN PERFORM set_config('session_replication_role', 'replica', true); UPDATE inventrypro.product_batches SET expiry_date = DATE '" + TODAY.minusDays(1) + "' WHERE tenant_id = " + h.id + " AND batch_no = 'OLD-1';"
                + " UPDATE inventrypro.dispensing_lines SET expiry_date = DATE '" + TODAY.minusDays(1) + "' WHERE tenant_id = " + h.id + " AND batch_no = 'OLD-1'; END $$");

        l = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines").path(0);
        assertThat(l.path("available").asInt()).isEqualTo(20);
        assertThat(l.path("expiredQuantity").asInt()).isEqualTo(28);
        assertThat(l.path("nextExpiry").asText()).isEqualTo(TODAY.plusDays(200).toString());
        JsonNode medicine = ok(h.get("doctor", "/clinical/medicines?q=Amoxicillin")).path(0);
        assertThat(medicine.path("available").asInt()).isEqualTo(20);
        assertThat(medicine.path("expiredQuantity").asInt()).isEqualTo(28);
        JsonNode shelf = ok(h.get("owner", "/stock?q=Amoxicillin")).path("items").path(0);
        assertThat(shelf.path("expiredQuantity").asInt()).isEqualTo(28);
        assertThat(shelf.path("daysLeft").asInt()).isEqualTo(200);

        // Named or not, the expired batch stays where it is.
        refused(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 1, "batchNo", "OLD-1")))), "BATCH_EXPIRED");
        refused(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 21)))), "INSUFFICIENT_STOCK");
        refused(h.post("owner", "/dispensing/department", m("departmentId", h.department.get("WARD"), "warehouseId", h.store, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("productId", amox, "quantity", 1, "batchNo", "OLD-1")))), "BATCH_EXPIRED");

        // The two already on the ward expired there: the nurse sees it and cannot give them.
        JsonNode r = ok(h.get("nurse", "/clinical/round?wardId=" + ward)).path("lines").path(0);
        assertThat(r.path("expiredOnHand").asInt()).isEqualTo(2);
        Map<String, Object> dose = m("outcome", "GIVEN", "identityCheck", "WRISTBAND", "checks", CHECKS);
        refused(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", dose), "BATCH_EXPIRED");
        h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 1)))));
        ok(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", dose));
        assertThat(ok(h.get("nurse", "/clinical/prescription-lines/" + line + "/trace")).path("given").path(0).path("batches").asText()).contains("NEW-1");
        assertThat(h.held(amox)).isEqualByComparingTo("47");
    }

    @Test
    void two_people_cannot_record_the_same_dose() throws Exception {
        Hospital h = clinic();
        long ward = ward(h);
        long amox = h.item("Amoxicillin 500mg", "PHARMACEUTICALS", false, 50);
        h.open(amox, 20, null, null);
        long p = patient(h, "Chi Eze");
        h.made(h.post("doctor", "/clinical/admissions", m("patientId", p, "wardId", ward, "reason", "Observation", "source", "REFERRED", "referredFrom", "Hope Clinic", "clinicianId", h.employee.get("doctor"))));
        long order = h.made(h.post("doctor", "/clinical/prescriptions", m("patientId", p, "lines", List.of(m("productId", amox, "dose", 500, "doseUnit", "mg", "route", "Oral", "frequency", "STAT", "durationDays", 1)))));
        JsonNode l = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines").path(0);
        long line = l.path("id").asLong();
        h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(m("lineId", line, "quantity", 1)))));
        JsonNode round = ok(h.get("nurse", "/clinical/round?wardId=" + ward));
        long dose = round.path("lines").path(0).path("doses").path(0).path("id").asLong();
        assertThat(dose).isPositive();
        Map<String, Object> give = m("doseId", dose, "outcome", "GIVEN", "identityCheck", "NAME_AND_NUMBER", "checks", CHECKS);
        List<Thread> all = new ArrayList<>();
        List<Integer> status = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 4; i++) all.add(Thread.ofVirtual().start(() -> {
            try {
                status.add(h.post("nurse", "/clinical/prescription-lines/" + line + "/give", give).status());
            } catch (Exception e) {
                status.add(0);
            }
        }));
        for (Thread t : all) t.join();
        assertThat(status.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM medication_administrations WHERE tenant_id = :t", Map.of("t", h.id), Long.class)).isEqualTo(1);
        assertThat(h.held(amox)).isEqualByComparingTo("19");
        assertThat(ok(h.get("nurse", "/clinical/board?referred=true")).path("patients").path(0).path("referredFrom").asText()).isEqualTo("Hope Clinic");
    }

    @Test
    void warnings_come_only_from_what_is_recorded_and_early_supply_needs_a_reason() throws Exception {
        Hospital h = clinic();
        long pen = h.item("Penicillin V 250mg", "PHARMACEUTICALS", false, 20);
        h.open(pen, 100, null, null);
        long p = patient(h, "Dayo Ola");
        long visit = h.made(h.post("desk", "/clinical/visits", visitOf(p, "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        Map<String, Object> line = m("productId", pen, "dose", 250, "doseUnit", "mg", "route", "Oral", "frequency", "BD", "durationDays", 5, "refills", 1);
        assertThat(ok(h.post("doctor", "/clinical/prescriptions/check", m("patientId", p, "lines", List.of(line)))).path(0).size()).isZero();
        ok(h.post("doctor", "/clinical/patients/" + p + "/allergies", m("substance", "Penicillin", "reaction", "Rash", "severity", "SEVERE")));
        assertThat(ok(h.post("doctor", "/clinical/prescriptions/check", m("patientId", p, "lines", List.of(line)))).path(0).path(0).path("level").asText()).isEqualTo("HARD_STOP");
        refused(h.post("doctor", "/clinical/prescriptions", m("patientId", p, "encounterId", visit, "lines", List.of(line))), "SAFETY_STOP");
        line.put("overrideReason", "Tested and tolerated in hospital");
        long order = h.made(h.post("doctor", "/clinical/prescriptions", m("patientId", p, "encounterId", visit, "lines", List.of(line))));
        long id = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines").path(0).path("id").asLong();

        // 10 is one full supply for 5 days; the next is not due yet.
        h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "lines", List.of(m("lineId", id, "quantity", 10)))));
        Map<String, Object> more = m("lineId", id, "quantity", 10);
        Res early = h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "lines", List.of(more)));
        assertThat(early.status()).isGreaterThanOrEqualTo(400);
        assertThat(early.body().path("code").asText()).contains("EARLY");
        more.put("earlyReason", "Patient lost the first pack");
        Res withReason = h.post("owner", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "lines", List.of(more)));
        ok(withReason);
        assertThat(h.held(pen)).isEqualByComparingTo("80");
        assertThat(jdbc.queryForObject("SELECT early_reason FROM dispensing_lines WHERE tenant_id = :t AND early_refill", Map.of("t", h.id), String.class)).isEqualTo("Patient lost the first pack");
    }

    @Test
    void the_laboratory_checks_its_own_work_and_deducts_only_what_was_used() throws Exception {
        Hospital h = clinic();
        h.hire("scientist", "OFFICE", "LAB_SCIENTIST");
        h.hire("supervisor", "OFFICE", "LAB_SUPERVISOR");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("OFFICE"), "w", h.store));
        long kit = h.item("Malaria kit", "LAB_REAGENTS", false, 300);
        h.open(kit, 10, null, null);
        long p = patient(h, "Efe Uche");
        long visit = h.made(h.post("desk", "/clinical/visits", visitOf(p, "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        long test = 0;
        for (JsonNode t : ok(h.get("doctor", "/lab/tests"))) if ("MRDT".equals(t.path("code").asText())) test = t.path("id").asLong();
        JsonNode out = ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Fever"), "disposition", "OUTPATIENT", "waitForResults", true, "tests", m("tests", List.of(m("testId", test), m("name", "Widal test"))))));
        assertThat(out.path("waiting").asBoolean()).isTrue();
        assertThat(ok(h.get("doctor", "/lab/tests?q=widal")).size()).isEqualTo(1);
        assertThat(h.held(kit)).isEqualByComparingTo("10");

        JsonNode work = ok(h.get("scientist", "/lab/worklist?view=COLLECT"));
        assertThat(work.size()).isEqualTo(2);
        long a = work.path(0).path("id").asLong(), b = work.path(1).path("id").asLong();
        long specimen = h.made(h.post("nurse", "/lab/collect", m("itemIds", List.of(a, b), "specimen", "Blood")));
        ok(h.post("scientist", "/lab/specimens/" + specimen + "/receive", m("accept", true)));
        ok(h.post("scientist", "/lab/items/" + a + "/repeat", m("failed", true, "reason", "Control line did not show", "warehouseId", h.store, "used", List.of(m("productId", kit, "quantity", 1)))));
        ok(h.post("scientist", "/lab/items/" + a + "/result", m("values", m("result", "Positive"), "abnormal", true, "warehouseId", h.store, "used", List.of(m("productId", kit, "quantity", 1)))));
        assertThat(h.held(kit)).isEqualByComparingTo("8");
        assertStatus(h.post("scientist", "/lab/items/" + a + "/verify", Map.of()), 403);
        // Nothing reaches the doctor until a second person has checked it.
        assertThat(ok(h.get("doctor", "/clinical/visits/" + visit)).path("now").path("tests").toString()).doesNotContain("Positive");
        ok(h.post("supervisor", "/lab/items/" + a + "/verify", Map.of()));
        ok(h.post("supervisor", "/lab/items/" + b + "/result", m("values", m("result", "1:40"))));
        refused(h.post("supervisor", "/lab/items/" + b + "/verify", Map.of()), "SAME_PERSON");
        assertThat(ok(h.get("doctor", "/clinical/queue?stage=DOCTOR")).size()).isZero();
        ok(h.post("scientist", "/lab/items/" + b + "/result", m("values", m("result", "1:40"))));
        ok(h.post("supervisor", "/lab/items/" + b + "/verify", Map.of()));
        // All results in: the patient is back in the doctor's queue by themselves.
        assertThat(ok(h.get("doctor", "/clinical/queue?stage=DOCTOR")).size()).isEqualTo(1);
        assertThat(ok(h.get("doctor", "/clinical/visits/" + visit)).path("now").path("tests").toString()).contains("Positive");

        // A released result is corrected as a new version, and the first is kept.
        refused(h.post("scientist", "/lab/items/" + a + "/result", m("values", m("result", "Negative"))), "REASON_REQUIRED");
        ok(h.post("scientist", "/lab/items/" + a + "/result", m("values", m("result", "Negative"), "amendReason", "Read from the wrong strip")));
        assertThat(ok(h.get("doctor", "/clinical/visits/" + visit)).path("now").path("tests").toString()).contains("Positive");
        ok(h.post("supervisor", "/lab/items/" + a + "/verify", Map.of()));
        assertThat(ok(h.get("supervisor", "/lab/items/" + a)).path("versions").size()).isEqualTo(2);

        ok(h.post("scientist", "/lab/controls", m("testId", test, "lotNo", "L1", "expected", "Positive", "measured", "Positive", "passed", true, "warehouseId", h.store, "used", List.of(m("productId", kit, "quantity", 1)))));
        assertThat(h.held(kit)).isEqualByComparingTo("7");
        JsonNode where = ok(h.get("supervisor", "/clinical/usage/analysis"));
        assertThat(where.path("purposes").size()).isEqualTo(3);
        assertThat(where.path("items").path(0).path("quantity").asInt()).isEqualTo(3);
    }

    @Test
    void only_people_caring_for_a_patient_open_the_chart_and_emergencies_are_reviewed() throws Exception {
        Hospital h = clinic();
        h.hire("other", "OFFICE", "DOCTOR");
        long p = patient(h, "Funmi Kay");
        long visit = h.made(h.post("desk", "/clinical/visits", visitOf(p, "sendTo", "DOCTOR", "clinicianId", h.employee.get("doctor"))));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        refused(h.get("other", "/clinical/patients/" + p + "/chart"), "CHART_RESTRICTED");
        ok(h.post("other", "/clinical/patients/" + p + "/emergency-access", m("reason", "Collapsed in the corridor")));
        ok(h.get("other", "/clinical/patients/" + p + "/chart"));
        JsonNode g = ok(h.get("owner", "/clinical/access"));
        assertThat(g.path(0).path("reason").asText()).isEqualTo("Collapsed in the corridor");
        assertThat(g.path(0).path("opened").asInt()).isEqualTo(1);
        Hospital elsewhere = clinic();
        assertStatus(elsewhere.get("doctor", "/clinical/patients/" + p + "/chart"), 404);
    }
}
