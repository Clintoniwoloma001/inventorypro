package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Attendance added up by person, department, branch and day. The screen, the spreadsheet and the PDF all read from here.
 *
 * <p>The unit is one person on one day. A day is expected when a shift that has begun was planned for it and the person was
 * not on approved leave. Every expected day then has exactly one outcome: completed, half (left early, or missed one of
 * several shifts), absent, no clock-out, or still going on. Being late is counted beside the outcome.
 */
@Service
@RequiredArgsConstructor
public class AttendanceInsights {
    private static final List<String> COUNTS = List.of("expected", "completed", "half", "absent", "missing", "ongoing", "lateDays", "lateMinutes", "attended", "onTime", "minutesWorked", "leaveDays", "extraDays");
    private static final int LEADERS = 10;

    private final TenantDb db;
    private final Staff staff;

    public record Scope(LocalDate from, LocalDate to, Long branchId, Long departmentId, Long employeeId) {}

    public record Summary(Scope period, Scope previousPeriod, Map<String, Object> totals, Map<String, Object> previous, List<Row> days, List<Row> departments, List<Row> branches, List<Row> staff,
                          List<Row> punctual, List<Row> late, List<Map<String, Object>> punctualByDepartment, List<Map<String, Object>> punctualByBranch, int fewestDays, List<String> insights) {}

    private static final String DAYS = """
            WITH shift AS (
              SELECT a.employee_id, a.work_date, r.id AS record_id, COALESCE(r.minutes_late, 0) AS late, COALESCE(r.minutes_worked, 0) AS worked,
                     CASE WHEN r.status = 'OPEN' THEN 'ONGOING' WHEN r.status = 'MISSING_OUT' THEN 'MISSING' WHEN r.minutes_early > 0 THEN 'HALF' WHEN r.id IS NOT NULL THEN 'DONE'
                          WHEN EXISTS (SELECT 1 FROM leave_requests l WHERE l.tenant_id = a.tenant_id AND l.employee_id = a.employee_id AND l.status = 'APPROVED' AND a.work_date BETWEEN l.from_date AND l.to_date) THEN 'LEAVE'
                          WHEN a.ends_at < :now THEN 'ABSENT' WHEN a.starts_at < :now THEN 'ONGOING' ELSE 'UPCOMING' END AS state
                FROM shift_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id
                LEFT JOIN attendance_records r ON r.tenant_id = a.tenant_id AND r.assignment_id = a.id
               WHERE a.tenant_id = :tenantId AND a.status = 'SCHEDULED' AND a.work_date BETWEEN :from AND :to%1$s),
            day AS (
              SELECT employee_id, work_date, SUM(late) AS late, SUM(worked) AS worked, COUNT(record_id) > 0 AS attended,
                     CASE WHEN BOOL_AND(state = 'ABSENT') THEN 'ABSENT' WHEN BOOL_OR(state = 'ONGOING') THEN 'ONGOING' WHEN BOOL_OR(state = 'MISSING') THEN 'MISSING'
                          WHEN BOOL_OR(state IN ('HALF', 'ABSENT')) THEN 'HALF' ELSE 'DONE' END AS state
                FROM shift WHERE state NOT IN ('LEAVE', 'UPCOMING') GROUP BY employee_id, work_date)
            """;

    private static final String SUMS = """
            COUNT(*) AS expected, COUNT(*) FILTER (WHERE y.state = 'DONE') AS completed, COUNT(*) FILTER (WHERE y.state = 'HALF') AS half, COUNT(*) FILTER (WHERE y.state = 'ABSENT') AS absent,
            COUNT(*) FILTER (WHERE y.state = 'MISSING') AS missing, COUNT(*) FILTER (WHERE y.state = 'ONGOING') AS ongoing, COUNT(*) FILTER (WHERE y.late > 0) AS late_days, COALESCE(SUM(y.late), 0) AS late_minutes,
            COUNT(*) FILTER (WHERE y.attended) AS attended, COUNT(*) FILTER (WHERE y.attended AND y.late = 0) AS on_time, COALESCE(SUM(y.worked), 0) AS minutes_worked""";

    private static final String PEOPLE = " AND (CAST(:b AS bigint) IS NULL OR e.branch_id = :b) AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d) AND (CAST(:e AS bigint) IS NULL OR e.id = :e)";

