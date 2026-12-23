package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Shift patterns and the roster. Times are worked out in the hospital's own time zone, including shifts that end the next day. */
@Service
@RequiredArgsConstructor
public class ShiftService {
    private static final int MAX_RANGE = 62;

    private final TenantDb db;
    private final Staff staff;
    private final NotificationService notifications;
    private final AuditService audit;

    public record ShiftForm(@NotBlank @Size(max = 80) String name, @NotBlank @Pattern(regexp = "MORNING|AFTERNOON|NIGHT|ROTATIONAL|WEEKEND|CUSTOM") String kind,
                            @NotNull LocalTime startTime, @NotNull LocalTime endTime, @Min(0) @Max(480) int breakMinutes, @Min(0) @Max(1000) int minStaff,
                            @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}") String colour, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    /** Everybody named works every date named. With several shifts, each person rotates through them, one date after another. */
    public record AssignForm(@NotEmpty @Size(max = 200) List<@NotNull Long> employeeIds, @NotEmpty @Size(max = 6) List<@NotNull Long> shiftIds,
                             @NotEmpty @Size(max = 62) List<@NotNull LocalDate> dates, @Size(max = 255) String notes, boolean skipConflicts) {}

    @Transactional(readOnly = true)
    public List<Row> shifts() {
        return db.list("SELECT id, name, kind, start_time, end_time, break_minutes, min_staff, colour, status FROM shifts WHERE tenant_id = :tenantId ORDER BY status, start_time, name")
                .stream().map(ShiftService::times).toList();
    }

    static Row times(Row r) {
        for (String k : List.of("startTime", "endTime")) if (r.get(k) != null) r.put(k, r.get(k).toString().substring(0, 5));
        return r;
    }

