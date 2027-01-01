package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The end of the day: 100 + 30 - 10 - 50 - 2 = 68 expected, 63 counted, 5 missing, and who can say why. */
class AccountabilityTest extends HospitalTest {
    private static final String A = "/accountability";

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private static Map<String, Object> at(String type, double lat, double accuracy) {
        return Map.of("type", type, "latitude", lat, "longitude", LNG, "accuracyM", accuracy);
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private void refused(Res r, String code) {
        assertThat(r.body().path("code").asText()).as(r.status() + ": " + r.body()).isEqualTo(code);
    }

    private JsonNode file(Hospital h, String who, String date, long drug, int counted, String note) throws Exception {
        JsonNode r = ok(h.post(who, A + "/reports", m("warehouseId", h.store, "date", date)));
        long id = r.path("id").asLong();
        ok(h.post(who, A + "/reports/" + id + "/opening", m("note", "")));
        return ok(h.post(who, A + "/reports/" + id + "/submit", m("asOf", r.path("asOf").asLong(), "lines", List.of(m("productId", drug, "batchNo", "B-1", "counted", counted, "note", note)))));
    }

    @Test
    void the_day_is_counted_explained_and_settled() throws Exception {
        Hospital h = hospital();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.hire("second", "PHARM", "PHARMACIST");
        h.hire("head", "PHARM", "DEPARTMENT_HEAD");
        h.hire("desk", "OFFICE", "FRONT_DESK");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("PHARM"), "w", h.store));
        long ward = jdbc.queryForObject("INSERT INTO warehouses (tenant_id, branch_id, code, name, status, is_default, created_at, updated_at) SELECT tenant_id, branch_id, 'WARD-A', 'Ward A store', 'ACTIVE', FALSE, created_at, updated_at FROM warehouses WHERE id = :w RETURNING id", Map.of("w", h.store), Long.class);
        refused(h.post("owner", A + "/rules", m("warehouseId", h.store)), "WHO");
        ok(h.post("owner", A + "/rules", m("warehouseId", h.store, "departmentId", h.department.get("PHARM"), "jobTitle", "")));

        long drug = h.item("Ceftriaxone 1g", "PHARMACEUTICALS", true, 1000);
        h.open(drug, 100, "B-1", TODAY.plusYears(1));
        ok(h.post("pharmacist", "/attendance/clock", at("CLOCK_IN", LAT, 10)));
        jdbc.update("UPDATE attendance_records SET clock_in_at = clock_in_at - INTERVAL '3 minutes' WHERE tenant_id = :t", Map.of("t", h.id));

        // Yesterday's count agreed, so today opens on exactly 100.
        JsonNode before = file(h, "pharmacist", TODAY.minusDays(1).toString(), drug, 100, null);
        assertThat(before.path("lines").path(0).path("variance").asInt()).isZero();

        h.open(drug, 30, "B-1", TODAY.plusYears(1));
        h.made(h.post("owner", "/stock/transfers", m("fromWarehouseId", h.store, "toWarehouseId", ward, "lines", List.of(m("productId", drug, "quantity", 10, "batchNo", "B-1")))));
        long p = h.made(h.post("desk", "/patients", m("fullName", "Chidi Eze", "phone", "08031112223", "allergies", "")));
        h.made(h.post("pharmacist", "/dispensing/patient", m("patientId", p, "warehouseId", h.store, "receivedByName", "Chidi Eze", "receivedByRelation", "Self", "lines", List.of(m("productId", drug, "quantity", 50, "daysSupply", 5, "directions", "As directed")))));
        h.made(h.post("pharmacist", "/clinical/usage", m("warehouseId", h.store, "purpose", "WASTAGE", "notes", "Two vials broke", "lines", List.of(m("productId", drug, "quantity", 2, "batchNo", "B-1")))));

        // Leaving is refused in the agreed words, with the report to open.
        Res stop = h.post("pharmacist", "/attendance/clock", at("CLOCK_OUT", LAT, 10));
        refused(stop, "END_OF_DAY_REPORT_REQUIRED");
        assertThat(stop.body().toString()).contains("You have outstanding departmental accountability records. Please complete and submit your end-of-day report before clocking out.").contains("\"reports\"");