    @Transactional(readOnly = true)
    public Summary summary(Scope s) {
        long length = ChronoUnit.DAYS.between(s.from(), s.to()) + 1;
        if (length < 1 || length > 366) throw ApiException.badRequest("DATES", "Choose a period of up to one year.");
        if (s.employeeId() != null) staff.visible(s.employeeId());
        List<Row> people = people(s);
        Scope before = new Scope(s.from().minusDays(length), s.from().minusDays(1), s.branchId(), s.departmentId(), s.employeeId());
        Row totals = total(people), previous = total(people(before));
        List<Row> days = db.list(DAYS.formatted(who()) + "SELECT y.work_date, " + SUMS + "\nFROM day y GROUP BY y.work_date ORDER BY y.work_date", params(s)).stream().map(AttendanceInsights::rates).toList();
        List<Row> departments = group(people, "departmentId", "departmentName"), branches = group(people, "branchId", "branchName");
        // One good day is not a record: people are ranked once they have worked a fair part of the busiest person's days.
        int fewest = (int) Math.max(1, Math.min(5, people.stream().mapToLong(p -> n(p, "expected")).max().orElse(0) / 2));
        return new Summary(s, before, totals, previous, days, departments, branches, people, punctual(people, fewest, LEADERS), late(people),
                leaders(departments, people, "departmentId", fewest), leaders(branches, people, "branchId", fewest), fewest, insights(totals, previous, days, departments, people));
    }

    private String who() {
        return PEOPLE + staff.clause("e");
    }

    private Map<String, Object> params(Scope s) {
        return staff.scope(map("from", s.from(), "to", s.to(), "b", s.branchId(), "d", s.departmentId(), "e", s.employeeId(), "now", Clock.now()));
    }

    /** Everybody with something in the period: a planned day, a day worked without a plan, or leave. */
    private List<Row> people(Scope s) {
        Map<Long, Row> sums = new HashMap<>();
        db.list(DAYS.formatted(who()) + "SELECT y.employee_id, " + SUMS + "\nFROM day y GROUP BY y.employee_id", params(s)).forEach(r -> sums.put(r.lng("employeeId"), r));
        List<Row> out = new ArrayList<>();
        for (Row e : db.list("""
                SELECT e.id AS employee_id, e.employee_no, e.full_name AS employee_name, e.job_title, e.department_id, COALESCE(d.name, 'No department') AS department_name, e.branch_id, b.name AS branch_name,
                       (SELECT COALESCE(SUM(LEAST(l.to_date, CAST(:to AS date)) - GREATEST(l.from_date, CAST(:from AS date)) + 1), 0) FROM leave_requests l
                         WHERE l.tenant_id = e.tenant_id AND l.employee_id = e.id AND l.status = 'APPROVED' AND l.from_date <= :to AND l.to_date >= :from) AS leave_days,
                       (SELECT COUNT(DISTINCT r.work_date) FROM attendance_records r WHERE r.tenant_id = e.tenant_id AND r.employee_id = e.id AND r.work_date BETWEEN :from AND :to
                           AND NOT EXISTS (SELECT 1 FROM shift_assignments a WHERE a.tenant_id = r.tenant_id AND a.id = r.assignment_id AND a.status = 'SCHEDULED')) AS extra_days
                  FROM employees e JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                 WHERE e.tenant_id = :tenantId""" + who() + " ORDER BY e.full_name, e.id", params(s))) {
            Row sum = sums.get(e.lng("employeeId"));
            for (String c : COUNTS) if (!e.containsKey(c)) e.put(c, sum == null ? 0L : n(sum, c));
            if (n(e, "expected") + n(e, "extraDays") + n(e, "leaveDays") > 0) out.add(rates(e));
        }
        return out;
    }

    private static long n(Map<String, Object> r, String k) {
        return r.get(k) instanceof Number v ? v.longValue() : 0;
    }

    /** Percentages leave out days still going on, so a morning does not look like a bad day. */
    private static Row rates(Row r) {
        long settled = n(r, "expected") - n(r, "ongoing"), attended = n(r, "expected") - n(r, "ongoing") - n(r, "absent");
        return r.with("attendanceRate", percent(attended, settled)).with("punctuality", percent(n(r, "onTime"), n(r, "attended")));
    }

    static BigDecimal percent(long part, long whole) {
        return whole <= 0 ? null : BigDecimal.valueOf(100 * part).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }

    private static Row total(List<Row> rows) {
        Row t = new Row();
        for (String c : COUNTS) t.put(c, rows.stream().mapToLong(r -> n(r, c)).sum());
        t.put("staff", rows.size());
        return rates(t);
    }

    private static List<Row> group(List<Row> people, String id, String name) {
        Map<Object, List<Row>> by = new LinkedHashMap<>();
        for (Row p : people) by.computeIfAbsent(p.get(id), x -> new ArrayList<>()).add(p);
        return by.values().stream().map(g -> total(g).with(id, g.getFirst().get(id)).with(name, g.getFirst().get(name))).sorted(Comparator.comparing(r -> r.str(name))).toList();
    }

