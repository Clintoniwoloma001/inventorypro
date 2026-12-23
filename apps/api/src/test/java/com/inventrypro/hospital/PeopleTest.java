package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PeopleTest extends HospitalTest {
    private Map<String, Object> at(String type, double lat, double accuracy) {
        return Map.of("type", type, "latitude", lat, "longitude", LNG, "accuracyM", accuracy);
    }

    private long leaveType(Hospital h, String code) {
        return jdbc.queryForObject("SELECT id FROM leave_types WHERE tenant_id = :t AND code = :c", Map.of("t", h.id, "c", code), Long.class);
    }

    @Test
    void clockingInWorksOnlyInsideTheGeofence() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        assertThat(h.post("nurse", "/attendance/clock", at("CLOCK_OUT", LAT, 10)).status()).isEqualTo(422);
        Res far = h.post("nurse", "/attendance/clock", at("CLOCK_IN", LAT + 0.01, 10));
        assertThat(far.status()).isEqualTo(422);
        assertThat(far.code()).isEqualTo("OUTSIDE_AREA");
        assertThat(h.post("nurse", "/attendance/clock", at("CLOCK_IN", LAT, 900)).code()).isEqualTo("LOW_ACCURACY");
        assertStatus(h.post("nurse", "/attendance/clock", at("CLOCK_IN", LAT, 10)), 200);
        assertThat(h.post("nurse", "/attendance/clock", at("CLOCK_IN", LAT, 10)).status()).isIn(409, 422);
        // Refused attempts are kept too, and none can be edited.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_events WHERE tenant_id = :t AND NOT accepted", Map.of("t", h.id), Long.class)).isGreaterThanOrEqualTo(3);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM attendance_events WHERE tenant_id = :t", Map.of("t", h.id))).isInstanceOf(Exception.class);
        // Staff see their own record and nobody else's register.
        assertThat(h.get("nurse", "/attendance/mine?from=" + TODAY + "&to=" + TODAY).body()).hasSize(1);
        assertStatus(h.get("nurse", "/attendance/register?from=" + TODAY + "&to=" + TODAY), 403);
        assertThat(h.get("owner", "/attendance/register?from=" + TODAY + "&to=" + TODAY).body()).hasSize(1);
    }

    @Test
    void administratorsSetAndWalkTestTheGeofence() throws Exception {
        Hospital h = hospital(), other = hospital();
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        Map<String, Object> annex = new LinkedHashMap<>(Map.of("branchId", h.branch, "name", "Annex", "latitude", LAT + 0.02, "longitude", LNG, "radiusM", 80));
        assertStatus(h.post("nurse", "/attendance/locations", annex), 403);
        long id = h.made(h.post("admin", "/attendance/locations", annex));
        // One degree of latitude is about 111.2 km, so these two points stand just inside and just outside 80 m.
        Map<String, Object> in = Map.of("latitude", LAT + 0.02 + 79 / 111195.0, "longitude", LNG, "accuracyM", 8), out = Map.of("latitude", LAT + 0.02 + 81 / 111195.0, "longitude", LNG, "accuracyM", 8);
        assertStatus(h.post("nurse", "/attendance/locations/test", in), 403);
        JsonNode r = h.post("admin", "/attendance/locations/test", in).body();
        assertThat(r.path("allowed").asBoolean()).isTrue();
        assertThat(r.path("nearest").path("name").asText()).isEqualTo("Annex");
        assertThat(r.path("nearest").path("edgeM").asDouble()).isBetween(-1.5, -0.5);
        assertThat(h.post("admin", "/attendance/locations/test", out).body().path("code").asText()).isEqualTo("OUTSIDE_AREA");
        // The clock agrees with the test, and testing leaves no attendance behind.
        assertThat(h.post("nurse", "/attendance/clock", Map.of("type", "CLOCK_IN", "latitude", out.get("latitude"), "longitude", LNG, "accuracyM", 8)).code()).isEqualTo("OUTSIDE_AREA");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_events WHERE tenant_id = :t", Map.of("t", h.id), Long.class)).isEqualTo(1);

        // Another hospital's administrator cannot touch it; InventryPro can, for any hospital, and it is recorded.
        assertStatus(other.put("owner", "/attendance/locations/" + id, Map.of("branchId", other.branch, "name", "Mine", "latitude", 1, "longitude", 1, "radiusM", 80)), 404);
        annex.put("radiusM", 120);
        String base = "/api/platform/tenants/" + h.id + "/attendance-locations";
        assertStatus(put(base + "/" + id, h.t("admin"), annex), 403);
        assertStatus(put(base + "/" + id, admin(), annex), 200);
        assertThat(post(base + "/test", admin(), out).body().path("allowed").asBoolean()).isTrue();
        assertThat(get(base, admin()).body().path("locations")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_audit_logs WHERE tenant_id = :t AND action = 'ATTENDANCE_LOCATION'", Map.of("t", h.id), Long.class)).isEqualTo(1);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (JsonNode l : get("/api/platform/attendance-locations", admin()).body()) seen.add(l.path("tenantId").asLong());
        assertThat(seen).contains(h.id, other.id);
    }

    @Test
    void approvedLeaveIsNeverAbsenceAndRostersRespectIt() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("hr", "OFFICE", "HR_OFFICER");
        Map<String, Object> ask = Map.of("leaveTypeId", leaveType(h, "CASUAL"), "fromDate", TODAY.plusDays(2).toString(), "toDate", TODAY.plusDays(3).toString(), "reason", "Family");
        long l = h.made(h.post("nurse", "/leave", ask));
        assertThat(h.post("nurse", "/leave", ask).status()).isIn(409, 422);
        assertStatus(h.post("nurse", "/leave/" + l + "/decision", Map.of("approve", true)), 403);
        h.made(h.post("hr", "/leave/" + l + "/decision", Map.of("approve", true)));
        long shift = jdbc.queryForObject("SELECT id FROM shifts WHERE tenant_id = :t AND kind = 'MORNING'", Map.of("t", h.id), Long.class);
        Map<String, Object> roster = new LinkedHashMap<>(Map.of("employeeIds", List.of(h.employee.get("nurse")), "shiftIds", List.of(shift), "dates", List.of(TODAY.plusDays(1).toString(), TODAY.plusDays(2).toString())));
        assertThat(h.post("hr", "/roster", roster).code()).isEqualTo("ROSTER_CONFLICT");
        roster.put("skipConflicts", true);
        assertThat(h.post("hr", "/roster", roster).body().path("created").asInt()).isEqualTo(1);
        // Twice on the same shift is a conflict as well.
        roster.put("dates", List.of(TODAY.plusDays(1).toString()));
        roster.put("skipConflicts", false);
        assertThat(h.post("hr", "/roster", roster).code()).isEqualTo("ROSTER_CONFLICT");

        // Two past shifts: one covered by leave, one not.
        for (int back : new int[] {4, 5}) {
            jdbc.update("""
                    INSERT INTO shift_assignments (tenant_id, employee_id, shift_id, work_date, starts_at, ends_at, created_at, updated_at)
                    VALUES (:t, :e, :s, :d, CAST(:d AS date) + TIME '07:00', CAST(:d AS date) + TIME '15:00', LOCALTIMESTAMP, LOCALTIMESTAMP)""", Map.of("t", h.id, "e", h.employee.get("nurse"), "s", shift, "d", TODAY.minusDays(back)));
        }
        jdbc.update("UPDATE leave_requests SET from_date = :d, to_date = :d WHERE id = :l", Map.of("d", TODAY.minusDays(4), "l", l));
        Map<String, String> days = new LinkedHashMap<>();
        for (JsonNode d : h.get("hr", "/attendance/register?from=" + TODAY.minusDays(6) + "&to=" + TODAY.minusDays(1)).body()) days.put(d.path("workDate").asText(), d.path("day").asText());
        assertThat(days).containsEntry(TODAY.minusDays(4).toString(), "ON_LEAVE").containsEntry(TODAY.minusDays(5).toString(), "ABSENT");
        assertThat(h.get("hr", "/reports/ABSENTEEISM?from=" + TODAY.minusDays(6) + "&to=" + TODAY).body().path("rows")).hasSize(1);
    }

    @Test
    void forgottenClockOutsAreClosedAndCorrectionsNeedSomebodyElse() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("head", "WARD", "DEPARTMENT_HEAD");
        h.hire("other", "PHARM", "DEPARTMENT_HEAD");
        h.head("WARD", "head");
        h.head("PHARM", "other");
        assertStatus(h.post("nurse", "/attendance/clock", at("CLOCK_IN", LAT, 10)), 200);
        long record = jdbc.queryForObject("SELECT id FROM attendance_records WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        jdbc.update("UPDATE attendance_records SET clock_in_at = clock_in_at - INTERVAL '2 days', work_date = work_date - 2 WHERE id = :r", Map.of("r", record));
        assertThat(com.inventrypro.tenancy.TenantContext.callAs(h.id, attendance::closeMissing)).isEqualTo(1);
        String in = TODAY.minusDays(2) + "T08:00:00", out = TODAY.minusDays(2) + "T16:00:00";
        long c = h.made(h.post("nurse", "/attendance/corrections", Map.of("recordId", record, "clockIn", in, "clockOut", out, "reason", "Phone battery died")));
        assertStatus(h.post("other", "/attendance/corrections/" + c + "/decision", Map.of("approve", true)), 404);
        h.made(h.post("head", "/attendance/corrections/" + c + "/decision", Map.of("approve", true)));
        Map<String, Object> r = jdbc.queryForMap("SELECT status, corrected, minutes_worked FROM attendance_records WHERE id = :r", Map.of("r", record));
        assertThat(r).containsEntry("status", "COMPLETE").containsEntry("corrected", true).containsEntry("minutes_worked", 480);
    }

    @org.springframework.beans.factory.annotation.Autowired AttendanceService attendance;

    @Test
    void aHeadSeesOnlyTheirDepartmentAndLeavingStopsTheAccount() throws Exception {
        Hospital h = hospital();
        h.hire("head", "WARD", "DEPARTMENT_HEAD");
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        h.head("WARD", "head");
        assertThat(h.get("head", "/staff").body().path("total").asInt()).isEqualTo(2);
        assertStatus(h.get("head", "/staff/" + h.employee.get("pharmacist")), 404);
        assertStatus(h.post("head", "/staff/" + h.employee.get("nurse") + "/status", Map.of("status", "LEFT", "effectiveOn", TODAY.toString(), "reason", "Resigned")), 403);
        h.made(h.post("owner", "/staff/" + h.employee.get("nurse") + "/status", Map.of("status", "LEFT", "effectiveOn", TODAY.toString(), "reason", "Resigned")));
        assertStatus(h.get("nurse", "/attendance/today"), 401);
        // An administrator runs access but cannot make an owner.
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        assertStatus(post("/api/users", h.t("admin"), Map.of("fullName", "X Y", "email", "xy." + h.key + "@staff.test", "roleIds", List.of(h.role.get("BUSINESS_OWNER")), "allBranches", true)), 403);
        assertThat(LocalTime.now(ZoneId.of("Africa/Lagos"))).isNotNull();
    }
}