    @Transactional
    public long save(Long id, ShiftForm f) {
        if (f.startTime().equals(f.endTime())) throw ApiException.rule("SHIFT_TIMES", "The shift must end at a different time from its start.");
        Map<String, Object> c = map("name", f.name().trim(), "kind", f.kind(), "start_time", f.startTime(), "end_time", f.endTime(), "break_minutes", f.breakMinutes(),
                "min_staff", f.minStaff(), "colour", f.colour(), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) {
                id = db.insertDoc("shifts", c);
            } else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("""
                        UPDATE shifts SET name = :name, kind = :kind, start_time = :start_time, end_time = :end_time, break_minutes = :break_minutes, min_staff = :min_staff,
                               colour = :colour, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c, "NOT_FOUND", "Shift was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a shift called " + f.name().trim() + ".");
        }
        audit.record("SHIFT_SAVED", "SHIFT", id, "Saved shift " + f.name().trim() + " (" + f.startTime() + " to " + f.endTime() + ")");
        return id;
    }

    // ------------------------------------------------------------------ roster

    static void range(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_RANGE) throw ApiException.badRequest("DATE_RANGE", "Choose a period of up to " + MAX_RANGE + " days.");
    }

    private static final String ASSIGNMENTS = """
            SELECT a.id, a.employee_id, e.full_name AS employee_name, e.employee_no, a.shift_id, s.name AS shift_name, s.kind, s.colour, s.start_time, s.end_time,
                   a.department_id, d.name AS department_name, a.work_date, a.starts_at, a.ends_at, a.notes
              FROM shift_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id
              JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
              LEFT JOIN departments d ON d.tenant_id = a.tenant_id AND d.id = a.department_id
             WHERE a.tenant_id = :tenantId AND a.status = 'SCHEDULED' AND a.work_date BETWEEN :from AND :to""";

    /** The roster, who is on leave in that period, and where a shift has fewer people than it needs. */
    @Transactional(readOnly = true)
    public Map<String, Object> roster(LocalDate from, LocalDate to, Long departmentId) {
        range(from, to);
        Map<String, Object> p = staff.scope(map("from", from, "to", to, "d", departmentId));
        List<Row> items = db.list(ASSIGNMENTS + " AND (CAST(:d AS bigint) IS NULL OR a.department_id = :d)" + staff.clause("e") + " ORDER BY a.work_date, s.start_time, e.full_name", p)
                .stream().map(ShiftService::times).toList();
        List<Row> leave = db.list("""
                SELECT l.employee_id, e.full_name AS employee_name, l.from_date, l.to_date, l.status, t.name AS leave_type FROM leave_requests l
                  JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                 WHERE l.tenant_id = :tenantId AND l.status IN ('APPROVED','PENDING') AND l.from_date <= :to AND l.to_date >= :from
                   AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d)""" + staff.clause("e"), p);
        // Minimum staffing is a hospital-wide number per shift, so it is only judged on the whole roster.
        List<Row> gaps = departmentId != null || staff.visibleDepartments() != null ? List.of() : db.list("""
                SELECT g.work_date::date AS work_date, s.id AS shift_id, s.name AS shift_name, s.min_staff, COUNT(a.id) AS assigned
                  FROM shifts s CROSS JOIN generate_series(CAST(:from AS date), CAST(:to AS date), INTERVAL '1 day') AS g (work_date)
                  LEFT JOIN shift_assignments a ON a.tenant_id = s.tenant_id AND a.shift_id = s.id AND a.work_date = g.work_date::date AND a.status = 'SCHEDULED'
                       AND NOT EXISTS (SELECT 1 FROM leave_requests l WHERE l.tenant_id = a.tenant_id AND l.employee_id = a.employee_id AND l.status = 'APPROVED' AND a.work_date BETWEEN l.from_date AND l.to_date)
                 WHERE s.tenant_id = :tenantId AND s.status = 'ACTIVE' AND s.min_staff > 0 AND (s.kind <> 'WEEKEND' OR EXTRACT(ISODOW FROM g.work_date) >= 6)
                 GROUP BY g.work_date, s.id, s.name, s.min_staff HAVING COUNT(a.id) < s.min_staff ORDER BY g.work_date, s.name""", map("from", from, "to", to));
        return Map.of("items", items, "leave", leave, "gaps", gaps);
    }

    /** The signed-in person's own roster. */
    @Transactional(readOnly = true)
    public List<Row> mine(LocalDate from, LocalDate to) {
        range(from, to);
        return db.list(ASSIGNMENTS + " AND a.employee_id = :e ORDER BY a.starts_at", map("from", from, "to", to, "e", staff.requireMe().lng("id"))).stream().map(ShiftService::times).toList();
    }

    @Transactional
    public Map<String, Object> assign(AssignForm f) {
        List<Row> shifts = new ArrayList<>();
        for (Long id : f.shiftIds()) {
            Row s = db.require("Shift", "SELECT id, name, start_time, end_time, status FROM shifts WHERE tenant_id = :tenantId AND id = :id", map("id", id));
            if (!"ACTIVE".equals(s.str("status"))) throw ApiException.rule("SHIFT_INACTIVE", s.str("name") + " is not in use.");
            shifts.add(s);
        }
        List<LocalDate> dates = new ArrayList<>(new TreeSet<>(f.dates()));
        LocalDate today = staff.today();
        if (dates.getFirst().isBefore(today)) throw ApiException.rule("PAST_DATE", "A roster can only be set from today onwards.");
        List<Map<String, Object>> conflicts = new ArrayList<>();
        Map<Row, List<Instant[]>> plan = new java.util.LinkedHashMap<>();
        int created = 0;
        Set<Long> people = new LinkedHashSet<>(f.employeeIds());
        for (Long id : people) {
            Row e = staff.visible(id);
            if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not active.");
            // Locking the person means two rosters saved at once cannot both miss the other's shift.
            db.list("SELECT id FROM employees WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
            int n = 0;
            for (LocalDate d : dates) {
                Row s = shifts.get(n++ % shifts.size());
                Instant[] t = instants(d, s);
                String clash = clash(id, d, t);
                if (clash != null) {
                    conflicts.add(map("employeeId", id, "employeeName", e.str("fullName"), "date", d, "reason", clash));
                    continue;
                }
                db.insertDoc("shift_assignments", map("employee_id", id, "shift_id", s.lng("id"), "department_id", e.lng("departmentId"), "work_date", d,
                        "starts_at", t[0], "ends_at", t[1], "notes", f.notes()));
                created++;
            }
            if (e.lng("userId") != null) plan.put(e, List.of());
        }
        if (!conflicts.isEmpty() && !f.skipConflicts()) {
            throw ApiException.rule("ROSTER_CONFLICT", conflicts.size() + " of these shifts clash with another shift or approved leave. Nothing was saved.", Map.of("conflicts", conflicts));
        }
        if (created > 0) {
            String period = dates.size() == 1 ? "on " + dates.getFirst() : "from " + dates.getFirst() + " to " + dates.getLast();
            notifications.sendTo(plan.keySet().stream().map(e -> e.lng("userId")).toList(), NotificationEvent.ROSTER_PUBLISHED, "INFO", "Your roster was updated",
                    "New shifts were added for you " + period + ".", "/hospital/shifts", null);
            audit.record("ROSTER_ASSIGNED", "ROSTER", null, "Assigned " + created + " shift(s) to " + people.size() + " staff " + period, null, map("employeeIds", people, "shiftIds", f.shiftIds()));
        }
        return map("created", created, "conflicts", conflicts);
    }

    private Instant[] instants(LocalDate d, Row s) {
        LocalTime a = LocalTime.parse(s.get("startTime").toString()), b = LocalTime.parse(s.get("endTime").toString());
        return new Instant[] {d.atTime(a).atZone(staff.zone()).toInstant(), (b.isAfter(a) ? d : d.plusDays(1)).atTime(b).atZone(staff.zone()).toInstant()};
    }

    private String clash(long employee, LocalDate day, Instant[] t) {
        Row other = db.one("""
                SELECT s.name, a.work_date FROM shift_assignments a JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                 WHERE a.tenant_id = :tenantId AND a.employee_id = :e AND a.status = 'SCHEDULED' AND a.starts_at < :to AND a.ends_at > :from LIMIT 1""",
                map("e", employee, "from", t[0], "to", t[1])).orElse(null);
        if (other != null) return "Already on the " + other.str("name") + " shift of " + other.date("workDate");
        return db.one("""
                SELECT t.name FROM leave_requests l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                 WHERE l.tenant_id = :tenantId AND l.employee_id = :e AND l.status = 'APPROVED' AND :d BETWEEN l.from_date AND l.to_date LIMIT 1""", map("e", employee, "d", day))
                .map(l -> "On approved " + l.str("name").toLowerCase()).orElse(null);
    }

    @Transactional
    public void cancel(long id) {
        Row a = db.require("Rostered shift", """
                SELECT a.id, a.employee_id, a.work_date, a.starts_at, s.name AS shift_name FROM shift_assignments a JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                 WHERE a.tenant_id = :tenantId AND a.id = :id AND a.status = 'SCHEDULED' FOR UPDATE OF a""", map("id", id));
        Row e = staff.visible(a.lng("employeeId"));
        // A shift that has started is part of the attendance record; removing it would hide an absence.
        if (!a.instant("startsAt").isAfter(Clock.now())) throw ApiException.rule("SHIFT_STARTED", "This shift has already started, so it stays on the record. Use an attendance correction instead.");
        db.update("UPDATE shift_assignments SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        if (e.lng("userId") != null) {
            notifications.sendTo(List.of(e.lng("userId")), NotificationEvent.ROSTER_PUBLISHED, "INFO", "A shift was removed from your roster",
                    a.str("shiftName") + " on " + a.date("workDate") + " no longer applies.", "/hospital/shifts", null);
        }
        audit.record("ROSTER_REMOVED", "ROSTER", id, "Removed " + e.str("fullName") + " from the " + a.str("shiftName") + " shift of " + a.date("workDate"));
    }
}