    private static List<Row> punctual(List<Row> people, int fewest, int most) {
        Function<Row, BigDecimal> score = r -> percent(n(r, "onTime"), n(r, "expected") - (n(r, "ongoing")));
        return people.stream().filter(p -> n(p, "expected") - n(p, "ongoing") >= fewest && n(p, "onTime") > 0)
                .map(p -> new Row().with("employeeId", p.get("employeeId")).with("employeeName", p.get("employeeName")).with("employeeNo", p.get("employeeNo")).with("departmentName", p.get("departmentName")).with("branchName", p.get("branchName"))
                        .with("expected", p.get("expected")).with("onTime", p.get("onTime")).with("lateMinutes", p.get("lateMinutes")).with("score", score.apply(p).min(BigDecimal.valueOf(100))))
                .sorted(Comparator.comparing((Row r) -> (BigDecimal) r.get("score")).reversed().thenComparing(r -> -n(r, "onTime")).thenComparing(r -> r.str("employeeName"))).limit(most).toList();
    }

    private static List<Row> late(List<Row> people) {
        return people.stream().filter(p -> n(p, "lateDays") > 0).sorted(Comparator.comparing((Row r) -> -n(r, "lateDays")).thenComparing(r -> -n(r, "lateMinutes")).thenComparing(r -> r.str("employeeName"))).limit(LEADERS).toList();
    }

    private static List<Map<String, Object>> leaders(List<Row> groups, List<Row> people, String id, int fewest) {
        String name = id.replace("Id", "Name");
        return groups.stream().map(g -> map("id", g.get(id), "name", g.get(name), "staff", punctual(people.stream().filter(p -> java.util.Objects.equals(p.get(id), g.get(id))).toList(), fewest, 3))).toList();
    }

    /** Only what the figures plainly show, and nothing when there is too little to say it. */
    private static List<String> insights(Row t, Row before, List<Row> days, List<Row> departments, List<Row> people) {
        List<String> out = new ArrayList<>();
        BigDecimal now = (BigDecimal) t.get("attendanceRate"), then = (BigDecimal) before.get("attendanceRate");
        if (now != null && then != null) {
            BigDecimal d = now.subtract(then);
            out.add("Attendance is " + plain(now) + "%" + (d.signum() == 0 ? ", the same as the period before." : ", " + (d.signum() > 0 ? "up" : "down") + " " + plain(d.abs()) + " points on the period before."));
        }
        Map<DayOfWeek, long[]> week = new java.util.EnumMap<>(DayOfWeek.class);
        for (Row d : days) {
            long[] w = week.computeIfAbsent(d.date("workDate").getDayOfWeek(), x -> new long[2]);
            w[0] += n(d, "lateDays");
            w[1] += n(d, "attended");
        }
        if (days.size() > 7 && n(t, "lateDays") >= 5) {
            week.entrySet().stream().filter(e -> e.getValue()[1] >= 5).max(Comparator.comparingDouble(e -> (double) e.getValue()[0] / e.getValue()[1])).filter(e -> e.getValue()[0] > 0).ifPresent(e ->
                    out.add(e.getKey().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " has the most lateness: " + plain(percent(e.getValue()[0], e.getValue()[1])) + "% of arrivals were late."));
        }
        List<Row> judged = departments.stream().filter(d -> d.get("attendanceRate") != null && n(d, "expected") >= 5).toList();
        if (judged.size() > 1) {
            Row low = judged.stream().min(Comparator.comparing(d -> (BigDecimal) d.get("attendanceRate"))).orElseThrow();
            if (now != null && ((BigDecimal) low.get("attendanceRate")).compareTo(now) < 0) out.add(low.str("departmentName") + " has the lowest attendance, at " + plain((BigDecimal) low.get("attendanceRate")) + "%.");
        }
        long often = people.stream().filter(p -> n(p, "absent") >= 3).count();
        if (often > 0) out.add(often + (often == 1 ? " person was" : " people were") + " absent on 3 or more days.");
        if (n(t, "lateDays") > 0) out.add("Late arrivals cost " + n(t, "lateMinutes") / 60 + " h " + n(t, "lateMinutes") % 60 + " min, " + n(t, "lateMinutes") / n(t, "lateDays") + " minutes each time on average.");
        if (n(t, "missing") > 0) out.add(n(t, "missing") + (n(t, "missing") == 1 ? " day has" : " days have") + " no clock-out, so the hours worked are not known.");
        if (n(t, "extraDays") > 0) out.add(n(t, "extraDays") + (n(t, "extraDays") == 1 ? " day was" : " days were") + " worked without a planned shift. Those days cannot be judged late or early.");
        return out;
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
