package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class AttendanceInsightsTest extends HospitalTest {
    /** A past shift of 07:00 to 15:00 Lagos time; without a status nobody came. */
    private void past(Hospital h, String who, int back, String status, int late, int early) {
        LocalDate d = TODAY.minusDays(back);
        Map<String, Object> p = new HashMap<>(Map.of("t", h.id, "e", h.employee.get(who), "d", d, "late", late, "early", early));
        p.put("s", jdbc.queryForObject("SELECT id FROM shifts WHERE tenant_id = :t AND kind = 'MORNING'", Map.of("t", h.id), Long.class));
        jdbc.update("""
                INSERT INTO shift_assignments (tenant_id, employee_id, shift_id, work_date, starts_at, ends_at, created_at, updated_at)
                VALUES (:t, :e, :s, :d, CAST(:d AS date) + TIME '06:00', CAST(:d AS date) + TIME '14:00', LOCALTIMESTAMP, LOCALTIMESTAMP)""", p);
        if (status == null) return;
        p.put("st", status);
        p.put("a", jdbc.queryForObject("SELECT MAX(id) FROM shift_assignments WHERE tenant_id = :t AND employee_id = :e AND work_date = :d", p, Long.class));
        jdbc.update("""
                INSERT INTO attendance_records (tenant_id, employee_id, assignment_id, work_date, clock_in_at, clock_out_at, minutes_late, minutes_early, minutes_worked, status, created_at, updated_at)
                SELECT :t, :e, :a, :d, CAST(:d AS date) + TIME '06:00' + :late * INTERVAL '1 minute', CASE WHEN :st = 'COMPLETE' THEN CAST(:d AS date) + TIME '14:00' - :early * INTERVAL '1 minute' END,
                       :late, :early, CASE WHEN :st = 'COMPLETE' THEN 480 - :late - :early END, :st, LOCALTIMESTAMP, LOCALTIMESTAMP""", p);
    }

    private static void counts(JsonNode n, int expected, int completed, int half, int absent, int missing, int lateDays, int lateMinutes) {
        assertThat(java.util.List.of(n.path("expected").asInt(), n.path("completed").asInt(), n.path("half").asInt(), n.path("absent").asInt(), n.path("missing").asInt(), n.path("lateDays").asInt(), n.path("lateMinutes").asInt()))
                .containsExactly(expected, completed, half, absent, missing, lateDays, lateMinutes);
    }

    @Test
    void everyExpectedDayHasOneOutcomeAndTheFilesShowTheSameFigures() throws Exception {
        Hospital h = hospital();
        h.hire("ada", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("ben", "PHARM", "HOSPITAL_EMPLOYEE");
        h.hire("head", "WARD", "DEPARTMENT_HEAD");
        h.head("WARD", "head");
        for (int d = 1; d <= 4; d++) past(h, "ada", d, "COMPLETE", 0, 0);
        past(h, "ben", 1, "COMPLETE", 25, 0);
        past(h, "ben", 2, "COMPLETE", 10, 120);
        past(h, "ben", 3, null, 0, 0);
        past(h, "ben", 4, "MISSING_OUT", 0, 0);
        // Approved leave takes the day out of what was expected.
        past(h, "ben", 5, null, 0, 0);
        jdbc.update("""
                INSERT INTO leave_requests (tenant_id, request_no, employee_id, leave_type_id, from_date, to_date, days, status, created_at, updated_at)
                SELECT :t, 'LV-TEST', :e, MIN(id), :d, :d, 1, 'APPROVED', LOCALTIMESTAMP, LOCALTIMESTAMP FROM leave_types WHERE tenant_id = :t""", Map.of("t", h.id, "e", h.employee.get("ben"), "d", TODAY.minusDays(5)));

        String period = "from=" + TODAY.minusDays(6) + "&to=" + TODAY.minusDays(1);
        Res r = h.get("owner", "/attendance/summary?" + period);
        assertStatus(r, 200);
        JsonNode t = r.body().path("totals");
        counts(t, 8, 5, 1, 1, 1, 2, 35);
        assertThat(t.path("leaveDays").asInt()).isEqualTo(1);
        assertThat(t.path("attendanceRate").decimalValue()).isEqualByComparingTo("87.5");
        assertThat(r.body().path("days")).hasSize(4);
        assertThat(r.body().path("branches")).hasSize(1);
        assertThat(r.body().path("punctual").get(0).path("employeeName").asText()).isEqualTo("Staff ada");
        assertThat(r.body().path("punctual").get(0).path("score").asInt()).isEqualTo(100);
        assertThat(r.body().path("late")).hasSize(1);
        assertThat(r.body().path("late").get(0).path("employeeName").asText()).isEqualTo("Staff ben");
        assertThat(r.body().path("insights").toString()).contains("no clock-out", "17 minutes each time");

        // The register underneath tells the same story.
        Map<String, Integer> states = new HashMap<>();
        for (JsonNode d : h.get("owner", "/attendance/register?" + period + "&branchId=" + h.branch).body()) states.merge(d.path("day").asText(), 1, Integer::sum);
        assertThat(states).containsEntry("PRESENT", 4).containsEntry("LATE", 2).containsEntry("ABSENT", 1).containsEntry("MISSING_OUT", 1).containsEntry("ON_LEAVE", 1);

        // Filters, and the limits of what each role sees.
        counts(h.get("owner", "/attendance/summary?" + period + "&employeeId=" + h.employee.get("ben")).body().path("totals"), 4, 1, 1, 1, 1, 2, 35);
        counts(h.get("owner", "/attendance/summary?" + period + "&departmentId=" + h.department.get("WARD")).body().path("totals"), 4, 4, 0, 0, 0, 0, 0);
        counts(h.get("owner", "/attendance/summary?" + period + "&branchId=999999999").body().path("totals"), 0, 0, 0, 0, 0, 0, 0);
        counts(h.get("head", "/attendance/summary?" + period).body().path("totals"), 4, 4, 0, 0, 0, 0, 0);
        assertStatus(h.get("head", "/attendance/summary?" + period + "&employeeId=" + h.employee.get("ben")), 404);
        assertStatus(h.get("ada", "/attendance/summary?" + period), 403);
        assertStatus(h.get("ada", "/reports/ATTENDANCE_SUMMARY/export?format=xlsx&" + period), 403);
        Hospital other = hospital();
        counts(other.get("owner", "/attendance/summary?" + period).body().path("totals"), 0, 0, 0, 0, 0, 0, 0);
        assertStatus(other.get("owner", "/attendance/summary?" + period + "&employeeId=" + h.employee.get("ben")), 404);

        byte[] x = get("/api/hospital/reports/ATTENDANCE_SUMMARY/export?format=xlsx&" + period, h.owner).raw().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(x))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(7);
            var staff = wb.getSheet("By staff");
            assertThat(staff.getRow(3).getCell(4).getStringCellValue()).isEqualTo("Expected days");
            var total = staff.getRow(staff.getLastRowNum());
            assertThat(total.getCell(0).getStringCellValue()).isEqualTo("Total");
            assertThat(total.getCell(4).getNumericCellValue()).isEqualTo(8);
            assertThat(total.getCell(8).getNumericCellValue()).isEqualTo(35);
        }
        byte[] pdf = get("/api/hospital/reports/ATTENDANCE_SUMMARY/export?format=pdf&" + period, h.owner).raw().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        String keep = System.getenv("KEEP_REPORTS");
        if (keep != null) {
            java.nio.file.Files.write(java.nio.file.Path.of(keep, "attendance.xlsx"), x);
            java.nio.file.Files.write(java.nio.file.Path.of(keep, "attendance.pdf"), pdf);
        }
    }
}
