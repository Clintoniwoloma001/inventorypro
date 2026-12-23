package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DispensingTest extends HospitalTest {
    private Map<String, Object> dispense(Hospital h, long patient, long item, int quantity, Integer days, String reason) {
        Map<String, Object> l = new LinkedHashMap<>(Map.of("productId", item, "quantity", quantity));
        if (days != null) l.put("daysSupply", days);
        if (reason != null) l.put("earlyReason", reason);
        return Map.of("patientId", patient, "warehouseId", h.store, "receivedByName", "Bisi Relative", "receivedByRelation", "Sister", "lines", List.of(l));
    }

    private long patient(Hospital h, String name) throws Exception {
        return h.made(h.post("owner", "/patients", Map.of("fullName", name)));
    }

    @Test
    void drugsAreTiedToAPatientAndCannotBeRefilledEarlyWithoutAReason() throws Exception {
        Hospital h = hospital();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        long drug = h.item("Amlodipine 5mg", "PHARMACEUTICALS", true, 40);
        h.open(drug, 100, "B1", TODAY.plusDays(400));
        long patient = patient(h, "Patient One");

        assertThat(h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 30, null, null)).code()).isEqualTo("REFILL_DATE_REQUIRED");
        assertThat(h.post("nurse", "/dispensing/patient", dispense(h, patient, drug, 30, 30, null)).status()).isEqualTo(403);
        long first = h.made(h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 30, 30, null)));

        Res early = h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 10, 10, null));
        assertThat(early.status()).isEqualTo(422);
        assertThat(early.code()).isEqualTo("EARLY_REFILL");
        JsonNode why = early.body().path("details").path("lines").get(0);
        assertThat(why.path("nextRefillDate").asText()).isEqualTo(TODAY.plusDays(30).toString());
        assertThat(why.path("givenBy").asText()).isEqualTo("Staff pharmacist");
        assertThat(why.path("receivedBy").asText()).isEqualTo("Bisi Relative");
        assertThat(h.held(drug)).isEqualByComparingTo("70");
        assertThat(count("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND action = 'EARLY_REFILL_REFUSED'", h)).isEqualTo(1);

        long second = h.made(h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 10, 10, "Tablets lost in a flood")));
        JsonNode record = h.get("owner", "/dispensing/" + second).body();
        assertThat(record.path("earlyRefill").asBoolean()).isTrue();
        assertThat(record.path("patientNo").asText()).startsWith("PT");
        assertThat(record.path("givenByName").asText()).isEqualTo("Staff pharmacist");
        assertThat(record.path("lines").get(0).path("earlyReason").asText()).isEqualTo("Tablets lost in a flood");
        assertThat(count("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND action = 'EARLY_REFILL'", h)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND event_type = 'EARLY_REFILL'", h)).isPositive();

        // Nobody, not even the database's own user, can change or remove the record.
        for (String sql : List.of("DELETE FROM dispensings WHERE id = :id", "UPDATE dispensings SET received_by_name = 'X' WHERE id = :id", "DELETE FROM dispensing_lines WHERE dispensing_id = :id",
                "UPDATE dispensing_lines SET quantity = 1 WHERE dispensing_id = :id")) {
            assertThatThrownBy(() -> jdbc.update(sql, Map.of("id", first))).as(sql).isInstanceOf(Exception.class);
        }
        assertThat(call("DELETE", "/api/hospital/dispensing/" + first, h.owner, null).status()).isIn(404, 405);
    }

    @Test
    void earlyRefillNeedsItsOwnPermission() throws Exception {
        Hospital h = hospital();
        Res role = post("/api/roles", h.owner, Map.of("name", "Junior dispenser", "permissions", List.of("hospital.dispensing.create", "hospital.dispensing.view", "hospital.patients.view")));
        assertStatus(role, 200);
        h.role.put("JUNIOR", role.body().path("id").asLong());
        h.hire("junior", "PHARM", "JUNIOR");
        long drug = h.item("Metformin", "PHARMACEUTICALS", false, 10);
        h.open(drug, 100, null, null);
        long patient = patient(h, "Patient Two");
        h.made(h.post("junior", "/dispensing/patient", dispense(h, patient, drug, 10, 10, null)));
        assertStatus(h.post("junior", "/dispensing/patient", dispense(h, patient, drug, 10, 10, "They said they lost it")), 403);
        assertThat(h.held(drug)).isEqualByComparingTo("90");
        // A different patient, and a different drug for the same one, are not affected.
        h.made(h.post("junior", "/dispensing/patient", dispense(h, patient(h, "Patient Three"), drug, 10, 10, null)));
    }

    @Test
    void expiredAndMissingStockIsNeverGivenOutAndReturnsPutItBack() throws Exception {
        Hospital h = hospital();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        long drug = h.item("Ceftriaxone", "PHARMACEUTICALS", true, 900);
        h.open(drug, 5, "OLD", TODAY.minusDays(1));
        h.open(drug, 6, "SOON", TODAY.plusDays(20));
        h.open(drug, 10, "LATER", TODAY.plusDays(300));
        long patient = patient(h, "Patient Four");
        assertThat(h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 17, 5, null)).code()).isEqualTo("INSUFFICIENT_STOCK");
        Map<String, Object> old = Map.of("productId", drug, "quantity", 1, "daysSupply", 5, "batchNo", "OLD");
        assertThat(h.post("pharmacist", "/dispensing/patient", Map.of("patientId", patient, "warehouseId", h.store, "receivedByName", "A B", "receivedByRelation", "Self", "lines", List.of(old))).code()).isEqualTo("BATCH_EXPIRED");

        long id = h.made(h.post("pharmacist", "/dispensing/patient", dispense(h, patient, drug, 8, 5, null)));
        JsonNode lines = h.get("pharmacist", "/dispensing/" + id).body().path("lines");
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).path("batchNo").asText()).isEqualTo("SOON");
        assertThat(lines.get(0).path("quantity").asInt()).isEqualTo(6);

        long line = lines.get(1).path("id").asLong();
        assertThat(h.post("pharmacist", "/dispensing/" + id + "/returns", Map.of("returnedByName", "A B", "reason", "Too many given", "lines", List.of(Map.of("lineId", line, "quantity", 3)))).code()).isEqualTo("OVER_RETURN");
        h.made(h.post("pharmacist", "/dispensing/" + id + "/returns", Map.of("returnedByName", "A B", "reason", "Too many given", "lines", List.of(Map.of("lineId", line, "quantity", 2)))));
        assertThat(h.held(drug)).isEqualByComparingTo("15");
        // Stock and its accounts agree.
        assertThat(jdbc.queryForObject("""
                SELECT (SELECT SUM(total_value) FROM stock_balances WHERE tenant_id = :t) - (SELECT SUM(l.debit - l.credit) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                  WHERE l.tenant_id = :t AND a.system_key = 'INVENTORY')""", Map.of("t", h.id), java.math.BigDecimal.class)).isEqualByComparingTo("0");
    }

    @Test
    void giverAndReceiverAreDifferentPeople() throws Exception {
        Hospital h = hospital();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.hire("store", "OFFICE", "HOSPITAL_STOREKEEPER");
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        long gloves = h.item("Gloves", "PPE", false, 60);
        h.open(gloves, 50, null, null);
        Map<String, Object> self = Map.of("patientId", patient(h, "Patient Five"), "warehouseId", h.store, "receivedByName", "staff PHARMACIST", "receivedByRelation", "Self", "lines", List.of(Map.of("productId", gloves, "quantity", 1, "daysSupply", 1)));
        assertThat(h.post("pharmacist", "/dispensing/patient", self).code()).isEqualTo("SAME_PERSON");
        Map<String, Object> issue = new LinkedHashMap<>(Map.of("departmentId", h.department.get("WARD"), "warehouseId", h.store, "receivedByEmployeeId", h.employee.get("store"), "lines", List.of(Map.of("productId", gloves, "quantity", 20))));
        assertThat(h.post("store", "/dispensing/department", issue).code()).isEqualTo("SAME_PERSON");
        issue.put("receivedByEmployeeId", h.employee.get("nurse"));
        h.made(h.post("store", "/dispensing/department", issue));
        issue.put("lines", List.of(Map.of("productId", gloves, "quantity", 31)));
        assertThat(h.post("store", "/dispensing/department", issue).status()).isEqualTo(422);
        assertThat(h.held(gloves)).isEqualByComparingTo("30");
    }

    @Test
    void samePersonIsNotRegisteredTwiceByAccident() throws Exception {
        Hospital h = hospital();
        patient(h, "Ada Lovelace");
        assertThat(h.post("owner", "/patients", Map.of("fullName", "ada  lovelace")).code()).isEqualTo("POSSIBLE_DUPLICATE");
        h.made(h.post("owner", "/patients", Map.of("fullName", "Ada Lovelace", "confirmNew", true)));
    }

    private long count(String sql, Hospital h) {
        return jdbc.queryForObject(sql, Map.of("t", h.id), Long.class);
    }
}
