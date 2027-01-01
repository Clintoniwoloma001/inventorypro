package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The four scenarios the hospital agreed to accept the system on, step by step in its own order, each step a real request by the person whose job it is. */
class AcceptanceScenariosTest extends HospitalTest {
    private static final List<String> CHECKS = List.of("Right patient", "Right medicine", "Right dose", "Right route", "Right time");
    private static final String A = "/accountability";
    private char scenario;
    private int step;

    private void step(String what) {
        System.out.println("SCENARIO " + scenario + " " + ++step + ". " + what);
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError("Scenario " + scenario + " after step " + step + ": " + r.status() + ": " + r.body());
        return r.body();
    }

    private Hospital begin(char c) throws Exception {
        scenario = c;
        step = 0;
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("doctor", "WARD", "DOCTOR");
        return h;
    }

    private static Map<String, Object> at(String type, double lat, double accuracy) {
        return Map.of("type", type, "latitude", lat, "longitude", LNG, "accuracyM", accuracy);
    }

    private BigDecimal inStore(Hospital h, long item, long store) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :t AND product_id = :p AND warehouse_id = :w", Map.of("t", h.id, "p", item, "w", store), BigDecimal.class);
    }

    private long store(Hospital h, String department) {
        long s = jdbc.queryForObject("INSERT INTO warehouses (tenant_id, branch_id, code, name, status, is_default, created_at, updated_at) SELECT tenant_id, branch_id, 'WARD-A', 'Ward A store', 'ACTIVE', FALSE, created_at, updated_at FROM warehouses WHERE id = :w RETURNING id", Map.of("w", h.store), Long.class);
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get(department), "w", s));
        return s;
    }

    private long patient(Hospital h, String name) throws Exception {
        return h.made(h.post("desk", "/patients", m("fullName", name, "sex", "FEMALE", "dateOfBirth", "1988-04-12", "phone", "0803" + (1000000 + (int) (Math.random() * 8999999)), "allergies", "")));
    }

    @Test
    void scenario_a_consultation_and_medication() throws Exception {
        Hospital h = begin('A');
        h.hire("nurse", "WARD", "NURSE");
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        long wardStore = store(h, "WARD");
        long ward = ok(h.post("owner", "/clinical/wards", m("name", "Ward A", "kind", "WARD", "departmentId", h.department.get("WARD"), "warehouseId", wardStore, "beds", List.of("A1")))).asLong();
        long amox = h.item("Amoxicillin 500mg", "PHARMACEUTICALS", true, 50), para = h.item("Paracetamol 500mg", "PHARMACEUTICALS", true, 10);
        h.open(amox, 100, "AMX-OLD", TODAY.plusMonths(2));
        h.open(amox, 100, "AMX-NEW", TODAY.plusYears(1));
        h.open(para, 200, "PCM-1", TODAY.plusYears(1));

        long p = patient(h, "Scenario Patient");
        step("Patient registered");
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", p, "complaint", "Cough and fever")));
        step("Consultation created");
        ok(h.post("nurse", "/clinical/vitals", m("patientId", p, "encounterId", visit, "readings", List.of(m("code", "TEMP", "value", 38.6), m("code", "WEIGHT", "value", 64)))));
        ok(h.post("nurse", "/clinical/visits/" + visit + "/send", m("stage", "DOCTOR", "clinicianId", h.employee.get("doctor"))));
        step("Vital signs recorded");
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        long bed = ok(h.get("doctor", "/clinical/wards")).path(0).path("beds").path(0).path("id").asLong();
        JsonNode out = ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Cough and fever for four days", "examination", "Crackles on the right"), "diagnoses", List.of(m("system", "ICD10", "code", "R50.9", "title", "x")),
                "medicines", List.of(m("productId", amox, "dose", 500, "doseUnit", "mg", "unitsPerDose", 1, "route", "Oral", "frequency", "AS_NEEDED", "durationDays", 5, "quantity", 15), m("productId", para, "dose", 2, "doseUnit", "tablet", "unitsPerDose", 2, "route", "Oral", "frequency", "AS_NEEDED", "durationDays", 3, "quantity", 12)),
                "disposition", "ADMIT", "admit", m("wardId", ward, "bedId", bed, "reason", "Chest infection"))));
        JsonNode record = ok(h.get("doctor", "/clinical/visits/" + visit));
        assertThat(record.toString()).contains("Crackles on the right");
        step("Clinical notes documented");
        assertThat(record.toString()).contains("R50.9");
        step("Diagnosis added");
        long order = out.path("prescription").path("id").asLong();
        assertThat(h.held(amox)).isEqualByComparingTo("200");
        assertThat(h.held(para)).isEqualByComparingTo("200");
        step("Two medicines prescribed; stock unchanged: amoxicillin 200, paracetamol 200");
        assertThat(ok(h.get("pharmacist", "/clinical/pharmacy")).toString()).contains("Scenario Patient");
        step("Prescription is in the pharmacy's queue");
        JsonNode lines = ok(h.get("pharmacist", "/clinical/pharmacy/" + order)).path("lines");
        assertThat(lines.size()).isEqualTo(2);
        long la = 0, lp = 0;
        for (JsonNode l : lines) {
            if (l.toString().contains("Amoxicillin")) la = l.path("id").asLong();
            else lp = l.path("id").asLong();
            ok(h.post("pharmacist", "/clinical/prescription-lines/" + l.path("id").asLong() + "/act", m("action", "ACCEPT")));
        }
        step("Pharmacist reviewed and accepted both lines");
        h.made(h.post("pharmacist", "/clinical/pharmacy/" + order + "/dispense", m("warehouseId", h.store, "identityChecked", true, "receivedByEmployeeId", h.employee.get("nurse"),
                "lines", List.of(m("lineId", la, "quantity", 9, "batchNo", "AMX-OLD"), m("lineId", lp, "quantity", 12)))));
        assertThat(ok(h.get("pharmacist", "/clinical/prescription-lines/" + la + "/trace")).path("supplied").path(0).path("batchNo").asText()).isEqualTo("AMX-OLD");
        step("Batch AMX-OLD chosen");
        step("Dispensed 9 of 15 amoxicillin and 12 paracetamol");
        assertThat(h.held(amox)).isEqualByComparingTo("191");
        assertThat(h.held(para)).isEqualByComparingTo("188");
        step("Stock fell by exactly what was dispensed: 200 to 191, 200 to 188");
        assertThat(ok(h.get("pharmacist", "/dispensing?patientId=" + p)).toString()).contains("Amoxicillin").contains("Paracetamol");
        step("Dispensing is on the patient's record");
        h.made(h.post("owner", "/stock/transfers", m("fromWarehouseId", h.store, "toWarehouseId", wardStore, "lines", List.of(m("productId", para, "quantity", 20, "batchNo", "PCM-1")))));
        assertThat(h.held(para)).isEqualByComparingTo("188");
        assertThat(inStore(h, para, wardStore)).isEqualByComparingTo("20");
        step("20 paracetamol moved to the ward store; the hospital's total is unchanged");
        JsonNode round = ok(h.get("nurse", "/clinical/round?wardId=" + ward));
        assertThat(round.path("lines").size()).isEqualTo(2);
        step("Both medicines are on the nurse's medicine round");
        Map<String, Object> dose = m("outcome", "GIVEN", "identityCheck", "WRISTBAND", "checks", CHECKS);
        ok(h.post("nurse", "/clinical/prescription-lines/" + la + "/give", dose));
        ok(h.post("nurse", "/clinical/prescription-lines/" + lp + "/give", dose));
        step("Nurse gave one dose of each");
        JsonNode t = ok(h.get("pharmacist", "/clinical/prescription-lines/" + la + "/trace"));
        assertThat(t.path("administered").asInt()).isEqualTo(1);
        assertThat(t.path("given").path(0).path("nurseName").asText()).isEqualTo("Staff nurse");
        step("Administration recorded with the nurse's name");
        assertThat(h.held(amox)).isEqualByComparingTo("191");
        assertThat(h.held(para)).isEqualByComparingTo("188");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :t AND product_id = :p AND movement_type <> 'OPENING'", Map.of("t", h.id, "p", amox), Long.class)).isEqualTo(1);
        // Opening less dispensed equals what is held, and dispensed equals given plus what the ward still has in hand.
        assertThat(t.path("dispensed").asInt()).isEqualTo(9).isEqualTo(t.path("administered").asInt() + t.path("remaining").asInt());
        step("Not deducted again: amoxicillin still 191, one stock movement; 9 dispensed = 1 given + 8 in hand");
        assertThat(ok(h.get("doctor", "/clinical/patients/" + p + "/timeline")).toString()).contains("DISPENSED").contains("GIVEN");
        step("Medicine history updated");
        assertThat(t.toString()).contains("Staff pharmacist").contains("Staff nurse").contains("AMX-OLD");
        assertStatus(h.get("owner", "/clinical/prescription-lines/" + la + "/trace"), 200);
        step("Management can trace prescription, batch, pharmacist and nurse");
        assertThat(step).isEqualTo(19);
    }

    @Test
    void scenario_b_laboratory() throws Exception {
        Hospital h = begin('B');
        h.hire("nurse", "WARD", "NURSE");
        h.hire("scientist", "OFFICE", "LAB_SCIENTIST");
        h.hire("supervisor", "OFFICE", "LAB_SUPERVISOR");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("OFFICE"), "w", h.store));
        long kit = h.item("Malaria kit", "LAB_REAGENTS", false, 300);
        h.open(kit, 10, null, null);
        long p = patient(h, "Scenario Patient");
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", p, "complaint", "Fever", "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", Map.of()));
        long test = 0;
        for (JsonNode t : ok(h.get("doctor", "/lab/tests"))) if ("MRDT".equals(t.path("code").asText())) test = t.path("id").asLong();
        ok(h.post("doctor", "/clinical/visits/" + visit + "/finish", m("note", m("history", "Fever"), "disposition", "OUTPATIENT", "waitForResults", true, "tests", m("tests", List.of(m("testId", test))))));
        assertThat(h.held(kit)).isEqualByComparingTo("10");
        step("Doctor ordered a malaria test; no kit deducted by the order");
        JsonNode work = ok(h.get("scientist", "/lab/worklist?view=COLLECT"));
        assertThat(work.size()).isEqualTo(1);
        long i = work.path(0).path("id").asLong();
        step("Laboratory received the order");
        long specimen = h.made(h.post("nurse", "/lab/collect", m("itemIds", List.of(i), "specimen", "Blood")));
        step("Specimen collected");
        ok(h.post("scientist", "/lab/specimens/" + specimen + "/receive", m("accept", true)));
        step("Specimen accepted and processed");
        ok(h.post("scientist", "/lab/items/" + i + "/result", m("values", m("result", "Positive"), "abnormal", true, "warehouseId", h.store, "used", List.of(m("productId", kit, "quantity", 1)))));
        assertThat(ok(h.get("doctor", "/clinical/visits/" + visit)).path("now").path("tests").toString()).doesNotContain("Positive");
        step("Result entered; the doctor cannot see it yet");
        assertStatus(h.post("scientist", "/lab/items/" + i + "/verify", Map.of()), 403);
        ok(h.post("supervisor", "/lab/items/" + i + "/verify", Map.of()));
        step("Supervisor verified; the scientist was refused");
        assertThat(jdbc.queryForObject("SELECT status FROM lab_items WHERE id = :i", Map.of("i", i), String.class)).isEqualTo("RELEASED");
        step("Result released");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND user_id = :u AND title ILIKE '%result%'", Map.of("t", h.id, "u", h.user.get("doctor")), Long.class)).isPositive();
        assertThat(ok(h.get("doctor", "/clinical/queue?stage=DOCTOR")).size()).isEqualTo(1);
        step("Doctor notified, and the patient is back in the queue");
        assertThat(ok(h.get("doctor", "/clinical/patients/" + p + "/timeline?kind=LAB")).toString()).contains("Result Positive (abnormal)");
        step("Result is in the patient's chart");
        assertThat(h.held(kit)).isEqualByComparingTo("9");
        JsonNode used = ok(h.get("supervisor", "/clinical/usage/analysis"));
        assertThat(used.path("items").path(0).path("quantity").asInt()).isEqualTo(1);
        step("One kit used and recorded; laboratory stock 10 to 9 agrees");
        assertThat(step).isEqualTo(10);
    }

    @Test
    void scenario_c_end_of_day_accountability() throws Exception {
        Hospital h = begin('C');
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.hire("head", "PHARM", "DEPARTMENT_HEAD");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("PHARM"), "w", h.store));
        long ward = store(h, "WARD");
        ok(h.post("owner", A + "/rules", m("warehouseId", h.store, "departmentId", h.department.get("PHARM"), "jobTitle", "")));
        long drug = h.item("Ceftriaxone 1g", "PHARMACEUTICALS", true, 1000);
        h.open(drug, 100, "B-1", TODAY.plusYears(1));
        ok(h.post("pharmacist", "/attendance/clock", at("CLOCK_IN", LAT, 10)));
        jdbc.update("UPDATE attendance_records SET clock_in_at = clock_in_at - INTERVAL '3 minutes' WHERE tenant_id = :t", Map.of("t", h.id));
        step("Pharmacist clocked in");
        JsonNode before = ok(h.post("pharmacist", A + "/reports", m("warehouseId", h.store, "date", TODAY.minusDays(1).toString())));
        ok(h.post("pharmacist", A + "/reports/" + before.path("id").asLong() + "/opening", m("note", "")));
        ok(h.post("pharmacist", A + "/reports/" + before.path("id").asLong() + "/submit", m("asOf", before.path("asOf").asLong(), "lines", List.of(m("productId", drug, "batchNo", "B-1", "counted", 100)))));
        step("Opening stock established: 100");
        h.open(drug, 30, "B-1", TODAY.plusYears(1));
        step("30 received");
        long p = patient(h, "Scenario Patient");
        h.made(h.post("pharmacist", "/dispensing/patient", m("patientId", p, "warehouseId", h.store, "receivedByName", "Scenario Patient", "receivedByRelation", "Self", "lines", List.of(m("productId", drug, "quantity", 50, "daysSupply", 5, "directions", "As directed")))));
        step("50 dispensed");
        h.made(h.post("owner", "/stock/transfers", m("fromWarehouseId", h.store, "toWarehouseId", ward, "lines", List.of(m("productId", drug, "quantity", 10, "batchNo", "B-1")))));
        step("10 moved to the ward");
        h.made(h.post("pharmacist", "/clinical/usage", m("warehouseId", h.store, "purpose", "WASTAGE", "notes", "Two vials broke", "lines", List.of(m("productId", drug, "quantity", 2, "batchNo", "B-1")))));
        step("2 wasted");
        assertThat(h.post("pharmacist", "/attendance/clock", at("CLOCK_OUT", LAT, 10)).body().path("code").asText()).isEqualTo("END_OF_DAY_REPORT_REQUIRED");
        JsonNode draft = ok(h.post("pharmacist", A + "/reports", m("warehouseId", h.store, "date", TODAY.toString())));
        long report = draft.path("id").asLong();
        ok(h.post("pharmacist", A + "/reports/" + report + "/opening", m("note", "Agreed")));
        JsonNode done = ok(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", draft.path("asOf").asLong(), "lines", List.of(m("productId", drug, "batchNo", "B-1", "counted", 63, "note", "Five vials not on the shelf")))));
        step("Closing count entered: 63");
        ok(h.post("pharmacist", "/attendance/clock", at("CLOCK_OUT", LAT, 10)));
        step("Report submitted; clock-out was refused until then");
        JsonNode l = done.path("lines").path(0);
        assertThat(l.path("expected").asInt()).isEqualTo(100 + 30 - 50 - 10 - 2);
        step("Expected stock worked out: 100 + 30 - 50 - 10 - 2 = 68");
        assertThat(l.path("counted").asInt()).isEqualTo(63);
        step("Expected 68 compared with counted 63");
        assertThat(l.path("variance").asInt()).isEqualTo(-5);
        long v = ok(h.get("head", A + "/variances?status=OPEN")).path(0).path("id").asLong();
        step("Difference of 5 raised");
        JsonNode d = ok(h.get("head", A + "/variances/" + v));
        int sum = d.path("opening").asInt();
        for (JsonNode e : d.path("entries")) sum += e.path("quantity").asInt();
        assertThat(sum).isEqualTo(68);
        assertThat(d.toString()).contains("Staff pharmacist");
        step("Its four transactions and the staff on duty are shown, and add up to 68");
        long x = ok(h.post("head", A + "/variances/" + v + "/ask", m("employeeId", h.employee.get("pharmacist"), "question", "Where did the five vials go?"))).asLong();
        step("Written explanation requested");
        ok(h.post("pharmacist", A + "/explanations/" + x, m("explanation", "The evening shift lent five vials to the ward without a transfer.", "witnesses", "Staff head", "exculpatory", "The ward's register shows five vials received at 18:10.")));
        step("Explanation and evidence submitted");
        ok(h.post("head", A + "/explanations/" + x + "/review", m("decision", "ACCEPTED", "note", "The register agrees")));
        step("Response reviewed");
        ok(h.post("head", A + "/variances/" + v + "/settle", m("determination", "UNRECORDED_USE", "note", "Lent to the ward without paperwork", "correctiveAction", "No loan without a transfer", "adjust", true)));
        assertThat(inStore(h, drug, h.store)).isEqualByComparingTo("63");
        step("Resolved; the books now say 63, as counted");
        JsonNode after = ok(h.get("owner", A + "/variances/" + v));
        assertThat(after.toString()).contains("lent five vials").contains("The register agrees").contains("Lent to the ward without paperwork");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t", Map.of("t", h.id), Long.class)).isPositive();
        step("The whole trail is still there");
        assertThat(step).isEqualTo(17);
    }

    @Test
    void scenario_d_public_booking() throws Exception {
        Hospital h = begin('D');
        LocalDate day = TODAY.plusDays(3);
        JsonNode setup = ok(h.get("owner", "/appointments/setup"));
        long specialty = setup.path("specialties").path(0).path("id").asLong();
        List<Map<String, Object>> week = new ArrayList<>();
        for (int i = 1; i <= 7; i++) week.add(m("weekday", i, "startTime", "09:00", "endTime", "12:00"));
        long doctor = ok(h.post("owner", "/appointments/doctors", m("employeeId", h.employee.get("doctor"), "specialtyId", specialty, "displayName", "Dr Staff", "publicBooking", true, "slotMinutes", 30, "maxPerDay", 2, "followRoster", false, "sessions", week))).asLong();
        ok(h.post("owner", "/appointments/links", m("name", "Website")));
        String url = ok(h.get("owner", "/appointments/links")).path(0).path("url").asText(), base = "/api/public/booking/" + url.substring(url.lastIndexOf('/') + 1);
        step("Owner created a booking link");
        JsonNode page = ok(get(base, null));
        step("Link opened without signing in");
        assertThat(page.path("doctors").path(0).path("specialtyName").asText()).isEqualTo(setup.path("specialties").path(0).path("name").asText());
        step("Specialty chosen");
        assertThat(page.path("doctors").toString()).contains("Dr Staff");
        step("Doctor chosen");
        JsonNode days = ok(get(base + "/times?doctorId=" + doctor + "&from=" + day, null)).path("days");
        assertThat(days.size()).isPositive();
        step("Available dates shown");
        step("Date chosen");
        JsonNode slots = days.path(0).path("slots");
        assertThat(slots.size()).isEqualTo(6);
        step("Six free times shown");
        Map<String, Object> form = m("doctorId", doctor, "typeId", page.path("types").path(0).path("id").asLong(), "startsAt", slots.path(0).path("startsAt").asText(), "fullName", "Public Person", "phone", "08030000001", "email", "public.person@patients.test", "complaint", "Headache", "returning", false);
        step("Details and complaint entered");
        JsonNode booked = ok(postOnce(base, null, form));
        Map<String, Object> taken = new LinkedHashMap<>(form);
        taken.put("phone", "08030000002");
        taken.put("fullName", "Second Person");
        assertThat(postOnce(base, null, taken).status()).isNotEqualTo(200);
        step("Availability checked: the same time cannot be booked twice");
        assertThat(booked.path("status").asText()).isEqualTo("CONFIRMED");
        step("Booking confirmed");
        assertThat(ok(h.get("doctor", "/appointments?from=" + day + "&to=" + day)).toString()).contains("Public Person");
        step("It is on the doctor's list");
        assertThat(booked.path("bookingRef").asText()).matches("[A-Z0-9]{8}");
        step("Patient has a booking reference");
        assertThat(step).isEqualTo(12);
    }
}