        JsonNode draft = ok(h.post("pharmacist", A + "/reports", m("warehouseId", h.store, "date", TODAY.toString())));
        long report = draft.path("id").asLong(), asOf = draft.path("asOf").asLong();
        JsonNode l = draft.path("lines").path(0);
        assertThat(List.of(l.path("opening").asInt(), l.path("receipts").asInt(), l.path("transfersOut").asInt(), l.path("patientUse").asInt(), l.path("wastage").asInt(), l.path("expected").asInt())).containsExactly(100, 30, 10, 50, 2, 68);
        Map<String, Object> count = m("productId", drug, "batchNo", "B-1", "counted", 63, "note", "Five vials not on the shelf");
        refused(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", asOf, "lines", List.of(count))), "OPENING_NOT_CONFIRMED");
        ok(h.post("pharmacist", A + "/reports/" + report + "/opening", m("note", "Agreed")));
        refused(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", asOf - 1, "lines", List.of(count))), "STOCK_MOVED");
        refused(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", asOf, "lines", List.of())), "COUNT_MISSING");
        refused(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", asOf, "lines", List.of(m("productId", drug, "batchNo", "B-1", "counted", 63)))), "EXPLAIN_DIFFERENCE");
        JsonNode done = ok(h.post("pharmacist", A + "/reports/" + report + "/submit", m("asOf", asOf, "lines", List.of(count))));
        assertThat(done.path("lines").path(0).path("variance").asInt()).isEqualTo(-5);
        assertThat(done.path("lines").path(0).path("varianceValue").asInt()).isEqualTo(-5000);
        // A count never changes the stock by itself.
        assertThat(h.held(drug)).isEqualByComparingTo("78");
        ok(h.post("pharmacist", "/attendance/clock", at("CLOCK_OUT", LAT, 10)));

        assertStatus(h.post("pharmacist", A + "/reports/" + report + "/approve", m("note", "")), 403);
        assertStatus(h.get("pharmacist", A + "/variances"), 403);
        ok(h.post("head", A + "/reports/" + report + "/approve", m("note", "Seen")));

        long v = ok(h.get("head", A + "/variances?status=OPEN")).path(0).path("id").asLong();
        JsonNode d = ok(h.get("head", A + "/variances/" + v));
        assertThat(d.path("entries").size()).isEqualTo(4);
        assertThat(d.toString()).contains("Staff pharmacist").contains("WASTAGE").contains("TRANSFER_OUT").contains("patientNo").contains("\"onDuty\"");
        int sum = d.path("opening").asInt();
        for (JsonNode e : d.path("entries")) sum += e.path("quantity").asInt();
        assertThat(sum).isEqualTo(d.path("expected").asInt()).isEqualTo(68);

        // Evidence that clears somebody is asked for as plainly as the explanation.
        long x = ok(h.post("head", A + "/variances/" + v + "/ask", m("employeeId", h.employee.get("pharmacist"), "question", "Where did the five vials go?"))).asLong();
        assertThat(ok(h.get("pharmacist", A + "/mine")).path("explanations").size()).isEqualTo(1);
        assertStatus(h.get("second", A + "/explanations/" + x), 404);
        Map<String, Object> answer = m("explanation", "The evening shift lent five vials to the ward without a transfer.", "witnesses", "Staff second", "exculpatory", "The ward's register shows five vials received at 18:10.");
        refused(h.post("second", A + "/explanations/" + x, answer), "NOT_YOURS");
        refused(h.post("head", A + "/explanations/" + x + "/review", m("decision", "ACCEPTED", "note", "Too early")), "NOT_ANSWERED");
        ok(h.post("pharmacist", A + "/explanations/" + x, answer));
        refused(h.post("pharmacist", A + "/explanations/" + x, answer), "ALREADY_ANSWERED");
        ok(h.post("head", A + "/explanations/" + x + "/review", m("decision", "ACCEPTED", "note", "The register agrees")));
        refused(h.post("head", A + "/variances/" + v + "/settle", m("determination", "UNRECORDED_USE", "note", "Lent to the ward without paperwork", "adjust", false)), "ADJUSTMENT_NEEDED");
        ok(h.post("head", A + "/variances/" + v + "/settle", m("determination", "UNRECORDED_USE", "note", "Lent to the ward without paperwork", "correctiveAction", "No loan without a transfer", "adjust", true)));
        refused(h.post("head", A + "/variances/" + v + "/settle", m("determination", "LOSS", "note", "Settling it a second time", "adjust", true)), "ALREADY_DECIDED");
        assertThat(h.held(drug)).isEqualByComparingTo("73");

        // Management's report: sixteen sections, the same figures on screen, in Excel and in the PDF.
        JsonNode book = ok(h.get("owner", A + "/management?from=" + TODAY + "&to=" + TODAY));
        assertThat(book.path("sections").size()).isEqualTo(16);
        for (JsonNode s : book.path("sections")) if (!List.of("Pending explanations", "Opening inventory").contains(s.path("title").asText())) assertThat(s.path("rows").size()).as(s.path("title").asText()).isPositive();
        assertStatus(h.get("owner", A + "/management/file?format=xlsx&from=" + TODAY + "&to=" + TODAY), 200);
        assertStatus(h.get("owner", A + "/management/file?format=pdf&from=" + TODAY + "&to=" + TODAY), 200);
        assertThat(ok(h.get("owner", A + "/centre")).path("open").path("n").asInt()).isZero();
        ok(h.get("owner", "/clinical/analytics?step=week"));
        ok(h.get("owner", "/clinical/quality"));
        ok(h.get("pharmacist", "/clinical/home"));
        ok(h.get("owner", "/patients?category=OUTPATIENT&status=ACTIVE&from=" + TODAY));
    }

    @Test
    void a_known_difference_is_raised_once_and_an_emergency_never_waits() throws Exception {
        Hospital h = hospital();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        jdbc.update("UPDATE warehouses SET department_id = :d WHERE id = :w", Map.of("d", h.department.get("PHARM"), "w", h.store));
        ok(h.post("owner", A + "/rules", m("warehouseId", h.store, "departmentId", h.department.get("PHARM"))));
        long drug = h.item("Gauze roll", "MEDICAL_CONSUMABLES", true, 200);
        h.open(drug, 20, "B-1", TODAY.plusYears(1));
        file(h, "pharmacist", TODAY.minusDays(1).toString(), drug, 18, "Two not found");
        JsonNode next = file(h, "pharmacist", TODAY.toString(), drug, 18, null);
        assertThat(next.path("lines").path(0).path("carried").asInt()).isEqualTo(-2);
        assertThat(ok(h.get("owner", A + "/variances?status=OPEN")).size()).isEqualTo(1);

        h.hire("second", "PHARM", "PHARMACIST");
        long ward = jdbc.queryForObject("INSERT INTO warehouses (tenant_id, branch_id, department_id, code, name, status, is_default, created_at, updated_at) SELECT tenant_id, branch_id, department_id, 'W2', 'Night store', 'ACTIVE', FALSE, created_at, updated_at FROM warehouses WHERE id = :w RETURNING id", Map.of("w", h.store), Long.class);
        ok(h.post("owner", A + "/rules", m("warehouseId", ward, "employeeId", h.employee.get("second"))));
        ok(h.post("second", "/attendance/clock", at("CLOCK_IN", LAT, 10)));
        jdbc.update("UPDATE attendance_records SET clock_in_at = clock_in_at - INTERVAL '3 minutes' WHERE tenant_id = :t", Map.of("t", h.id));
        refused(h.post("second", "/attendance/clock", at("CLOCK_OUT", LAT, 10)), "END_OF_DAY_REPORT_REQUIRED");
        assertStatus(h.post("second", A + "/permits", m("employeeId", h.employee.get("second"), "reason", "I want to go")), 403);
        ok(h.post("second", A + "/emergency-exit", m("reason", "Called to an emergency at home")));
        ok(h.post("second", "/attendance/clock", at("CLOCK_OUT", LAT, 10)));
        JsonNode open = ok(h.get("owner", A + "/centre")).path("exceptions");
        assertThat(open.path(0).path("status").asText()).isEqualTo("OPEN");
        ok(h.post("owner", A + "/exceptions/" + open.path(0).path("id").asLong() + "/review", m("note", "Understood")));
        // The report is still owed; filing it closes the exception.
        JsonNode r = ok(h.post("second", A + "/reports", m("warehouseId", ward)));
        ok(h.post("second", A + "/reports/" + r.path("id").asLong() + "/opening", m("note", "")));
        ok(h.post("second", A + "/reports/" + r.path("id").asLong() + "/submit", m("asOf", r.path("asOf").asLong(), "lines", List.of())));
        assertThat(jdbc.queryForObject("SELECT status FROM clock_out_exceptions WHERE tenant_id = :t", Map.of("t", h.id), String.class)).isEqualTo("RECONCILED");
    }

    @Test
    void a_ward_is_handed_over_and_accepted_by_the_person_taking_over() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "NURSE");
        h.hire("night", "WARD", "NURSE");
        long ward = ok(h.post("owner", "/clinical/wards", m("name", "Ward A", "kind", "WARD", "departmentId", h.department.get("WARD"), "warehouseId", h.store, "beds", List.of("A1")))).asLong();
        h.item("Gauze roll", "MEDICAL_CONSUMABLES", false, 200);
        assertThat(ok(h.get("nurse", "/clinical/handovers/prepare?wardId=" + ward)).path("colleagues").size()).isEqualTo(1);
        long id = h.made(h.post("nurse", "/clinical/handovers", m("wardId", ward, "toEmployeeId", h.employee.get("night"), "observations", "Quiet night")));
        refused(h.post("nurse", "/clinical/handovers/" + id + "/acknowledge", m("note", "")), "NOT_YOURS");
        ok(h.post("night", "/clinical/handovers/" + id + "/acknowledge", m("note", "Taken over")));
        refused(h.post("night", "/clinical/handovers/" + id + "/acknowledge", m("note", "")), "ALREADY_ACCEPTED");
        assertThat(ok(h.get("night", "/clinical/handovers")).path(0).path("status").asText()).isEqualTo("ACKNOWLEDGED");
        ok(h.get("nurse", "/clinical/home"));
    }
}
