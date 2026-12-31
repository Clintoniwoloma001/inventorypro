package com.inventrypro.hospital.booking;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** When each doctor can be booked: weekly sessions, less leave, holidays and blocked time, up to a daily limit. */
@Service
@RequiredArgsConstructor
public class ScheduleService {
    private final TenantDb db;
    private final Staff staff;
    private final AuditService audit;

    /** Appointments that take up a place. */
    static final String HOLDS = "status IN ('PENDING','CONFIRMED','ARRIVED','IN_PROGRESS','COMPLETED')";

    public record Slot(Instant startsAt, Instant endsAt, String label) {}

    /** {@code closed} says why nobody can be booked, or is null. */
    public record Day(LocalDate date, int capacity, int booked, List<Slot> free, String closed) {
        public boolean full() {
            return closed == null && (booked >= capacity || free.isEmpty());
        }

        public boolean open() {
            return closed == null && booked < capacity && !free.isEmpty();
        }
    }

    private record Span(LocalTime from, LocalTime to) {}

    // ------------------------------------------------------------------ availability

    /** {@code notice}: whether the hospital's minimum notice applies, as it does to the public but not to its own staff. */
    @Transactional(readOnly = true)
    public List<Day> days(long doctorId, LocalDate from, LocalDate to, boolean notice) {
        Row doctor = doctor(doctorId);
        Map<String, Object> p = map("d", doctorId, "e", doctor.lng("employeeId"), "from", from, "to", to);
        List<Row> sessions = db.list("SELECT * FROM doctor_sessions WHERE tenant_id = :tenantId AND doctor_id = :d ORDER BY weekday, start_time", p);
        List<Row> exceptions = db.list("SELECT * FROM schedule_exceptions WHERE tenant_id = :tenantId AND (doctor_id = :d OR doctor_id IS NULL) AND to_date >= :from AND from_date <= :to ORDER BY id", p);
        List<Row> leave = db.list("SELECT from_date, to_date FROM leave_requests WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'APPROVED' AND to_date >= :from AND from_date <= :to", p);
        List<Row> taken = db.list("SELECT appointment_date, starts_at, ends_at FROM appointments WHERE tenant_id = :tenantId AND doctor_id = :d AND appointment_date BETWEEN :from AND :to AND " + HOLDS, p);
        List<LocalDate> rostered = doctor.bool("followRoster") ? db.list("SELECT DISTINCT work_date FROM shift_assignments WHERE tenant_id = :tenantId AND employee_id = :e AND status <> 'CANCELLED' AND work_date BETWEEN :from AND :to", p).stream().map(r -> r.date("workDate")).toList() : null;
        Instant earliest = Clock.now();
        if (notice) earliest = earliest.plusSeconds(60L * db.require("Hospital settings", "SELECT booking_notice_minutes FROM hospital_profiles WHERE tenant_id = :tenantId", map()).integer("bookingNoticeMinutes"));
        List<Day> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) out.add(day(doctor, d, sessions, exceptions, leave, taken, rostered, earliest));
        return out;
    }

    private Day day(Row doctor, LocalDate d, List<Row> sessions, List<Row> exceptions, List<Row> leave, List<Row> taken, List<LocalDate> rostered, Instant earliest) {
        List<Row> mine = taken.stream().filter(a -> a.date("appointmentDate").equals(d)).toList();
        List<Row> today = exceptions.stream().filter(x -> !d.isBefore(x.date("fromDate")) && !d.isAfter(x.date("toDate"))).toList();
        List<Row> weekly = sessions.stream().filter(s -> s.integer("weekday") == d.getDayOfWeek().getValue()).toList();
        int capacity = doctor.integer("maxPerDay");
        if (!weekly.isEmpty() && weekly.stream().allMatch(s -> s.get("maxPatients") != null)) capacity = Math.min(capacity, weekly.stream().mapToInt(s -> s.integer("maxPatients")).sum());
        for (Row x : today) if ("LIMIT".equals(x.str("kind"))) capacity = x.integer("maxPatients");
        String closed = null;
        for (Row x : today) if (List.of("HOLIDAY", "BLOCKED").contains(x.str("kind")) && x.get("startTime") == null) closed = "HOLIDAY".equals(x.str("kind")) ? "Holiday: " + x.str("reason") : "Not available";
        if (closed == null && leave.stream().anyMatch(l -> !d.isBefore(l.date("fromDate")) && !d.isAfter(l.date("toDate")))) closed = "On leave";
        List<Span> open = new ArrayList<>();
        if (rostered == null || rostered.contains(d)) for (Row s : weekly) {
            Span whole = new Span(time(s, "startTime"), time(s, "endTime"));
            open.addAll(s.get("breakStart") == null ? List.of(whole) : without(List.of(whole), new Span(time(s, "breakStart"), time(s, "breakEnd"))));
        }
        for (Row x : today) if ("EXTRA".equals(x.str("kind"))) open.add(new Span(time(x, "startTime"), time(x, "endTime")));
        for (Row x : today) if (List.of("HOLIDAY", "BLOCKED").contains(x.str("kind")) && x.get("startTime") != null) open = without(open, new Span(time(x, "startTime"), time(x, "endTime")));
        if (closed != null) return new Day(d, 0, mine.size(), List.of(), closed);
        if (open.isEmpty()) return new Day(d, 0, mine.size(), List.of(), "No clinic");
        List<Slot> free = new ArrayList<>();
        int minutes = doctor.integer("slotMinutes");
        open.sort(Comparator.comparing(Span::from));
        for (Span s : open) {
            for (int at = s.from().toSecondOfDay() / 60; at + minutes <= s.to().toSecondOfDay() / 60; at += minutes) {
                LocalTime t = LocalTime.of(at / 60, at % 60);
                Instant a = d.atTime(t).atZone(staff.zone()).toInstant(), b = a.plusSeconds(minutes * 60L);
                if (a.isBefore(earliest) || mine.stream().anyMatch(m -> m.instant("startsAt").isBefore(b) && m.instant("endsAt").isAfter(a)) || free.stream().anyMatch(f -> f.startsAt().isBefore(b) && f.endsAt().isAfter(a))) continue;
                free.add(new Slot(a, b, t.toString()));
            }
        }
        return new Day(d, capacity, mine.size(), free, null);
    }

    private static LocalTime time(Row r, String k) {
        return LocalTime.parse(r.get(k).toString());
    }

    private static List<Span> without(List<Span> spans, Span hole) {
        List<Span> out = new ArrayList<>();
        for (Span s : spans) {
            if (!hole.from().isBefore(s.to()) || !hole.to().isAfter(s.from())) {
                out.add(s);
                continue;
            }
            if (s.from().isBefore(hole.from())) out.add(new Span(s.from(), hole.from()));
            if (hole.to().isBefore(s.to())) out.add(new Span(hole.to(), s.to()));
        }
        return out;
    }

    /** The first day with a free place on or after a date, within the booking window. */
    public Day next(long doctorId, LocalDate from, boolean notice) {
        LocalDate today = staff.today(), start = from.isBefore(today) ? today : from, last = today.plusDays(window());
        for (LocalDate a = start; !a.isAfter(last); a = a.plusDays(14)) {
            LocalDate b = a.plusDays(13).isAfter(last) ? last : a.plusDays(13);
            for (Day d : days(doctorId, a, b, notice)) if (d.open()) return d;
        }
        return null;
    }

    int window() {
        return db.require("Hospital settings", "SELECT booking_window_days FROM hospital_profiles WHERE tenant_id = :tenantId", map()).integer("bookingWindowDays");
    }

    // ------------------------------------------------------------------ doctors and their weeks

    public Row doctor(long id) {
        return db.require("Doctor", """
                \nSELECT d.*, s.name AS specialty_name, e.user_id, e.status AS employee_status, e.branch_id FROM doctor_profiles d JOIN specialties s ON s.tenant_id = d.tenant_id AND s.id = d.specialty_id JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.employee_id
                 WHERE d.tenant_id = :tenantId AND d.id = :id""", map("id", id));
    }

    /** Every doctor with a schedule, and today's places. */
    @Transactional(readOnly = true)
    public List<Row> doctors(LocalDate date) {
        LocalDate day = date == null ? staff.today() : date;
        List<Row> out = db.list("""
                \nSELECT d.*, s.name AS specialty_name, e.full_name, e.status AS employee_status FROM doctor_profiles d JOIN specialties s ON s.tenant_id = d.tenant_id AND s.id = d.specialty_id JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.employee_id
                 WHERE d.tenant_id = :tenantId AND e.status = 'ACTIVE' ORDER BY s.name, d.display_name""");
        List<Row> sessions = db.list("SELECT * FROM doctor_sessions WHERE tenant_id = :tenantId ORDER BY weekday, start_time");
        for (Row d : out) {
            d.put("sessions", sessions.stream().filter(s -> s.lng("doctorId").equals(d.lng("id"))).toList());
            d.put("day", days(d.lng("id"), day, day, false).getFirst());
        }
        return out;
    }

    public record SessionForm(@Min(1) @Max(7) int weekday, @NotNull LocalTime startTime, @NotNull LocalTime endTime, LocalTime breakStart, LocalTime breakEnd, @Min(1) Integer maxPatients) {}

    public record DoctorForm(@NotNull Long employeeId, @NotNull Long specialtyId, @NotBlank @Size(max = 160) String displayName, @Size(max = 120) String designation, @Size(max = 1000) String bio, boolean publicBooking, @Min(5) @Max(240) int slotMinutes, @Min(1) @Max(200) int maxPerDay, boolean followRoster,
                             @NotNull @Size(max = 30) List<@Valid SessionForm> sessions) {}

    @Transactional
    public long save(Long id, DoctorForm f) {
        db.require("Staff member", "SELECT id FROM employees WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", f.employeeId()));
        db.require("Specialty", "SELECT id FROM specialties WHERE tenant_id = :tenantId AND id = :id", map("id", f.specialtyId()));
        for (SessionForm s : f.sessions()) {
            if (!s.endTime().isAfter(s.startTime())) throw ApiException.rule("SESSION_TIMES", "A session must end after it starts.");
            if ((s.breakStart() == null) != (s.breakEnd() == null) || (s.breakStart() != null && (s.breakStart().isBefore(s.startTime()) || s.breakEnd().isAfter(s.endTime()) || !s.breakEnd().isAfter(s.breakStart())))) throw ApiException.rule("BREAK_TIMES", "The break must fall inside the session.");
            if (f.sessions().stream().anyMatch(o -> o != s && o.weekday() == s.weekday() && o.startTime().isBefore(s.endTime()) && o.endTime().isAfter(s.startTime()))) throw ApiException.rule("SESSIONS_OVERLAP", "Two sessions on the same day overlap.");
        }
        Map<String, Object> c = map("employee_id", f.employeeId(), "specialty_id", f.specialtyId(), "display_name", f.displayName().trim(), "designation", blank(f.designation()), "bio", blank(f.bio()), "public_booking", f.publicBooking(), "slot_minutes", f.slotMinutes(), "max_per_day", f.maxPerDay(), "follow_roster", f.followRoster());
        try {
            if (id == null) id = db.insertDoc("doctor_profiles", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("""
                        \nUPDATE doctor_profiles SET specialty_id = :specialty_id, display_name = :display_name, designation = :designation, bio = :bio, public_booking = :public_booking, slot_minutes = :slot_minutes, max_per_day = :max_per_day, follow_roster = :follow_roster, updated_at = :now
                         WHERE tenant_id = :tenantId AND id = :id AND employee_id = :employee_id""", c, "NOT_FOUND", "Doctor was not found.");
            }
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_SET_UP", "This doctor already has a schedule.");
        }
        db.update("DELETE FROM doctor_sessions WHERE tenant_id = :tenantId AND doctor_id = :d", map("d", id));
        for (SessionForm s : f.sessions()) db.insert("doctor_sessions", map("doctor_id", id, "weekday", s.weekday(), "start_time", s.startTime(), "end_time", s.endTime(), "break_start", s.breakStart(), "break_end", s.breakEnd(), "max_patients", s.maxPatients()));
        audit.record("DOCTOR_SCHEDULE", "DOCTOR", id, "Saved the schedule of " + f.displayName().trim() + ": up to " + f.maxPerDay() + " patients a day");
        return id;
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    @Transactional(readOnly = true)
    public List<Row> exceptions() {
        return db.list("SELECT x.*, d.display_name AS doctor_name FROM schedule_exceptions x LEFT JOIN doctor_profiles d ON d.tenant_id = x.tenant_id AND d.id = x.doctor_id WHERE x.tenant_id = :tenantId AND x.to_date >= :t ORDER BY x.from_date, x.id", map("t", staff.today()));
    }

    // ------------------------------------------------------------------ specialties and kinds of appointment

    @Transactional(readOnly = true)
    public Map<String, Object> setup() {
        return map("specialties", db.list("SELECT id, name, description, department_id, status FROM specialties WHERE tenant_id = :tenantId ORDER BY status, name"), "types", db.list("SELECT id, name, encounter_kind, public_booking, status FROM appointment_types WHERE tenant_id = :tenantId ORDER BY status, id"),
                "staff", db.list("SELECT e.id, e.full_name, e.job_title FROM employees e WHERE e.tenant_id = :tenantId AND e.status = 'ACTIVE' ORDER BY e.full_name"));
    }

    public record SpecialtyForm(@NotBlank @Size(max = 120) String name, @Size(max = 500) String description, Long departmentId, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional
    public long specialty(Long id, SpecialtyForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "description", blank(f.description()), "department_id", f.departmentId(), "status", f.status() == null ? "ACTIVE" : f.status());
        return upsert("specialties", "name = :name, description = :description, department_id = :department_id, status = :status", id, c);
    }

    public record TypeForm(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "OUTPATIENT|SPECIALIST|FOLLOW_UP|TELECONSULTATION") String encounterKind, boolean publicBooking, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional
    public long type(Long id, TypeForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "encounter_kind", f.encounterKind(), "public_booking", f.publicBooking(), "status", f.status() == null ? "ACTIVE" : f.status());
        return upsert("appointment_types", "name = :name, encounter_kind = :encounter_kind, public_booking = :public_booking, status = :status", id, c);
    }

    private long upsert(String table, String set, Long id, Map<String, Object> c) {
        try {
            if (id == null) return db.insertDoc(table, c);
            c.put("id", id);
            c.put("now", Clock.now());
            db.updateOne("UPDATE " + table + " SET " + set + ", updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "It was not found.");
            return id;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "That name is already in the list.");
        }
    }
}
