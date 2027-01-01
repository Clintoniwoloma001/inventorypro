package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.accountability.AccountabilityService;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.security.RequestInfo;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Clocking in and out by GPS. The server alone decides: it uses its own clock and checks the reported position against the
 * hospital's locations. Every attempt is kept, including those refused, so a pattern of failed or distant attempts can be seen.
 */
@Service
@RequiredArgsConstructor
public class AttendanceService {
    /** Somebody who worked without a rostered shift and never clocked out is closed after this long. */
    private static final Duration UNSCHEDULED_LIMIT = Duration.ofHours(16);

    private final TenantDb db;
    private final AccountabilityService accountability;
    private final LatenessService lateness;
    private final Staff staff;
    private final TransactionTemplate tx;
    private final NotificationService notifications;
    private final AuditService audit;

    public record LocationForm(@NotNull Long branchId, @NotBlank @Size(max = 120) String name, @Size(max = 120) String building,
                               @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude, @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
                               @Min(10) @Max(5000) int radiusM, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record RulesForm(@Min(0) @Max(240) int lateGraceMinutes, @Min(0) @Max(240) int earlyGraceMinutes, @Min(0) @Max(720) int clockInEarlyMinutes,
                            @Min(15) @Max(1440) int missingOutAfterMinutes, @Min(5) @Max(1000) int maxAccuracyM, boolean allowUnscheduled) {}

    public record ClockForm(@NotNull @Pattern(regexp = "CLOCK_IN|CLOCK_OUT") String type, @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
                            @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude, @NotNull @DecimalMin("0") Double accuracyM) {}

    /** Times are the hospital's local time, as people write them. */
    public record CorrectionForm(Long recordId, Long assignmentId, @NotNull LocalDateTime clockIn, LocalDateTime clockOut, @NotBlank @Size(min = 5, max = 500) String reason) {}

    // ------------------------------------------------------------------ settings

    @Transactional(readOnly = true)
    public Row rules() {
        return db.require("Hospital settings", """
                SELECT late_grace_minutes, early_grace_minutes, clock_in_early_minutes, missing_out_after_minutes, max_accuracy_m, allow_unscheduled
                  FROM hospital_profiles WHERE tenant_id = :tenantId""", map());
    }

    @Transactional
    public Row saveRules(RulesForm f) {
        db.update("""
                UPDATE hospital_profiles SET late_grace_minutes = :l, early_grace_minutes = :e, clock_in_early_minutes = :c, missing_out_after_minutes = :m, max_accuracy_m = :a,
                       allow_unscheduled = :u, updated_at = :now WHERE tenant_id = :tenantId""", map("l", f.lateGraceMinutes(), "e", f.earlyGraceMinutes(), "c", f.clockInEarlyMinutes(),
                "m", f.missingOutAfterMinutes(), "a", f.maxAccuracyM(), "u", f.allowUnscheduled(), "now", Clock.now()));
        audit.record("ATTENDANCE_RULES", "ATTENDANCE", null, "Changed the attendance rules", null, map("rules", f));
        return rules();
    }

    @Transactional(readOnly = true)
    public List<Row> locations() {
        return db.list("""
                SELECT l.id, l.branch_id, b.name AS branch_name, l.name, l.building, l.latitude, l.longitude, l.radius_m, l.status FROM attendance_locations l
                  JOIN branches b ON b.tenant_id = l.tenant_id AND b.id = l.branch_id WHERE l.tenant_id = :tenantId ORDER BY l.status, l.name""");
    }

    @Transactional(readOnly = true)
    public List<Row> sites() {
        return db.list("SELECT id, name FROM branches WHERE tenant_id = :tenantId ORDER BY is_head_office DESC, name");
    }

    @Transactional
    public long saveLocation(Long id, LocationForm f) {
        Principals.requireBranch(f.branchId());
        db.require("Site", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", f.branchId()));
        Map<String, Object> c = map("branch_id", f.branchId(), "name", f.name().trim(), "building", f.building(), "latitude", f.latitude(), "longitude", f.longitude(),
                "radius_m", f.radiusM(), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) {
                id = db.insertDoc("attendance_locations", c);
            } else {
                db.require("Location", "SELECT id FROM attendance_locations WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("""
                        UPDATE attendance_locations SET branch_id = :branch_id, name = :name, building = :building, latitude = :latitude, longitude = :longitude,
                               radius_m = :radius_m, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c, "NOT_FOUND", "Location was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a location called " + f.name().trim() + ".");
        }
        audit.record("ATTENDANCE_LOCATION", "ATTENDANCE", id, "Saved attendance location " + f.name().trim() + " (radius " + f.radiusM() + " m)", f.branchId(), map("location", f));
        return id;
    }

    public record PointForm(@NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude, @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude, @NotNull @DecimalMin("0") Double accuracyM) {}

    /** What clocking in from this point would find, by the same measurement the clock uses. Nobody is clocked in and the point is not kept. */
    @Transactional(readOnly = true)
    public Map<String, Object> testPoint(PointForm f) {
        List<Row> places = db.list("SELECT id, name, latitude, longitude, radius_m FROM attendance_locations WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name");
        int allowed = rules().integer("maxAccuracyM");
        Row nearest = null;
        double best = Double.MAX_VALUE;
        for (Row l : places) {
            double d = Geo.metres(f.latitude(), f.longitude(), ((Number) l.get("latitude")).doubleValue(), ((Number) l.get("longitude")).doubleValue());
            double edge = d - l.integer("radiusM");
            l.with("distanceM", Math.round(d * 10) / 10.0).with("edgeM", Math.round(edge * 10) / 10.0).with("inside", edge <= 0);
            if (edge < best) {
                best = edge;
                nearest = l;
            }
        }
        boolean accurate = f.accuracyM() <= allowed;
        String code = nearest == null ? "NO_LOCATIONS" : !accurate ? "LOW_ACCURACY" : best > 0 ? "OUTSIDE_AREA" : "INSIDE";
        return map("code", code, "allowed", "INSIDE".equals(code), "maxAccuracyM", allowed, "nearest", nearest, "locations", places);
    }

    // ------------------------------------------------------------------ clocking

    private record Outcome(Row record, String code, String message, Map<String, Object> details) {}

    /** Records the attempt whatever happens, then tells the person plainly why it was refused. */
    public Row clock(ClockForm f) {
        Outcome o = tx.execute(s -> attempt(f));
        if (o.code() != null) throw ApiException.rule(o.code(), o.message(), o.details());
        return o.record();
    }

    private Outcome attempt(ClockForm f) {
        Row me = staff.requireMe();
        long e = me.lng("id");
        db.list("SELECT id FROM employees WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", e));
        Row rules = rules();
        Instant now = Clock.now();
        boolean in = "CLOCK_IN".equals(f.type());

        // The nearest edge wins, so overlapping zones and several buildings work together.
        Row nearest = null;
        double best = Double.MAX_VALUE, distance = 0;
        List<Row> places = db.list("SELECT id, name, latitude, longitude, radius_m FROM attendance_locations WHERE tenant_id = :tenantId AND status = 'ACTIVE'");
        for (Row l : places) {
            double d = Geo.metres(f.latitude(), f.longitude(), ((Number) l.get("latitude")).doubleValue(), ((Number) l.get("longitude")).doubleValue());
            if (d - l.integer("radiusM") < best) {
                best = d - l.integer("radiusM");
                nearest = l;
                distance = d;
            }
        }
        if (nearest == null) return refuse(e, f, null, null, "NO_LOCATIONS", "Your hospital has not set up its attendance locations yet. Tell your administrator.");
        if (f.accuracyM() > rules.integer("maxAccuracyM")) {
            return refuse(e, f, nearest, distance, "LOW_ACCURACY", "Your phone's location is only accurate to about " + Math.round(f.accuracyM()) + " m; it must be within "
                    + rules.integer("maxAccuracyM") + " m. Turn on precise location, move near a window or outdoors, and try again.");
        }
        if (best > 0) {
            return refuse(e, f, nearest, distance, "OUTSIDE_AREA", "You are about " + metres(distance) + " from " + nearest.str("name") + ". Clock " + (in ? "in" : "out")
                    + " from inside the hospital's area (within " + nearest.integer("radiusM") + " m).");
        }
        Row open = db.one("""
                SELECT r.*, a.ends_at FROM attendance_records r LEFT JOIN shift_assignments a ON a.tenant_id = r.tenant_id AND a.id = r.assignment_id
                 WHERE r.tenant_id = :tenantId AND r.employee_id = :e AND r.status = 'OPEN' FOR UPDATE OF r""", map("e", e)).orElse(null);
        if (open != null && overdue(open, rules, now)) {
            missingOut(open);
            open = null;
            if (!in) return refuse(e, f, nearest, distance, "MISSING_OUT", "Your last shift ended without a clock-out and has been closed. Ask for an attendance correction.");
        }
        return in ? clockIn(f, e, open, nearest, distance, rules, now) : clockOut(f, e, open, nearest, distance, rules, now);
    }

    private Outcome clockIn(ClockForm f, long e, Row open, Row place, double distance, Row rules, Instant now) {
        if (open != null) return refuse(e, f, place, distance, "ALREADY_IN", "You are already clocked in since " + time(open.instant("clockInAt")) + ".");
        LocalDate today = staff.today();
        Row leave = db.one("""
                SELECT t.name, l.to_date FROM leave_requests l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                 WHERE l.tenant_id = :tenantId AND l.employee_id = :e AND l.status = 'APPROVED' AND :d BETWEEN l.from_date AND l.to_date""", map("e", e, "d", today)).orElse(null);
        Row shift = db.one("""
                SELECT a.id, a.work_date, a.starts_at, a.ends_at, s.name FROM shift_assignments a JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                 WHERE a.tenant_id = :tenantId AND a.employee_id = :e AND a.status = 'SCHEDULED' AND a.starts_at <= :early AND a.ends_at > :now
                   AND NOT EXISTS (SELECT 1 FROM attendance_records r WHERE r.tenant_id = a.tenant_id AND r.assignment_id = a.id) ORDER BY a.starts_at LIMIT 1""",
                map("e", e, "early", now.plus(Duration.ofMinutes(rules.integer("clockInEarlyMinutes"))), "now", now)).orElse(null);
        // A night shift that began yesterday, before the leave, may still be worked to its end.
        if (leave != null && (shift == null || !shift.date("workDate").isBefore(today))) {
            return refuse(e, f, place, distance, "ON_LEAVE", "You are on approved " + leave.str("name").toLowerCase() + " until " + leave.date("toDate") + ". Ask HR to cancel the leave if you are back at work.");
        }
        if (shift == null) {
            Row next = db.one("""
                    SELECT a.starts_at, s.name FROM shift_assignments a JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                     WHERE a.tenant_id = :tenantId AND a.employee_id = :e AND a.status = 'SCHEDULED' AND a.starts_at > :now AND a.work_date = :d ORDER BY a.starts_at LIMIT 1""",
                    map("e", e, "now", now, "d", today)).orElse(null);
            if (next != null) {
                return refuse(e, f, place, distance, "TOO_EARLY", "Your " + next.str("name") + " shift starts at " + time(next.instant("startsAt")) + ". You can clock in from "
                        + time(next.instant("startsAt").minus(Duration.ofMinutes(rules.integer("clockInEarlyMinutes")))) + ".");
            }
            if (db.count("SELECT COUNT(*) FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND work_date = :d", map("e", e, "d", today)) > 0) {
                return refuse(e, f, place, distance, "ALREADY_COMPLETED", "Your attendance for today is already complete.");
            }
            if (!rules.bool("allowUnscheduled")) return refuse(e, f, place, distance, "NOT_SCHEDULED", "You have no shift now. Ask your supervisor to add you to the roster.");
        }
        long late = shift == null ? 0 : Math.max(0, Duration.between(shift.instant("startsAt"), now).toMinutes());
        if (late <= rules.integer("lateGraceMinutes")) late = 0;
        long id = db.insert("attendance_records", map("employee_id", e, "assignment_id", shift == null ? null : shift.lng("id"), "work_date", shift == null ? today : shift.date("workDate"),
                "clock_in_at", now, "clock_in_location_id", place.lng("id"), "minutes_late", late, "created_at", now, "updated_at", now));
        event(e, id, f, true, null, place, distance, null);
        if (late > 0) lateness.count(e, shift.date("workDate"));
        return done(id);
    }

    private Outcome clockOut(ClockForm f, long e, Row open, Row place, double distance, Row rules, Instant now) {
        if (open == null) return refuse(e, f, place, distance, "NOT_IN", "You are not clocked in, so there is nothing to clock out of.");
        Instant in = open.instant("clockInAt");
        if (Duration.between(in, now).toSeconds() < 60) return refuse(e, f, place, distance, "TOO_SOON", "You clocked in less than a minute ago.");
        List<Row> owed = accountability.outstanding(open.lng("id"));
        if (!owed.isEmpty()) {
            Outcome no = refuse(e, f, place, distance, AccountabilityService.CODE, AccountabilityService.MESSAGE);
            no.details().put("reports", owed);
            return no;
        }
        long early = open.get("endsAt") == null ? 0 : Math.max(0, Duration.between(now, open.instant("endsAt")).toMinutes());
        if (early <= rules.integer("earlyGraceMinutes")) early = 0;
        db.update("""
                UPDATE attendance_records SET clock_out_at = :now, clock_out_location_id = :l, minutes_early = :early, minutes_worked = :w, status = 'COMPLETE', updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id""", map("now", now, "l", place.lng("id"), "early", early, "w", Duration.between(in, now).toMinutes(), "id", open.lng("id")));
        event(e, open.lng("id"), f, true, null, place, distance, null);
        return done(open.lng("id"));
    }

    private Outcome done(long id) {
        return new Outcome(db.require("Attendance", RECORDS + " AND r.id = :id", map("id", id)), null, null, null);
    }

    private Outcome refuse(long e, ClockForm f, Row place, Double distance, String code, String message) {
        event(e, null, f, false, code, place, distance, message);
        return new Outcome(null, code, message, map("distanceM", distance == null ? null : Math.round(distance), "location", place == null ? null : place.str("name")));
    }

    private void event(long e, Long record, ClockForm f, boolean ok, String code, Row place, Double distance, String details) {
        RequestInfo r = RequestInfo.current();
        db.insert("attendance_events", map("employee_id", e, "record_id", record, "event_type", f.type(), "accepted", ok, "reason_code", code, "latitude", f.latitude(), "longitude", f.longitude(),
                "accuracy_m", f.accuracyM(), "distance_m", distance, "location_id", place == null ? null : place.lng("id"), "details", details, "user_id", Principals.userIdOrNull(),
                "ip_address", r.ip(), "user_agent", r.userAgent(), "created_at", Clock.now()));
    }

    private String time(Instant i) {
        return DateTimeFormatter.ofPattern("HH:mm").format(i.atZone(staff.zone()));
    }

    private static String metres(double d) {
        return d < 1000 ? Math.round(d) + " m" : "%.1f km".formatted(d / 1000);
    }

    // ------------------------------------------------------------------ missing clock-outs

    private static boolean overdue(Row open, Row rules, Instant now) {
        Instant limit = open.get("endsAt") == null ? open.instant("clockInAt").plus(UNSCHEDULED_LIMIT) : open.instant("endsAt").plus(Duration.ofMinutes(rules.integer("missingOutAfterMinutes")));
        return now.isAfter(limit);
    }

    /** Closes records nobody clocked out of. The time worked stays unknown until a correction is approved. Run by the hourly job. */
    @Transactional
    public int closeMissing() {
        Row rules = db.one("SELECT * FROM hospital_profiles WHERE tenant_id = :tenantId", map()).orElse(null);
        if (rules == null) return 0;
        int n = 0;
        for (Row open : db.list("""
                SELECT r.*, a.ends_at FROM attendance_records r LEFT JOIN shift_assignments a ON a.tenant_id = r.tenant_id AND a.id = r.assignment_id
                 WHERE r.tenant_id = :tenantId AND r.status = 'OPEN' FOR UPDATE OF r SKIP LOCKED""")) {
            if (!overdue(open, rules, Clock.now())) continue;
            missingOut(open);
            n++;
        }
        return n;
    }

    private void missingOut(Row r) {
        db.update("UPDATE attendance_records SET status = 'MISSING_OUT', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", r.lng("id")));
        db.insert("attendance_events", map("employee_id", r.lng("employeeId"), "record_id", r.lng("id"), "event_type", "MISSING_OUT", "accepted", true, "details", "No clock-out was recorded", "created_at", Clock.now()));
        Long user = db.require("Staff member", "SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", r.lng("employeeId"))).lng("userId");
        if (user != null) {
            notifications.sendTo(List.of(user), NotificationEvent.ATTENDANCE_DECIDED, "WARNING", "You did not clock out on " + r.date("workDate"),
                    "Ask for a correction so your hours can be counted.", "/hospital/attendance", "missing-out:" + r.lng("id"));
        }
    }

    // ------------------------------------------------------------------ reading

    private static final String RECORDS = """
            SELECT r.id, r.employee_id, e.full_name AS employee_name, e.employee_no, d.name AS department_name, (SELECT b.name FROM branches b WHERE b.tenant_id = e.tenant_id AND b.id = e.branch_id) AS branch_name, r.assignment_id, s.name AS shift_name, r.work_date, r.clock_in_at, r.clock_out_at,
                   li.name AS clock_in_location, lo.name AS clock_out_location, r.minutes_late, r.minutes_early, r.minutes_worked, r.status, r.corrected
              FROM attendance_records r JOIN employees e ON e.tenant_id = r.tenant_id AND e.id = r.employee_id
              LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
              LEFT JOIN shift_assignments a ON a.tenant_id = r.tenant_id AND a.id = r.assignment_id
              LEFT JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
              LEFT JOIN attendance_locations li ON li.tenant_id = r.tenant_id AND li.id = r.clock_in_location_id
              LEFT JOIN attendance_locations lo ON lo.tenant_id = r.tenant_id AND lo.id = r.clock_out_location_id
             WHERE r.tenant_id = :tenantId""";

    /** What the clock screen needs: today's or the current shift, whether the person is in, and any leave. */
    @Transactional(readOnly = true)
    public Map<String, Object> today() {
        Row me = staff.requireMe();
        Instant now = Clock.now();
        LocalDate today = staff.today();
        Map<String, Object> p = map("e", me.lng("id"), "d", today, "now", now);
        Map<String, Object> out = new HashMap<>();
        out.put("employee", me);
        out.put("serverTime", now);
        out.put("open", db.one(RECORDS + " AND r.employee_id = :e AND r.status = 'OPEN'", p).orElse(null));
        out.put("records", db.list(RECORDS + " AND r.employee_id = :e AND r.work_date = :d ORDER BY r.id", p));
        out.put("shifts", db.list("""
                SELECT a.id, a.work_date, a.starts_at, a.ends_at, s.name, s.colour FROM shift_assignments a JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                 WHERE a.tenant_id = :tenantId AND a.employee_id = :e AND a.status = 'SCHEDULED' AND a.ends_at > :now ORDER BY a.starts_at LIMIT 4""", p));
        out.put("leave", db.one("""
                SELECT t.name, l.from_date, l.to_date, l.status FROM leave_requests l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                 WHERE l.tenant_id = :tenantId AND l.employee_id = :e AND l.status IN ('APPROVED','PENDING') AND :d BETWEEN l.from_date AND l.to_date ORDER BY l.status LIMIT 1""", p).orElse(null));
        out.put("rules", rules());
        out.put("locationsReady", db.count("SELECT COUNT(*) FROM attendance_locations WHERE tenant_id = :tenantId AND status = 'ACTIVE'", map()) > 0);
        return out;
    }

    @Transactional(readOnly = true)
    public List<Row> mine(LocalDate from, LocalDate to) {
        ShiftService.range(from, to);
        return days(from, to, null, null, staff.requireMe().lng("id"));
    }

    @Transactional(readOnly = true)
    public List<Row> register(LocalDate from, LocalDate to, Long branchId, Long departmentId, Long employeeId) {
        ShiftService.range(from, to);
        if (employeeId != null) staff.visible(employeeId);
        return days(from, to, branchId, departmentId, employeeId);
    }

    /**
     * One line per person per day that matters: every rostered shift, every record, and every day of approved leave. Approved
     * leave is never an absence; leave still awaiting approval is shown as such.
     */
    List<Row> days(LocalDate from, LocalDate to, Long branchId, Long departmentId, Long employeeId) {
        boolean self = employeeId != null && staff.me().map(m -> Objects.equals(m.lng("id"), employeeId)).orElse(false);
        String who = " AND (CAST(:b AS bigint) IS NULL OR e.branch_id = :b) AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d) AND (CAST(:emp AS bigint) IS NULL OR e.id = :emp)" + (self ? "" : staff.clause("e"));
        Map<String, Object> p = staff.scope(map("from", from, "to", to, "b", branchId, "d", departmentId, "emp", employeeId));
        List<Row> records = db.list(RECORDS + " AND r.work_date BETWEEN :from AND :to" + who, p);
        Map<Long, Row> byAssignment = new HashMap<>();
        records.stream().filter(r -> r.lng("assignmentId") != null).forEach(r -> byAssignment.put(r.lng("assignmentId"), r));
        List<Row> leave = db.list("""
                SELECT l.employee_id, e.full_name AS employee_name, e.employee_no, d.name AS department_name, (SELECT b.name FROM branches b WHERE b.tenant_id = e.tenant_id AND b.id = e.branch_id) AS branch_name, l.from_date, l.to_date, l.status, t.name AS leave_type FROM leave_requests l
                  JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                  LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                 WHERE l.tenant_id = :tenantId AND l.status IN ('APPROVED','PENDING') AND l.from_date <= :to AND l.to_date >= :from""" + who, p);
        Instant now = Clock.now();
        List<Row> out = new ArrayList<>();
        Map<String, Boolean> shown = new HashMap<>();
        for (Row a : db.list("""
                SELECT a.id AS assignment_id, a.employee_id, e.full_name AS employee_name, e.employee_no, d.name AS department_name, (SELECT b.name FROM branches b WHERE b.tenant_id = e.tenant_id AND b.id = e.branch_id) AS branch_name, a.work_date, a.starts_at, a.ends_at, s.name AS shift_name
                  FROM shift_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                  LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                 WHERE a.tenant_id = :tenantId AND a.status = 'SCHEDULED' AND a.work_date BETWEEN :from AND :to""" + who, p)) {
            Row r = byAssignment.remove(a.lng("assignmentId"));
            LocalDate day = a.date("workDate");
            if (r != null) {
                r.with("startsAt", a.get("startsAt")).with("endsAt", a.get("endsAt")).with("day", worked(r));
                out.add(r);
            } else {
                Row l = onLeave(leave, a.lng("employeeId"), day, "APPROVED");
                Row pending = l == null ? onLeave(leave, a.lng("employeeId"), day, "PENDING") : null;
                String state = l != null ? "ON_LEAVE" : pending != null ? "LEAVE_PENDING" : a.instant("endsAt").isBefore(now) ? "ABSENT" : a.instant("startsAt").isBefore(now) ? "NOT_IN_YET" : "SCHEDULED";
                out.add(a.with("day", state).with("leaveType", l != null ? l.str("leaveType") : pending != null ? pending.str("leaveType") : null));
            }
            shown.put(a.lng("employeeId") + "/" + day, true);
        }
        for (Row r : records) {
            if (r.get("day") != null) continue;
            out.add(r.with("day", worked(r)));
            shown.put(r.lng("employeeId") + "/" + r.date("workDate"), true);
        }
        for (Row l : leave) {
            if (!"APPROVED".equals(l.str("status"))) continue;
            LocalDate last = l.date("toDate").isAfter(to) ? to : l.date("toDate");
            for (LocalDate d = l.date("fromDate").isBefore(from) ? from : l.date("fromDate"); !d.isAfter(last); d = d.plusDays(1)) {
                if (shown.putIfAbsent(l.lng("employeeId") + "/" + d, true) != null) continue;
                out.add(new Row().with("employeeId", l.lng("employeeId")).with("employeeName", l.str("employeeName")).with("employeeNo", l.str("employeeNo"))
                        .with("departmentName", l.str("departmentName")).with("branchName", l.str("branchName")).with("workDate", d).with("day", "ON_LEAVE").with("leaveType", l.str("leaveType")));
            }
        }
        out.sort(java.util.Comparator.comparing((Row r) -> r.date("workDate")).reversed().thenComparing(r -> r.str("employeeName")));
        return out;
    }

    private static String worked(Row r) {
        return "MISSING_OUT".equals(r.str("status")) ? "MISSING_OUT" : r.integer("minutesLate") > 0 ? "LATE" : r.integer("minutesEarly") > 0 ? "LEFT_EARLY" : "PRESENT";
    }

    private static Row onLeave(List<Row> leave, long employee, LocalDate d, String status) {
        return leave.stream().filter(l -> l.lng("employeeId") == employee && status.equals(l.str("status")) && !d.isBefore(l.date("fromDate")) && !d.isAfter(l.date("toDate"))).findFirst().orElse(null);
    }

    /** Every attempt, including those refused, with where it was made from. */
    @Transactional(readOnly = true)
    public PageResult events(Long employeeId, Boolean accepted, int page, int size) {
        return db.page("v.id, v.employee_id, e.full_name AS employee_name, v.event_type, v.accepted, v.reason_code, v.details, v.accuracy_m, v.distance_m, l.name AS location_name, v.ip_address, v.created_at", """
                \nFROM attendance_events v JOIN employees e ON e.tenant_id = v.tenant_id AND e.id = v.employee_id
                  LEFT JOIN attendance_locations l ON l.tenant_id = v.tenant_id AND l.id = v.location_id
                 WHERE v.tenant_id = :tenantId AND (CAST(:e AS bigint) IS NULL OR v.employee_id = :e) AND (CAST(:a AS boolean) IS NULL OR v.accepted = :a)""" + staff.clause("e"),
                "v.id DESC", staff.scope(map("e", employeeId, "a", accepted)), page, size);
    }

    // ------------------------------------------------------------------ corrections

    @Transactional
    public long requestCorrection(CorrectionForm f) {
        Row me = staff.requireMe();
        long e = me.lng("id");
        ZoneId z = staff.zone();
        Instant in = f.clockIn().atZone(z).toInstant(), out = f.clockOut() == null ? null : f.clockOut().atZone(z).toInstant();
        if (in.isAfter(Clock.now()) || (out != null && out.isAfter(Clock.now()))) throw ApiException.rule("FUTURE_TIME", "A correction cannot be in the future.");
        if (out != null && (!out.isAfter(in) || Duration.between(in, out).toHours() > 24)) throw ApiException.rule("TIME_ORDER", "Clock-out must be after clock-in and within 24 hours of it.");
        LocalDate day = f.clockIn().toLocalDate();
        Long assignment = f.assignmentId();
        if (f.recordId() != null) {
            Row r = db.require("Attendance record", "SELECT employee_id, assignment_id, work_date FROM attendance_records WHERE tenant_id = :tenantId AND id = :id AND employee_id = :e", map("id", f.recordId(), "e", e));
            assignment = r.lng("assignmentId");
            day = r.date("workDate");
        } else if (assignment != null) {
            Row a = db.require("Rostered shift", "SELECT work_date FROM shift_assignments WHERE tenant_id = :tenantId AND id = :id AND employee_id = :e AND status = 'SCHEDULED'", map("id", assignment, "e", e));
            if (db.count("SELECT COUNT(*) FROM attendance_records WHERE tenant_id = :tenantId AND assignment_id = :a", map("a", assignment)) > 0) {
                throw ApiException.conflict("RECORD_EXISTS", "That shift already has an attendance record. Correct the record instead.");
            }
            day = a.date("workDate");
        }
        if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(day, f.clockIn().toLocalDate())) > 1) throw ApiException.rule("WRONG_DAY", "The clock-in time does not belong to the shift of " + day + ".");
        if (db.count("SELECT COUNT(*) FROM attendance_corrections WHERE tenant_id = :tenantId AND employee_id = :e AND work_date = :d AND status = 'PENDING'", map("e", e, "d", day)) > 0) {
            throw ApiException.conflict("CORRECTION_PENDING", "A correction for that day is already waiting for a decision.");
        }
        long id = db.insertDoc("attendance_corrections", map("employee_id", e, "record_id", f.recordId(), "assignment_id", assignment, "work_date", day, "requested_in", in, "requested_out", out, "reason", f.reason().trim()));
        String title = me.str("fullName") + " asked for an attendance correction";
        List<Long> to = staff.supervisors(e, "hospital.attendance.approve");
        if (to.isEmpty()) notifications.sendToOthers(NotificationEvent.ATTENDANCE_CORRECTION, "INFO", title, "For " + day + ": " + f.reason().trim(), "/hospital/attendance?tab=corrections", me.lng("branchId"));
        else notifications.sendTo(to, NotificationEvent.ATTENDANCE_CORRECTION, "INFO", title, "For " + day + ": " + f.reason().trim(), "/hospital/attendance?tab=corrections", null);
        audit.record("ATTENDANCE_CORRECTION_REQUESTED", "ATTENDANCE", id, me.str("fullName") + " asked to correct " + day + ": " + f.reason().trim(), me.lng("branchId"), null);
        return id;
    }

    @Transactional(readOnly = true)
    public PageResult corrections(String status, boolean own, int page, int size) {
        String who = own ? " AND c.employee_id = :me" : staff.clause("e");
        Map<String, Object> p = staff.scope(map("s", status == null || status.isBlank() ? null : status, "me", own ? staff.requireMe().lng("id") : 0));
        return db.page("""
                c.id, c.employee_id, e.full_name AS employee_name, c.record_id, c.assignment_id, c.work_date, c.requested_in, c.requested_out, c.reason, c.status, c.decision_note, c.decided_at,
                u.full_name AS decided_by_name, c.created_at, r.clock_in_at, r.clock_out_at, s.name AS shift_name""", """
                \nFROM attendance_corrections c JOIN employees e ON e.tenant_id = c.tenant_id AND e.id = c.employee_id
                  LEFT JOIN attendance_records r ON r.tenant_id = c.tenant_id AND r.id = c.record_id
                  LEFT JOIN shift_assignments a ON a.tenant_id = c.tenant_id AND a.id = c.assignment_id LEFT JOIN shifts s ON s.tenant_id = a.tenant_id AND s.id = a.shift_id
                  LEFT JOIN users u ON u.tenant_id = c.tenant_id AND u.id = c.decided_by
                 WHERE c.tenant_id = :tenantId AND (CAST(:s AS text) IS NULL OR c.status = :s)""" + who, "CASE c.status WHEN 'PENDING' THEN 0 ELSE 1 END, c.id DESC", p, page, size);
    }

    @Transactional
    public void decideCorrection(long id, boolean approve, String note) {
        Row c = db.require("Correction", "SELECT * FROM attendance_corrections WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        Row e = staff.visible(c.lng("employeeId"));
        staff.notOwn(e);
        if (!"PENDING".equals(c.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This correction is already " + c.str("status").toLowerCase() + ".");
        if (!approve && (note == null || note.isBlank())) throw ApiException.rule("REASON_REQUIRED", "Say why the correction is rejected.");
        Long recordId = c.lng("recordId");
        Row before = null;
        if (approve) {
            Row rules = rules();
            Row shift = c.lng("assignmentId") == null ? null : db.one("SELECT starts_at, ends_at FROM shift_assignments WHERE tenant_id = :tenantId AND id = :id", map("id", c.lng("assignmentId"))).orElse(null);
            Instant in = c.instant("requestedIn"), out = c.instant("requestedOut");
            long late = shift == null ? 0 : Math.max(0, Duration.between(shift.instant("startsAt"), in).toMinutes());
            long early = shift == null || out == null ? 0 : Math.max(0, Duration.between(out, shift.instant("endsAt")).toMinutes());
            Map<String, Object> v = map("in", in, "out", out, "late", late <= rules.integer("lateGraceMinutes") ? 0 : late, "early", early <= rules.integer("earlyGraceMinutes") ? 0 : early,
                    "worked", out == null ? null : Duration.between(in, out).toMinutes(), "status", out == null ? "MISSING_OUT" : "COMPLETE", "now", Clock.now());
            if (recordId != null) {
                before = db.require("Attendance record", "SELECT clock_in_at, clock_out_at, minutes_late, minutes_early, minutes_worked, status FROM attendance_records WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", recordId));
                v.put("id", recordId);
                db.update("""
                        UPDATE attendance_records SET clock_in_at = :in, clock_out_at = :out, minutes_late = :late, minutes_early = :early, minutes_worked = :worked, status = :status, corrected = TRUE,
                               updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", v);
            } else {
                recordId = db.insert("attendance_records", map("employee_id", e.lng("id"), "assignment_id", c.lng("assignmentId"), "work_date", c.date("workDate"), "clock_in_at", in, "clock_out_at", out,
                        "minutes_late", v.get("late"), "minutes_early", v.get("early"), "minutes_worked", v.get("worked"), "status", v.get("status"), "corrected", true, "created_at", Clock.now(), "updated_at", Clock.now()));
            }
            db.insert("attendance_events", map("employee_id", e.lng("id"), "record_id", recordId, "event_type", "CORRECTION", "accepted", true, "details", clip("Approved by " + staff.actor() + ": " + c.str("reason")),
                    "user_id", Principals.userIdOrNull(), "created_at", Clock.now()));
            lateness.count(e.lng("id"), c.date("workDate"));
        }
        db.update("""
                UPDATE attendance_corrections SET status = :s, record_id = :r, decided_by = :u, decided_at = :now, decision_note = :n, before_values = :b, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id""", map("s", approve ? "APPROVED" : "REJECTED", "r", recordId, "u", Principals.userIdOrNull(), "now", Clock.now(), "n", note,
                "b", before == null ? null : SqlRows.json(before), "id", id));
        if (e.lng("userId") != null) {
            notifications.sendTo(List.of(e.lng("userId")), NotificationEvent.ATTENDANCE_DECIDED, approve ? "SUCCESS" : "WARNING", "Your attendance correction was " + (approve ? "approved" : "rejected"),
                    "For " + c.date("workDate") + "." + (note == null || note.isBlank() ? "" : " " + note), "/hospital/attendance", null);
        }
        audit.record(approve ? "ATTENDANCE_CORRECTED" : "ATTENDANCE_CORRECTION_REJECTED", "ATTENDANCE", id, (approve ? "Approved" : "Rejected") + " the attendance correction of " + e.str("fullName") + " for " + c.date("workDate"),
                e.lng("branchId"), map("before", before, "requestedIn", c.get("requestedIn"), "requestedOut", c.get("requestedOut"), "reason", c.str("reason"), "note", note));
    }

    private static String clip(String s) {
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
