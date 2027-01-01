package com.inventrypro.hospital.booking;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Appointments, booked by the public or by staff. A doctor's row is locked while a place is taken, so the daily limit holds
 * whatever happens at the same moment. A confirmed appointment is never moved without the patient choosing the new time.
 */
@Service
@RequiredArgsConstructor
public class BookingService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'at' h:mm a", Locale.UK);

    private final TenantDb db;
    private final Staff staff;
    private final ScheduleService schedules;
    private final EmailOutbox email;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AppProperties props;
    private final Clinic clinic;

    private static final String VIEW = """
            \nSELECT a.*, d.display_name AS doctor_name, d.designation, s.name AS specialty_name, t.name AS type_name, t.encounter_kind, p.patient_no, p.full_name AS patient_name, n.id AS moved_to_id
              FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id JOIN specialties s ON s.tenant_id = a.tenant_id AND s.id = a.specialty_id JOIN appointment_types t ON t.tenant_id = a.tenant_id AND t.id = a.type_id
              LEFT JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id LEFT JOIN appointments n ON n.tenant_id = a.tenant_id AND n.moved_from_id = a.id WHERE a.tenant_id = :tenantId""";

    // ------------------------------------------------------------------ staff

    public record StaffForm(Long patientId, @Size(max = 160) String fullName, @Size(max = 40) String phone, @Email @Size(max = 190) String email, @NotNull Long doctorId, @NotNull Long typeId, @NotNull Instant startsAt, @Size(max = 500) String complaint, boolean urgent, @Size(max = 500) String exceptionReason) {}

    @Transactional
    public Row book(StaffForm f) {
        String name = f.fullName(), phone = f.phone(), mail = f.email();
        if (f.patientId() != null) {
            Row p = db.require("Patient", "SELECT full_name, phone, email, status FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", f.patientId()));
            if (!"ACTIVE".equals(p.str("status"))) throw ApiException.rule("PATIENT_INACTIVE", "This patient's record is not active.");
            name = p.str("fullName");
            if (ScheduleService.blank(phone) == null) phone = p.str("phone");
            if (ScheduleService.blank(mail) == null) mail = p.str("email");
        }
        if (ScheduleService.blank(name) == null) throw ApiException.rule("NAME", "Enter the patient's name.");
        return row(take(new Taking(f.patientId(), name, ScheduleService.blank(phone) == null ? "Not given" : phone, mail, null, null, null, f.patientId() != null, f.complaint(), f.doctorId(), f.typeId(), null, f.startsAt(), "STAFF", f.urgent(), f.exceptionReason(), null)));
    }

    private record Taking(Long patientId, String name, String phone, String email, LocalDate born, String sex, String mrn, boolean returning, String complaint, long doctorId, long typeId, Long linkId, Instant startsAt, String source, boolean urgent, String exceptionReason, Long movedFrom) {}

    private long take(Taking t) {
        // Everybody booking this doctor waits here, so the count below cannot change before the place is taken.
        db.require("Doctor", "SELECT id FROM doctor_profiles WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", t.doctorId()));
        Row doctor = schedules.doctor(t.doctorId());
        boolean visitor = "PUBLIC".equals(t.source());
        if (!"ACTIVE".equals(doctor.str("employeeStatus")) || (visitor && !doctor.bool("publicBooking"))) throw ApiException.rule("DOCTOR_CLOSED", doctor.str("displayName") + " is not taking bookings.");
        Row type = db.require("Kind of appointment", "SELECT * FROM appointment_types WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", t.typeId()));
        if (visitor && !type.bool("publicBooking")) throw ApiException.notFound("Kind of appointment");
        LocalDate date = t.startsAt().atZone(staff.zone()).toLocalDate(), today = staff.today();
        if (date.isBefore(today) || date.isAfter(today.plusDays(schedules.window()))) throw ApiException.rule("DATE", "Choose a day within the next " + schedules.window() + " days.");
        ScheduleService.Day day = schedules.days(t.doctorId(), date, date, visitor).getFirst();
        ScheduleService.Slot slot = day.free().stream().filter(s -> s.startsAt().equals(t.startsAt())).findFirst().orElse(null);
        String reason = ScheduleService.blank(t.exceptionReason());
        boolean exception = false;
        if (day.closed() != null || slot == null || day.booked() >= day.capacity()) {
            boolean may = !visitor && Principals.can("appointments.exceptions");
            if (!may || reason == null || reason.length() < 5) {
                ScheduleService.Day next = schedules.next(t.doctorId(), day.open() ? date : date.plusDays(1), visitor);
                boolean full = day.closed() == null && day.booked() >= day.capacity();
                throw ApiException.rule(full ? "DAY_FULL" : "SLOT_TAKEN", (full ? doctor.str("displayName") + " is fully booked on that day." : day.closed() != null ? doctor.str("displayName") + " is not available on that day." : "That time has just been taken.")
                        + (next == null ? "" : " The next free time is " + next.free().getFirst().startsAt().atZone(staff.zone()).format(WHEN) + "."), map("next", next, "canOverride", may));
            }
            if (t.startsAt().isBefore(Clock.now().minusSeconds(3600))) throw ApiException.rule("DATE", "That time has passed.");
            exception = true;
        }
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String token = HexFormat.of().formatHex(b), ref = reference();
        long id = db.insertDoc("appointments", map("booking_ref", ref, "token", token, "patient_id", t.patientId(), "full_name", t.name().trim(), "phone", t.phone().trim(), "email", ScheduleService.blank(t.email()), "date_of_birth", t.born(), "sex", t.sex(), "claimed_mrn", ScheduleService.blank(t.mrn()), "returning_patient", t.returning(),
                "complaint", ScheduleService.blank(t.complaint()), "doctor_id", t.doctorId(), "specialty_id", doctor.lng("specialtyId"), "type_id", t.typeId(), "link_id", t.linkId(), "branch_id", doctor.lng("branchId"), "appointment_date", date, "starts_at", t.startsAt(), "ends_at", t.startsAt().plusSeconds(60L * doctor.integer("slotMinutes")),
                "status", "CONFIRMED", "source", t.source(), "urgent", t.urgent(), "exception_reason", exception ? reason : null, "exception_by_name", exception ? staff.actor() : null, "capacity_before", day.capacity(), "capacity_after", day.booked() + 1, "moved_from_id", t.movedFrom()));
        event(id, "BOOKED", null, "CONFIRMED", exception ? "Beyond the normal schedule: " + reason : null);
        audit.record(exception ? "APPOINTMENT_EXCEPTION" : "APPOINTMENT_BOOKED", "APPOINTMENT", id, "Appointment " + ref + " with " + doctor.str("displayName") + " on " + date + (exception ? ", beyond the limit (" + (day.booked() + 1) + " of " + day.capacity() + "): " + reason : ""));
        write(id, "Your appointment is confirmed", "Your appointment with " + doctor.str("displayName") + " is on " + t.startsAt().atZone(staff.zone()).format(WHEN) + ". Your booking reference is " + ref + ". You can change or cancel it from the link below.", "See your appointment");
        if (doctor.lng("userId") != null && !Objects.equals(doctor.lng("userId"), Principals.userIdOrNull())) notifications.sendTo(List.of(doctor.lng("userId")), NotificationEvent.APPOINTMENT_MINE, "INFO", "New appointment on " + date, ref + ", " + t.startsAt().atZone(staff.zone()).toLocalTime() + ".", "/hospital/appointments", null);
        if (visitor) notifications.sendToOthers(NotificationEvent.APPOINTMENT_BOOKED, "INFO", "A patient booked online", ref + " with " + doctor.str("displayName") + " on " + date + ".", "/hospital/appointments?date=" + date, doctor.lng("branchId"));
        return id;
    }

    private String reference() {
        for (int n = 0; n < 20; n++) {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 8; i++) s.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length())));
            if (db.count("SELECT COUNT(*) FROM appointments WHERE tenant_id = :tenantId AND booking_ref = :r", map("r", s.toString())) == 0) return s.toString();
        }
        throw ApiException.conflict("TRY_AGAIN", "Please try again.");
    }

    private void event(long id, String action, String from, String to, String note) {
        db.insert("record_events", map("entity_type", "APPOINTMENT", "entity_id", id, "action", action, "from_status", from, "to_status", to, "note", Clinic.cut(note, 1000), "user_id", Principals.userIdOrNull(), "user_name", Principals.current().isEmpty() ? "Patient" : staff.actor(), "created_at", Clock.now()));
    }

    /** Emails the patient if there is an address. A demonstration hospital writes to nobody. */
    private void write(long id, String heading, String body, String button) {
        Row a = db.require("Appointment", "SELECT a.email, a.token, t.name AS hospital, t.is_demo FROM appointments a JOIN tenants t ON t.id = a.tenant_id WHERE a.tenant_id = :tenantId AND a.id = :id", map("id", id));
        if (a.str("email") == null || a.bool("isDemo")) return;
        email.queue(TenantContext.require(), a.str("email"), heading + " | " + a.str("hospital"), heading, body + "\n\n" + a.str("hospital"), button, "/appointment/" + a.str("token"));
    }

    @Transactional(readOnly = true)
    public Row row(long id) {
        Row a = db.require("Appointment", VIEW + " AND a.id = :id", map("id", id));
        return shown(a).with("history", db.list("SELECT action, from_status, to_status, note, user_name, created_at FROM record_events WHERE tenant_id = :tenantId AND entity_type = 'APPOINTMENT' AND entity_id = :id ORDER BY id", map("id", id)));
    }

    private Row shown(Row a) {
        a.put("link", props.webUrl().replaceAll("/+$", "") + "/appointment/" + a.str("token"));
        a.remove("token");
        return a;
    }

    @Transactional(readOnly = true)
    public List<Row> list(LocalDate from, LocalDate to, Long doctorId, String status, String q, boolean mine) {
        LocalDate a = from == null ? staff.today() : from, b = to == null ? a : to;
        Long me = staff.me().map(e -> e.lng("id")).orElse(0L);
        return db.list(VIEW + """
                 \nAND a.appointment_date BETWEEN :from AND :to AND (CAST(:d AS bigint) IS NULL OR a.doctor_id = :d) AND (CAST(:s AS text) IS NULL OR a.status = :s) AND (NOT :mine OR d.employee_id = :me)
                 AND (CAST(:like AS text) IS NULL OR a.full_name ILIKE :like OR a.phone ILIKE :like OR a.booking_ref ILIKE :like OR p.patient_no ILIKE :like)""" + own() + com.inventrypro.common.BranchScope.clause("a.branch_id") + " ORDER BY a.starts_at, a.id LIMIT 500",
                clinic.reader(com.inventrypro.common.BranchScope.params(map("from", a, "to", b, "d", doctorId, "s", ScheduleService.blank(status), "mine", mine, "me", me, "like", ScheduleService.blank(q) == null ? null : "%" + q.trim() + "%")))).stream().map(this::shown).toList();
    }

    /** A doctor sees what is booked with them or by them; a nurse, the patients in their care; the front desk, administrators and owner, all of it. */
    private String own() {
        if (!clinic.limited()) return "";
        return Principals.can("clinical.consult") ? " AND (d.employee_id = :rdE OR a.created_by = :rdU)" : " AND p.id IS NOT NULL AND " + Clinic.BASIS + " IS NOT NULL";
    }

    private void allowed(long id) {
        if (clinic.limited()) db.require("Appointment", VIEW + " AND a.id = :id" + own(), clinic.reader(map("id", id)));
    }

    /** One appointment, for whoever may see it. */
    @Transactional(readOnly = true)
    public Row see(long id) {
        allowed(id);
        return row(id);
    }

    /** Records that might be the person who booked, for the front desk to confirm. Nobody is linked automatically. */
    @Transactional(readOnly = true)
    public List<Row> matches(long id) {
        Row a = db.require("Appointment", "SELECT * FROM appointments WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        String digits = a.str("phone").replaceAll("[^0-9]", "");
        return db.list("""
                \nSELECT p.id, p.patient_no, p.full_name, p.phone, p.date_of_birth, p.sex FROM patients p WHERE p.tenant_id = :tenantId AND p.status = 'ACTIVE' AND ((CAST(:mrn AS text) IS NOT NULL AND lower(p.patient_no) = lower(:mrn))
                   OR (length(:ph) >= 7 AND right(regexp_replace(p.phone, '[^0-9]', '', 'g'), 10) = right(:ph, 10)) OR lower(p.full_name) = lower(:n)) ORDER BY (lower(p.patient_no) = lower(COALESCE(:mrn, ''))) DESC, p.id LIMIT 10""", map("mrn", a.str("claimedMrn"), "ph", digits, "n", a.str("fullName")));
    }

    @Transactional
    public void link(long id, long patientId) {
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", patientId));
        db.updateOne("UPDATE appointments SET patient_id = :p, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", patientId, "now", Clock.now(), "id", id), "NOT_FOUND", "Appointment was not found.");
        event(id, "PATIENT_LINKED", null, null, null);
    }

    private static final List<String> OPEN = List.of("PENDING", "CONFIRMED", "NEEDS_NEW_TIME");

    @Transactional
    public Row move(long id, Instant startsAt, Long doctorId, String reason, String exceptionReason) {
        allowed(id);
        return row(shift(id, startsAt, doctorId, reason, exceptionReason, "STAFF"));
    }

    private long shift(long id, Instant startsAt, Long doctorId, String reason, String exceptionReason, String source) {
        // Doctor first, then appointment: the same order as blocking time, so the two never wait for each other.
        db.list("SELECT id FROM doctor_profiles WHERE tenant_id = :tenantId AND id IN (SELECT doctor_id FROM appointments WHERE tenant_id = :tenantId AND id = :id) FOR UPDATE", map("id", id));
        Row a = db.require("Appointment", "SELECT * FROM appointments WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!OPEN.contains(a.str("status"))) throw ApiException.rule("APPOINTMENT_CLOSED", "This appointment can no longer be changed.");
        // The old place is given up first, so moving within a full day works.
        status(a, "RESCHEDULED", reason);
        return take(new Taking(a.lng("patientId"), a.str("fullName"), a.str("phone"), a.str("email"), a.date("dateOfBirth"), a.str("sex"), a.str("claimedMrn"), a.bool("returningPatient"), a.str("complaint"), doctorId == null ? a.lng("doctorId") : doctorId, a.lng("typeId"), a.lng("linkId"), startsAt, source,
                a.bool("urgent"), exceptionReason, id));
    }

    private void status(Row a, String to, String reason) {
        db.update("UPDATE appointments SET status = :s, status_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "r", Clinic.cut(ScheduleService.blank(reason), 500), "now", Clock.now(), "id", a.lng("id")));
        event(a.lng("id"), to, a.str("status"), to, reason);
    }

    /** CANCELLED or NO_SHOW, by staff. */
    @Transactional
    public void close(long id, String to, String reason) {
        allowed(id);
        Row a = db.require("Appointment", "SELECT * FROM appointments WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!OPEN.contains(a.str("status"))) throw ApiException.rule("APPOINTMENT_CLOSED", "This appointment can no longer be changed.");
        if ("NO_SHOW".equals(to) && a.instant("startsAt").isAfter(Clock.now())) throw ApiException.rule("NOT_YET", "The appointment time has not come yet.");
        if ("CANCELLED".equals(to) && ScheduleService.blank(reason) == null) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        status(a, to, reason);
        audit.record("APPOINTMENT_" + to, "APPOINTMENT", id, staff.actor() + " set " + a.str("bookingRef") + " to " + to.toLowerCase().replace('_', ' ') + (reason == null ? "" : ": " + reason));
        if ("CANCELLED".equals(to)) {
            write(id, "Your appointment was cancelled", "Your appointment on " + a.instant("startsAt").atZone(staff.zone()).format(WHEN) + " was cancelled by the hospital. Reason: " + reason.trim() + ". You can choose another time from the link below.", "Choose another time");
            offerWaiting(a.lng("doctorId"), a.date("appointmentDate"));
        }
    }

    // ------------------------------------------------------------------ a doctor who becomes unavailable

    public record ExceptionForm(Long doctorId, @NotNull @Pattern(regexp = "BLOCKED|EXTRA|LIMIT|HOLIDAY") String kind, @NotNull LocalDate fromDate, @NotNull LocalDate toDate, LocalTime startTime, LocalTime endTime, @Min(1) Integer maxPatients, @NotBlank @Size(max = 255) String reason, boolean confirmed) {}

    /** Blocked time and holidays free no place by themselves: everybody booked there is asked to choose a new time. */
    @Transactional
    public Map<String, Object> exception(ExceptionForm f) {
        if (f.toDate().isBefore(f.fromDate())) throw ApiException.rule("DATES", "The last day is before the first.");
        if (f.fromDate().isBefore(staff.today())) throw ApiException.rule("DATES", "Choose today or a later day.");
        if ((f.startTime() == null) != (f.endTime() == null) || (f.startTime() != null && !f.endTime().isAfter(f.startTime()))) throw ApiException.rule("TIMES", "Enter a start and a later end time, or neither for the whole day.");
        if (f.doctorId() == null && !"HOLIDAY".equals(f.kind())) throw ApiException.rule("DOCTOR", "Choose a doctor.");
        if ("EXTRA".equals(f.kind()) && f.startTime() == null) throw ApiException.rule("TIMES", "Enter the times of the extra clinic.");
        if ("LIMIT".equals(f.kind()) && f.maxPatients() == null) throw ApiException.rule("LIMIT", "Enter how many patients.");
        List<Row> affected = List.of();
        if (List.of("BLOCKED", "HOLIDAY").contains(f.kind())) {
            db.list("SELECT id FROM doctor_profiles WHERE tenant_id = :tenantId AND (CAST(:d AS bigint) IS NULL OR id = :d) ORDER BY id FOR UPDATE", map("d", f.doctorId()));
            affected = db.list("SELECT * FROM appointments WHERE tenant_id = :tenantId AND (CAST(:d AS bigint) IS NULL OR doctor_id = :d) AND appointment_date BETWEEN :a AND :b AND status IN ('PENDING','CONFIRMED') AND starts_at > :now ORDER BY starts_at", map("d", f.doctorId(), "a", f.fromDate(), "b", f.toDate(), "now", Clock.now())).stream()
                    .filter(a -> f.startTime() == null || (a.instant("startsAt").atZone(staff.zone()).toLocalTime().isBefore(f.endTime()) && a.instant("endsAt").atZone(staff.zone()).toLocalTime().isAfter(f.startTime()))).toList();
            if (!affected.isEmpty() && !f.confirmed()) throw ApiException.rule("PATIENTS_BOOKED", affected.size() + " patient(s) are booked in that time. They will each be asked to choose a new time.", map("count", affected.size()));
        }
        long id = db.insertDoc("schedule_exceptions", map("doctor_id", f.doctorId(), "kind", f.kind(), "from_date", f.fromDate(), "to_date", f.toDate(), "start_time", f.startTime(), "end_time", f.endTime(), "max_patients", f.maxPatients(), "reason", f.reason().trim()));
        for (Row a : affected) {
            status(a, "NEEDS_NEW_TIME", f.reason());
            write(a.lng("id"), "Please choose a new time", "We are sorry. The doctor is no longer available on " + a.instant("startsAt").atZone(staff.zone()).format(WHEN) + ". Please choose a new time from the link below. Nothing is changed until you do.", "Choose a new time");
        }
        audit.record("SCHEDULE_EXCEPTION", "DOCTOR", f.doctorId(), staff.actor() + " set " + f.kind().toLowerCase() + " time from " + f.fromDate() + " to " + f.toDate() + ": " + f.reason().trim() + (affected.isEmpty() ? "" : ". " + affected.size() + " patient(s) asked to choose a new time"));
        if (!affected.isEmpty()) notifications.sendToOthers(NotificationEvent.APPOINTMENT_BOOKED, "WARNING", affected.size() + " appointment(s) need a new time", "Call the patients who gave no email address.", "/hospital/appointments?view=NEEDS_NEW_TIME", null);
        return map("id", id, "affected", affected.size(), "withoutEmail", affected.stream().filter(a -> a.str("email") == null).count());
    }

    @Transactional
    public void removeException(long id) {
        db.updateOne("DELETE FROM schedule_exceptions WHERE tenant_id = :tenantId AND id = :id", map("id", id), "NOT_FOUND", "It was not found.");
        audit.record("SCHEDULE_EXCEPTION_REMOVED", "DOCTOR", null, staff.actor() + " removed a schedule exception");
    }

    /** Appointments whose old time is gone and who have not chosen a new one. */
    @Transactional(readOnly = true)
    public List<Row> needTime() {
        return db.list(VIEW + " AND a.status = 'NEEDS_NEW_TIME'" + own() + " ORDER BY a.starts_at LIMIT 200", clinic.reader(map())).stream().map(this::shown).toList();
    }

    // ------------------------------------------------------------------ the next visit, from the doctor's screen

    /** Books the first free time on or after a date with the same doctor. Null when the doctor has no schedule or no place; the date is then on the follow-up list. */
    @Transactional
    public Row followUp(long patientId, Long employeeId, LocalDate on, String reason) {
        Row d = employeeId == null ? null : db.one("SELECT id FROM doctor_profiles WHERE tenant_id = :tenantId AND employee_id = :e", map("e", employeeId)).orElse(null);
        Row type = db.one("SELECT id FROM appointment_types WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND encounter_kind = 'FOLLOW_UP' ORDER BY id LIMIT 1", map()).orElse(null);
        if (d == null || type == null || on.isAfter(staff.today().plusDays(schedules.window()))) return null;
        ScheduleService.Day day = schedules.next(d.lng("id"), on, false);
        if (day == null) return null;
        return book(new StaffForm(patientId, null, null, null, d.lng("id"), type.lng("id"), day.free().getFirst().startsAt(), reason, false, null));
    }

    /** People asked to come back who have no appointment and have not been seen since. */
    @Transactional(readOnly = true)
    public List<Row> followUpsDue() {
        return db.list("""
                \nSELECT e.id AS encounter_id, e.follow_up_on, p.id AS patient_id, p.patient_no, p.full_name AS patient_name, p.phone, c.full_name AS clinician_name, d.id AS doctor_id FROM encounters e JOIN patients p ON p.tenant_id = e.tenant_id AND p.id = e.patient_id AND p.status = 'ACTIVE'
                  LEFT JOIN employees c ON c.tenant_id = e.tenant_id AND c.id = e.clinician_id LEFT JOIN doctor_profiles d ON d.tenant_id = e.tenant_id AND d.employee_id = e.clinician_id
                 WHERE e.tenant_id = :tenantId AND e.follow_up_on IS NOT NULL AND e.follow_up_on <= :until AND e.status = 'COMPLETED' AND NOT EXISTS (SELECT 1 FROM encounters x WHERE x.tenant_id = e.tenant_id AND x.patient_id = e.patient_id AND x.id > e.id AND x.status <> 'CANCELLED')
                   AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.tenant_id = e.tenant_id AND a.patient_id = e.patient_id AND a.created_at >= e.completed_at AND a.status NOT IN ('CANCELLED','RESCHEDULED','NO_SHOW'))""" + clinic.only() + " ORDER BY e.follow_up_on LIMIT 200", clinic.reader(map("until", staff.today().plusDays(7))));
    }

    // ------------------------------------------------------------------ booking links

    public record LinkForm(@NotBlank @Size(max = 120) String name, Long specialtyId, Long doctorId, @Size(max = 160) String heading, @Size(max = 500) String message, @Future LocalDate expiresOn, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional(readOnly = true)
    public List<Row> links() {
        String base = props.webUrl().replaceAll("/+$", "");
        return db.list("""
                \nSELECT l.*, s.name AS specialty_name, d.display_name AS doctor_name, (SELECT COUNT(*) FROM appointments a WHERE a.tenant_id = l.tenant_id AND a.link_id = l.id) AS booked FROM booking_links l LEFT JOIN specialties s ON s.tenant_id = l.tenant_id AND s.id = l.specialty_id LEFT JOIN doctor_profiles d ON d.tenant_id = l.tenant_id AND d.id = l.doctor_id
                 WHERE l.tenant_id = :tenantId ORDER BY l.status, l.id""").stream().map(l -> l.with("url", base + "/book/" + l.str("slug"))).toList();
    }

    @Transactional
    public long link(Long id, LinkForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "specialty_id", f.specialtyId(), "doctor_id", f.doctorId(), "heading", ScheduleService.blank(f.heading()), "message", ScheduleService.blank(f.message()), "expires_on", f.expiresOn(), "status", f.status() == null ? "ACTIVE" : f.status());
        if (id != null) {
            c.put("id", id);
            c.put("now", Clock.now());
            db.updateOne("UPDATE booking_links SET name = :name, specialty_id = :specialty_id, doctor_id = :doctor_id, heading = :heading, message = :message, expires_on = :expires_on, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "Link was not found.");
        } else {
            String hospital = db.require("Hospital", "SELECT name FROM tenants WHERE id = :tenantId", map()).str("name").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
            byte[] b = new byte[4];
            RANDOM.nextBytes(b);
            c.put("slug", (hospital.length() > 40 ? hospital.substring(0, 40).replaceAll("-$", "") : hospital.isEmpty() ? "hospital" : hospital) + "-" + HexFormat.of().formatHex(b));
            id = db.insertDoc("booking_links", c);
        }
        audit.record("BOOKING_LINK", "BOOKING_LINK", id, "Saved the booking link " + f.name().trim());
        return id;
    }

    // ------------------------------------------------------------------ the public side: nothing here reads a clinical record

    private Row openLink(String slug) {
        Row l = db.require("Booking page", "SELECT * FROM booking_links WHERE tenant_id = :tenantId AND slug = :s AND status = 'ACTIVE'", map("s", slug));
        if (l.get("expiresOn") != null && l.date("expiresOn").isBefore(staff.today())) throw ApiException.notFound("Booking page");
        return l;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> page(String slug) {
        Row l = openLink(slug);
        List<Row> doctors = db.list("""
                \nSELECT d.id, d.display_name, d.designation, d.bio, d.specialty_id, s.name AS specialty_name FROM doctor_profiles d JOIN specialties s ON s.tenant_id = d.tenant_id AND s.id = d.specialty_id AND s.status = 'ACTIVE' JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.employee_id AND e.status = 'ACTIVE'
                 WHERE d.tenant_id = :tenantId AND d.public_booking AND (CAST(:s AS bigint) IS NULL OR d.specialty_id = :s) AND (CAST(:d AS bigint) IS NULL OR d.id = :d) ORDER BY s.name, d.display_name""", map("s", l.lng("specialtyId"), "d", l.lng("doctorId")));
        for (Row d : doctors) {
            ScheduleService.Day n = schedules.next(d.lng("id"), staff.today(), true);
            d.put("nextFree", n == null ? null : n.free().getFirst().startsAt());
        }
        Row h = db.require("Hospital", "SELECT t.name, h.waitlist_enabled FROM tenants t JOIN hospital_profiles h ON h.tenant_id = t.id WHERE t.id = :tenantId", map());
        return map("hospital", h.str("name"), "waitlist", h.bool("waitlistEnabled"), "heading", l.str("heading"), "message", l.str("message"), "today", staff.today(), "zone", staff.zone().getId(), "doctors", doctors,
                "types", db.list("SELECT id, name FROM appointment_types WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND public_booking ORDER BY id"));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> times(String slug, long doctorId, LocalDate from) {
        allowed(openLink(slug), doctorId);
        return times(doctorId, from, true);
    }

    /** Two weeks of places, and the next free day if the one asked for is full. */
    @Transactional(readOnly = true)
    public Map<String, Object> times(long doctorId, LocalDate from, boolean visitor) {
        LocalDate today = staff.today(), last = today.plusDays(schedules.window()), a = from == null || from.isBefore(today) ? today : from.isAfter(last) ? last : from, b = a.plusDays(13).isAfter(last) ? last : a.plusDays(13);
        List<ScheduleService.Day> days = schedules.days(doctorId, a, b, visitor);
        ScheduleService.Day next = days.stream().filter(ScheduleService.Day::open).findFirst().orElseGet(() -> b.isBefore(last) ? schedules.next(doctorId, b.plusDays(1), visitor) : null);
        return map("days", days.stream().map(d -> map("date", d.date(), "open", d.open(), "full", d.full(), "closed", visitor && d.closed() != null ? "Not available" : d.closed(), "slots", d.booked() >= d.capacity() ? List.of() : d.free(), "booked", visitor ? null : d.booked(), "capacity", visitor ? null : d.capacity())).toList(), "next", next == null ? null : next.free().getFirst(), "last", last);
    }

    private void allowed(Row link, long doctorId) {
        Row d = schedules.doctor(doctorId);
        if (!d.bool("publicBooking") || (link.lng("doctorId") != null && !link.lng("doctorId").equals(doctorId)) || (link.lng("specialtyId") != null && !link.lng("specialtyId").equals(d.lng("specialtyId")))) throw ApiException.notFound("Doctor");
    }

    public record PublicForm(@NotNull Long doctorId, @NotNull Long typeId, @NotNull Instant startsAt, @NotBlank @Size(max = 160) String fullName, @NotBlank @Pattern(regexp = "[0-9+() -]{7,40}") String phone, @Email @Size(max = 190) String email, @PastOrPresent LocalDate dateOfBirth, @Pattern(regexp = "FEMALE|MALE|OTHER") String sex,
                             boolean returning, @Size(max = 40) String hospitalNumber, @Size(max = 500) String complaint, @Size(max = 200) String website) {}

    @Transactional
    public Map<String, Object> publicBook(String slug, PublicForm f) {
        // A field people cannot see. Only programs fill it in.
        if (ScheduleService.blank(f.website()) != null) throw ApiException.badRequest("FORM", "Please try again.");
        Row l = openLink(slug);
        allowed(l, f.doctorId());
        String digits = f.phone().replaceAll("[^0-9]", "");
        if (db.count("SELECT COUNT(*) FROM appointments WHERE tenant_id = :tenantId AND doctor_id = :d AND appointment_date = :day AND regexp_replace(phone, '[^0-9]', '', 'g') = :ph AND lower(full_name) = lower(:n) AND status IN ('PENDING','CONFIRMED')",
                map("d", f.doctorId(), "day", f.startsAt().atZone(staff.zone()).toLocalDate(), "ph", digits, "n", f.fullName().trim())) > 0) throw ApiException.conflict("ALREADY_BOOKED", "You already have an appointment with this doctor on that day.");
        if (db.count("SELECT COUNT(*) FROM appointments WHERE tenant_id = :tenantId AND regexp_replace(phone, '[^0-9]', '', 'g') = :ph AND status IN ('PENDING','CONFIRMED') AND source = 'PUBLIC' AND starts_at > :now", map("ph", digits, "now", Clock.now())) >= 6) throw ApiException.rule("TOO_MANY", "This phone number already has several appointments. Please call the hospital.");
        long id = take(new Taking(null, f.fullName(), f.phone(), f.email(), f.dateOfBirth(), f.sex(), f.hospitalNumber(), f.returning(), f.complaint(), f.doctorId(), f.typeId(), l.lng("id"), f.startsAt(), "PUBLIC", false, null, null));
        return mine(db.require("Appointment", "SELECT token FROM appointments WHERE tenant_id = :tenantId AND id = :id", map("id", id)).str("token"));
    }

    public record WaitForm(@NotNull Long doctorId, @NotNull Long typeId, @NotNull LocalDate date, @NotBlank @Size(max = 160) String fullName, @NotBlank @Pattern(regexp = "[0-9+() -]{7,40}") String phone, @Email @Size(max = 190) String email) {}

    @Transactional
    public void wait(String slug, WaitForm f) {
        allowed(openLink(slug), f.doctorId());
        if (!db.require("Hospital settings", "SELECT waitlist_enabled FROM hospital_profiles WHERE tenant_id = :tenantId", map()).bool("waitlistEnabled")) throw ApiException.rule("NO_WAITLIST", "This hospital does not keep a waiting list.");
        if (f.date().isBefore(staff.today()) || f.date().isAfter(staff.today().plusDays(schedules.window()))) throw ApiException.rule("DATE", "Choose another day.");
        db.require("Kind of appointment", "SELECT id FROM appointment_types WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE' AND public_booking", map("id", f.typeId()));
        if (db.count("SELECT COUNT(*) FROM appointment_waitlist WHERE tenant_id = :tenantId AND doctor_id = :d AND wanted_date = :w AND phone = :p AND status = 'WAITING'", map("d", f.doctorId(), "w", f.date(), "p", f.phone().trim())) > 0) return;
        Instant now = Clock.now();
        db.insert("appointment_waitlist", map("doctor_id", f.doctorId(), "type_id", f.typeId(), "wanted_date", f.date(), "full_name", f.fullName().trim(), "phone", f.phone().trim(), "email", ScheduleService.blank(f.email()), "created_at", now, "updated_at", now));
    }

    @Transactional(readOnly = true)
    public List<Row> waiting() {
        return db.list("SELECT w.*, d.display_name AS doctor_name, t.name AS type_name FROM appointment_waitlist w JOIN doctor_profiles d ON d.tenant_id = w.tenant_id AND d.id = w.doctor_id JOIN appointment_types t ON t.tenant_id = w.tenant_id AND t.id = w.type_id WHERE w.tenant_id = :tenantId AND w.status IN ('WAITING','CONTACTED') AND w.wanted_date >= :t ORDER BY w.wanted_date, w.id", map("t", staff.today()));
    }

    @Transactional
    public void waiting(long id, String status) {
        db.updateOne("UPDATE appointment_waitlist SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", status, "now", Clock.now(), "id", id), "NOT_FOUND", "It was not found.");
    }

    private void offerWaiting(long doctorId, LocalDate date) {
        long n = db.count("SELECT COUNT(*) FROM appointment_waitlist WHERE tenant_id = :tenantId AND doctor_id = :d AND wanted_date = :w AND status = 'WAITING'", map("d", doctorId, "w", date));
        if (n > 0) notifications.sendToOthers(NotificationEvent.APPOINTMENT_BOOKED, "INFO", "A place is free on " + date, n + " on the waiting list for that day.", "/hospital/appointments?view=WAITING", null);
    }

    // ------------------------------------------------------------------ the patient's own page, by its unguessable address

    private Row byToken(String token) {
        Row a = db.require("Appointment", VIEW + " AND a.token = :t", map("t", token));
        // An old link follows the appointment to its new time.
        for (int n = 0; n < 50 && a.lng("movedToId") != null; n++) a = db.require("Appointment", VIEW + " AND a.id = :id", map("id", a.lng("movedToId")));
        return a;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> mine(String token) {
        Row a = byToken(token);
        return map("hospital", db.require("Hospital", "SELECT name FROM tenants WHERE id = :tenantId", map()).str("name"), "token", a.str("token"), "bookingRef", a.str("bookingRef"), "status", a.str("status"), "startsAt", a.instant("startsAt"), "endsAt", a.instant("endsAt"), "doctorId", a.lng("doctorId"), "doctorName", a.str("doctorName"), "designation", a.str("designation"),
                "specialtyName", a.str("specialtyName"), "typeName", a.str("typeName"), "firstName", a.str("fullName").split(" ")[0], "zone", staff.zone().getId(), "canChange", OPEN.contains(a.str("status")) || "CANCELLED".equals(a.str("status")), "reason", "NEEDS_NEW_TIME".equals(a.str("status")) ? "The doctor is no longer available at that time." : null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> myTimes(String token, LocalDate from) {
        return times(byToken(token).lng("doctorId"), from, true);
    }

    @Transactional
    public Map<String, Object> choose(String token, Instant startsAt) {
        Row a = byToken(token);
        long id;
        if ("CANCELLED".equals(a.str("status"))) {
            db.require("Appointment", "SELECT id FROM appointments WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", a.lng("id")));
            if (db.count("SELECT COUNT(*) FROM appointments WHERE tenant_id = :tenantId AND moved_from_id = :id", map("id", a.lng("id"))) > 0) throw ApiException.conflict("ALREADY_BOOKED", "You already chose a new time. Open the link again.");
            id = take(new Taking(a.lng("patientId"), a.str("fullName"), a.str("phone"), a.str("email"), a.date("dateOfBirth"), a.str("sex"), a.str("claimedMrn"), a.bool("returningPatient"), a.str("complaint"), a.lng("doctorId"), a.lng("typeId"), a.lng("linkId"), startsAt, "PUBLIC", false, null, a.lng("id")));
        } else id = shift(a.lng("id"), startsAt, null, "Chosen by the patient", null, "PUBLIC");
        return mine(db.require("Appointment", "SELECT token FROM appointments WHERE tenant_id = :tenantId AND id = :id", map("id", id)).str("token"));
    }

    @Transactional
    public Map<String, Object> cancel(String token) {
        Row a = db.require("Appointment", "SELECT * FROM appointments WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", byToken(token).lng("id")));
        if (!OPEN.contains(a.str("status"))) throw ApiException.rule("APPOINTMENT_CLOSED", "This appointment can no longer be cancelled here.");
        status(a, "CANCELLED", "Cancelled by the patient");
        notifications.sendToOthers(NotificationEvent.APPOINTMENT_BOOKED, "INFO", "A patient cancelled", a.str("bookingRef") + " on " + a.date("appointmentDate") + ".", "/hospital/appointments?date=" + a.date("appointmentDate"), a.lng("branchId"));
        offerWaiting(a.lng("doctorId"), a.date("appointmentDate"));
        return mine(token);
    }

    // ------------------------------------------------------------------ reminders

    /** Run once a day: one email the day before, to those who gave an address. */
    @Transactional
    public int remind() {
        List<Row> due = db.list("""
                \nSELECT a.id, a.starts_at, d.display_name FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id JOIN tenants t ON t.id = a.tenant_id
                 WHERE a.tenant_id = :tenantId AND NOT t.is_demo AND a.status = 'CONFIRMED' AND a.reminded_at IS NULL AND a.email IS NOT NULL AND a.appointment_date BETWEEN CAST(:t AS date) AND CAST(:t AS date) + 1 AND a.starts_at > :now FOR UPDATE OF a""", map("t", staff.today(), "now", Clock.now()));
        for (Row a : due) {
            db.update("UPDATE appointments SET reminded_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", a.lng("id")));
            write(a.lng("id"), "Your appointment is coming up", "This is a reminder of your appointment with " + a.str("displayName") + " on " + a.instant("startsAt").atZone(staff.zone()).format(WHEN) + ".", "See your appointment");
        }
        return due.size();
    }
}
