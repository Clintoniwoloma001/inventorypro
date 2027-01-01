package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.booking.BookingService;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A patient's way through the hospital: front desk, vitals, doctor, tests, and home or a bed. */
@Service
@RequiredArgsConstructor
public class VisitService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final ChartService chart;
    private final MedicationService medicines;
    private final LabService lab;
    private final OrderService orders;
    private final BookingService bookings;
    private final NotificationService notifications;
    private final AuditService audit;

    // ------------------------------------------------------------------ who is here

    /** Everybody in the hospital now, or everybody ever, each with one category. No clinical details. */
    @Transactional(readOnly = true)
    public Map<String, Object> board(String category, String q, Long wardId, Long departmentId, Long clinicianId, boolean referred, boolean mine) {
        String base = "SELECT p.id, p.patient_no, p.full_name, p.sex, p.date_of_birth, p.phone, adm.ward_id, COALESCE(adm.clinician_id, enc.clinician_id) AS clinician_id, enc.department_id, enc.triage, enc.stage_at, enc.arrived_at, enc.kind AS visit_kind, thr.status AS procedure_status, " + NOW_ALL + " FROM patients p" + Clinic.NOW + " WHERE p.tenant_id = :tenantId AND p.status = 'ACTIVE'";
        Map<String, Object> p = map("c", Clinic.text(category), "like", Clinic.text(q) == null ? null : "%" + q.trim() + "%", "w", wardId, "d", departmentId, "e", clinicianId, "r", referred);
        clinic.reader(p);
        String own = mine ? " AND " + Clinic.BASIS + " IN ('ASSIGNED','THEIR_PATIENT','APPOINTMENT','REGISTERED','WARD','THEATRE')" : clinic.only();
        List<Row> counts = db.list("SELECT z.category, COUNT(*) AS n, COUNT(*) FILTER (WHERE z.referred_from IS NOT NULL) AS referred FROM (" + base + " AND (adm.id IS NOT NULL OR enc.id IS NOT NULL OR thr.id IS NOT NULL)" + own + ") z GROUP BY z.category", p);
        List<Row> rows = db.list("SELECT z.*, c.full_name AS clinician_name, d.name AS department_name FROM (" + base + """
                 \nAND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR p.phone ILIKE :like)""" + own + """
                 ) z LEFT JOIN employees c ON c.tenant_id = :tenantId AND c.id = z.clinician_id LEFT JOIN departments d ON d.tenant_id = :tenantId AND d.id = z.department_id
                 WHERE CASE WHEN CAST(:c AS text) IS NULL THEN (z.category <> 'NOT_HERE' OR CAST(:like AS text) IS NOT NULL) WHEN :c = 'ALL' THEN TRUE ELSE z.category = :c END AND (NOT :r OR z.referred_from IS NOT NULL) AND (CAST(:w AS bigint) IS NULL OR z.ward_id = :w)
                   AND (CAST(:d AS bigint) IS NULL OR z.department_id = :d) AND (CAST(:e AS bigint) IS NULL OR z.clinician_id = :e)
                 ORDER BY CASE z.category WHEN 'EMERGENCY' THEN 0 WHEN 'IN_THEATRE' THEN 1 WHEN 'POST_THEATRE' THEN 2 WHEN 'INPATIENT' THEN 3 WHEN 'OUTPATIENT' THEN 4 ELSE 5 END, z.full_name LIMIT 300""", p);
        return map("counts", counts, "patients", rows);
    }

    private static final String NOW_ALL = Clinic.NOW_COLUMNS.replace(", adm.reason AS admission_reason", "");

    private static final String QUEUE = """
            \nSELECT e.id, e.encounter_no, e.kind, e.arrival, e.referred_from, e.referral_reason, e.triage, e.complaint, e.status, e.stage, e.stage_at, e.arrived_at, e.started_at, e.clinician_id, e.department_id, e.appointment_id, p.id AS patient_id, p.patient_no, p.full_name AS patient_name, p.sex, p.date_of_birth, p.phone,
                   c.full_name AS clinician_name, d.name AS department_name, a.starts_at AS appointment_at, (SELECT COUNT(DISTINCT o.set_no) FROM observations o WHERE o.tenant_id = e.tenant_id AND o.encounter_id = e.id) AS vitals_taken,
                   (SELECT COUNT(*) FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id WHERE i.tenant_id = e.tenant_id AND o.encounter_id = e.id AND i.status NOT IN ('RELEASED','CANCELLED')) AS tests_waiting
              FROM encounters e JOIN patients p ON p.tenant_id = e.tenant_id AND p.id = e.patient_id LEFT JOIN employees c ON c.tenant_id = e.tenant_id AND c.id = e.clinician_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
              LEFT JOIN appointments a ON a.tenant_id = e.tenant_id AND a.id = e.appointment_id WHERE e.tenant_id = :tenantId""";

    /** Emergencies first, then the most urgent, then whoever has waited longest. {@code mine}: for me, or for any doctor. */
    @Transactional(readOnly = true)
    public List<Row> queue(String stage, boolean mine) {
        return db.list(QUEUE + """
                 \nAND e.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED') AND (CAST(:s AS text) IS NULL OR e.stage = :s OR (:s = 'DOCTOR' AND e.stage = 'WITH_DOCTOR')) AND (NOT :mine OR e.clinician_id = :me OR (e.clinician_id IS NULL AND e.stage <> 'WITH_DOCTOR'))""" + BranchScope.clause("e.branch_id") + """
                 \nORDER BY CASE e.stage WHEN 'WITH_DOCTOR' THEN 0 ELSE 1 END, CASE e.triage WHEN 'RED' THEN 0 WHEN 'ORANGE' THEN 1 WHEN 'YELLOW' THEN 2 ELSE 3 END, CASE WHEN e.arrival = 'EMERGENCY' THEN 0 ELSE 1 END, e.status = 'AWAITING_REVIEW' DESC, e.stage_at, e.id LIMIT 200""",
                BranchScope.params(map("s", Clinic.text(stage), "mine", mine || (clinic.limited() && Principals.can("clinical.consult")), "me", Objects.requireNonNullElse(clinic.employee(), 0L))));
    }

    // ------------------------------------------------------------------ front desk

    public record VisitForm(@NotNull Long patientId, @Pattern(regexp = "OUTPATIENT|EMERGENCY|INPATIENT_REVIEW|SPECIALIST|FOLLOW_UP|PROCEDURE|TELECONSULTATION") String kind, @Pattern(regexp = "WALK_IN|APPOINTMENT|REFERRED|EMERGENCY|INPATIENT") String arrival, @Size(max = 200) String referredFrom, @Size(max = 500) String referralReason,
                            @Pattern(regexp = "RED|ORANGE|YELLOW|GREEN") String triage, @Size(max = 1000) String complaint, Long departmentId, Long clinicianId, Long appointmentId, @Pattern(regexp = "VITALS|DOCTOR") String sendTo) {}

    @Transactional
    public Row create(VisitForm f) {
        Row p = clinic.active(f.patientId());
        // Two visits open at once would split one consultation over two records.
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if (db.count("SELECT COUNT(*) FROM encounters WHERE tenant_id = :tenantId AND patient_id = :p AND status NOT IN ('COMPLETED','CANCELLED','SCHEDULED')", map("p", f.patientId())) > 0) throw ApiException.conflict("ALREADY_HERE", p.str("fullName") + " is already in the queue.");
        Row appt = null;
        if (f.appointmentId() != null) {
            appt = db.require("Appointment", "SELECT a.*, d.employee_id, t.encounter_kind FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id JOIN appointment_types t ON t.tenant_id = a.tenant_id AND t.id = a.type_id WHERE a.tenant_id = :tenantId AND a.id = :id FOR UPDATE OF a", map("id", f.appointmentId()));
            if (!List.of("PENDING", "CONFIRMED", "NEEDS_NEW_TIME").contains(appt.str("status"))) throw ApiException.rule("APPOINTMENT_CLOSED", "This appointment has already been used or cancelled.");
            if (appt.lng("patientId") != null && !appt.lng("patientId").equals(f.patientId())) throw ApiException.rule("WRONG_PATIENT", "This appointment belongs to another patient.");
        }
        Long doctor = f.clinicianId() != null ? f.clinicianId() : appt == null ? null : appt.lng("employeeId");
        Row d = doctor == null ? null : clinic.person(doctor);
        String arrival = f.arrival() != null ? f.arrival() : appt != null ? "APPOINTMENT" : "WALK_IN";
        if (p.lng("admissionId") != null) arrival = "INPATIENT";
        if ("REFERRED".equals(arrival) && Clinic.text(f.referredFrom()) == null) throw ApiException.rule("REFERRED_FROM", "Enter the clinic or hospital that referred the patient.");
        String kind = f.kind() != null ? f.kind() : "INPATIENT".equals(arrival) ? "INPATIENT_REVIEW" : "EMERGENCY".equals(arrival) ? "EMERGENCY" : appt != null ? appt.str("encounterKind") : "OUTPATIENT";
        String stage = f.sendTo() == null ? "VITALS" : f.sendTo(), no = numbers.next(DocType.ENCOUNTER);
        Instant now = Clock.now();
        long id = db.insertDoc("encounters", map("encounter_no", no, "patient_id", f.patientId(), "kind", kind, "department_id", f.departmentId() != null ? f.departmentId() : d == null ? null : d.lng("departmentId"), "clinician_id", doctor, "branch_id", branch(), "arrival", arrival, "referred_from", Clinic.text(f.referredFrom()),
                "referral_reason", Clinic.text(f.referralReason()), "triage", f.triage(), "complaint", Clinic.text(f.complaint()) != null ? f.complaint().trim() : appt == null ? null : appt.str("complaint"), "admission_id", p.lng("admissionId"), "appointment_id", f.appointmentId(), "status", "ARRIVED", "stage", stage, "stage_at", now, "arrived_at", now));
        if (appt != null) db.update("UPDATE appointments SET status = 'ARRIVED', patient_id = :p, encounter_id = :e, arrived_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", f.patientId(), "e", id, "now", now, "id", f.appointmentId()));
        if (Clinic.text(f.complaint()) != null && f.complaint().trim().length() <= 80) medicines.remember("COMPLAINT", f.complaint(), null);
        clinic.event("VISIT", id, "ARRIVED", null, stage, null);
        audit.record("PATIENT_ARRIVED", "VISIT", id, staff.actor() + " checked in " + p.str("patientNo") + ". " + no, branch(), null);
        if ("EMERGENCY".equals(arrival) || "RED".equals(f.triage())) notifications.sendToOthers(NotificationEvent.PATIENT_ESCALATION, "CRITICAL", "An emergency patient has arrived", no + (f.triage() == null ? "" : ", triage " + f.triage().toLowerCase()) + ".", "/hospital/clinical/queue", branch());
        return visit(id);
    }

    private long branch() {
        return staff.me().filter(e -> e.lng("branchId") != null).map(e -> e.lng("branchId")).orElseGet(settings::defaultBranchId);
    }

    private Row visit(long id) {
        return db.require("Visit", QUEUE + " AND e.id = :id", map("id", id));
    }

    private Row open(long id) {
        Row e = db.require("Visit", "SELECT * FROM encounters WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (List.of("COMPLETED", "CANCELLED").contains(e.str("status"))) throw ApiException.rule("VISIT_CLOSED", "This visit is finished.");
        return e;
    }

    /** Passes the patient on. The person at each step decides who is next. */
    @Transactional
    public Row send(long id, String stage, Long clinicianId, String triage) {
        Row e = open(id);
        Long doctor = clinicianId == null ? e.lng("clinicianId") : (Long) clinic.person(clinicianId).lng("id");
        db.update("UPDATE encounters SET stage = :s, stage_at = :now, clinician_id = :c, triage = COALESCE(:t, triage), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", stage, "now", Clock.now(), "c", doctor, "t", triage, "id", id));
        clinic.event("VISIT", id, "SENT_ON", e.str("stage"), stage, null);
        if ("DOCTOR".equals(stage) && doctor != null) {
            Long user = clinic.person(doctor).lng("userId");
            if (user != null && !Objects.equals(user, Principals.userIdOrNull())) notifications.sendTo(List.of(user), NotificationEvent.APPOINTMENT_MINE, "INFO", "A patient is waiting for you", e.str("encounterNo") + ".", "/hospital/clinical/visit/" + id, null);
        }
        return visit(id);
    }

    @Transactional
    public void cancel(long id, String reason) {
        Row e = open(id);
        if (reason == null || reason.trim().length() < 3) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        if (db.count("SELECT (SELECT COUNT(*) FROM clinical_notes WHERE tenant_id = :tenantId AND encounter_id = :e) + (SELECT COUNT(*) FROM clinical_orders WHERE tenant_id = :tenantId AND encounter_id = :e)", map("e", id)) > 0) throw ApiException.rule("ALREADY_SEEN", "The patient has been seen. The doctor finishes this visit.");
        db.update("UPDATE encounters SET status = 'CANCELLED', stage = 'DONE', stage_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        clinic.event("VISIT", id, "CANCELLED", e.str("status"), "CANCELLED", reason.trim());
    }

    // ------------------------------------------------------------------ the doctor's page

    /** The patient sent in: complaint, vitals, allergies, medicines and the last visits in full, on one page. */
    @Transactional
    public Row open(long id, int visits) {
        Row e = visit(id);
        clinic.chart(e.lng("patientId"));
        Row d = db.require("Visit", "SELECT draft, draft_at, disposition, follow_up, follow_up_on, completed_at, admission_id FROM encounters WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        e.putAll(d);
        List<Row> self = new ArrayList<>(List.of(new Row().with("id", id)));
        chart.fill(self);
        return e.with("patient", chart.summary(e.lng("patientId"), id)).with("now", self.getFirst()).with("lastVisits", chart.visits(e.lng("patientId"), id, visits)).with("history", clinic.events("VISIT", id));
    }

    @Transactional
    public Row start(long id) {
        Row e = open(id);
        clinic.chart(e.lng("patientId"));
        Long me = clinic.employee();
        if ("WITH_DOCTOR".equals(e.str("stage")) && e.lng("clinicianId") != null && !e.lng("clinicianId").equals(me)) throw ApiException.conflict("WITH_ANOTHER_DOCTOR", clinic.person(e.lng("clinicianId")).str("fullName") + " is already seeing this patient.");
        db.update("UPDATE encounters SET stage = 'WITH_DOCTOR', stage_at = :now, status = 'IN_PROGRESS', started_at = COALESCE(started_at, :now), clinician_id = COALESCE(:me, clinician_id), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "me", me, "id", id));
        if (e.lng("appointmentId") != null) db.update("UPDATE appointments SET status = 'IN_PROGRESS', updated_at = :now WHERE tenant_id = :tenantId AND id = :a AND status = 'ARRIVED'", map("now", Clock.now(), "a", e.lng("appointmentId")));
        if (!"WITH_DOCTOR".equals(e.str("stage"))) clinic.event("VISIT", id, "STARTED", e.str("stage"), "WITH_DOCTOR", null);
        return open(id, 5);
    }

    /** One doctor writes a consultation. Another takes it over by starting it, which is recorded. */
    private void seeing(Row e) {
        Long me = clinic.employee();
        if (me != null && e.lng("clinicianId") != null && !me.equals(e.lng("clinicianId"))) throw ApiException.forbidden("WITH_ANOTHER_DOCTOR", clinic.person(e.lng("clinicianId")).str("fullName") + " is seeing this patient.");
    }

    /** Saved while the doctor types, so nothing is lost if the page closes. */
    @Transactional
    public Instant draft(long id, Map<String, Object> draft) {
        Row e = open(id);
        clinic.chart(e.lng("patientId"));
        seeing(e);
        String json = SqlRows.json(draft).toString();
        if (json.length() > 200_000) throw ApiException.rule("TOO_LONG", "The draft is too long.");
        Instant now = Clock.now();
        db.update("UPDATE encounters SET draft = :d, draft_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("d", SqlRows.json(draft), "now", now, "id", id));
        return now;
    }

    public record AdmitForm(@NotNull Long wardId, Long bedId, @Size(max = 1000) String reason) {}

    public record FinishForm(Map<@Size(max = 40) String, @Size(max = 8000) String> note, Long templateId, @Size(max = 20) List<ChartService.@Valid DiagnosisForm> diagnoses, LabService.@Valid LabOrderForm tests, @Size(max = 20) List<OrderService.@Valid OrderForm> orders, @Size(max = 30) List<MedicationService.@Valid LineForm> medicines,
                             Long pharmacyId, @Pattern(regexp = "ROUTINE|URGENT|STAT") String prescriptionPriority, @NotNull @Pattern(regexp = "OUTPATIENT|ADMIT|REFER") String disposition, @Valid AdmitForm admit, @Size(max = 200) String referTo, @Size(max = 1000) String followUp, LocalDate followUpOn, boolean waitForResults) {}

    /** "Finish with patient": everything the doctor decided is signed and sent in one step, or not at all. */
    @Transactional
    public Map<String, Object> finish(long id, FinishForm f) {
        Row e = open(id);
        long patient = e.lng("patientId");
        clinic.chart(patient);
        seeing(e);
        if (!List.of("WITH_DOCTOR", "TESTS").contains(e.str("stage"))) throw ApiException.rule("NOT_STARTED", "Start seeing the patient first.");
        if (f.followUpOn() != null && f.followUpOn().isBefore(staff.today())) throw ApiException.rule("FOLLOW_UP", "The next visit cannot be in the past.");
        boolean blank = f.note() == null || f.note().values().stream().allMatch(v -> v == null || v.isBlank());
        if (blank && db.count("SELECT COUNT(*) FROM clinical_notes WHERE tenant_id = :tenantId AND encounter_id = :e AND kind IN ('CONSULTATION','PROGRESS')", map("e", id)) == 0) throw ApiException.rule("EMPTY_NOTE", "Write the history or findings before finishing.");
        Map<String, Object> out = map("visitId", id);
        // The admission comes first, so that medicines prescribed with it are the ward's to give.
        Long admission = null;
        if ("ADMIT".equals(f.disposition())) {
            if (f.admit() == null) throw ApiException.rule("WARD", "Choose the ward.");
            if (clinic.patient(patient).lng("admissionId") == null) {
                DocRef a = admit(new AdmissionForm(patient, id, f.admit().wardId(), f.admit().bedId(), e.lng("clinicianId"), null, null, Clinic.text(f.admit().reason()) != null ? f.admit().reason() : Objects.requireNonNullElse(e.str("complaint"), "Admitted from consultation")));
                out.put("admission", a);
            }
            admission = clinic.patient(patient).lng("admissionId");
        }
        if (!blank) out.put("noteId", chart.sign(new ChartService.NoteForm(patient, id, null, f.templateId(), "CONSULTATION", null, f.note())));
        for (ChartService.DiagnosisForm d : ChartService.orEmpty(f.diagnoses())) chart.diagnose(patient, id, d);
        if (f.tests() != null && f.tests().tests() != null && !f.tests().tests().isEmpty()) out.put("tests", lab.order(patient, id, f.tests()));
        List<DocRef> placed = new ArrayList<>();
        for (OrderService.OrderForm o : ChartService.orEmpty(f.orders())) placed.add(orders.place(patient, id, o));
        if ("REFER".equals(f.disposition())) {
            if (Clinic.text(f.referTo()) == null) throw ApiException.rule("REFER_TO", "Enter where the patient is being referred.");
            placed.add(orders.place(patient, id, new OrderService.OrderForm("REFERRAL", f.referTo().trim(), "ROUTINE", null, null, f.followUp())));
        }
        out.put("orders", placed);
        if (f.medicines() != null && !f.medicines().isEmpty()) {
            if (!Principals.can("clinical.prescribe")) throw ApiException.forbidden("NOT_PERMITTED", "Your role does not prescribe medicines.");
            out.put("prescription", medicines.prescribe(new MedicationService.PrescriptionForm(patient, id, f.pharmacyId(), f.prescriptionPriority(), null, f.medicines()), admission));
        }
        boolean waiting = f.waitForResults() && !"ADMIT".equals(f.disposition()) && db.count("SELECT COUNT(*) FROM clinical_orders WHERE tenant_id = :tenantId AND encounter_id = :e AND kind IN ('LAB','IMAGING') AND status IN ('PENDING','ACCEPTED','IN_PROGRESS')", map("e", id)) > 0;
        Row next = null;
        if (f.followUpOn() != null && !waiting) {
            next = bookings.followUp(patient, e.lng("clinicianId"), f.followUpOn(), Clinic.text(f.followUp()));
            out.put("nextAppointment", next);
        }
        Instant now = Clock.now();
        db.update("""
                \nUPDATE encounters SET status = :s, stage = :g, stage_at = :now, draft = NULL, draft_at = NULL, disposition = :d, follow_up = :f, follow_up_on = :on, admission_id = COALESCE(admission_id, :a), completed_at = :done, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""",
                map("s", waiting ? "AWAITING_INVESTIGATION" : "COMPLETED", "g", waiting ? "TESTS" : "DONE", "now", now, "d", f.disposition(), "f", Clinic.text(f.followUp()), "on", f.followUpOn(), "a", admission, "done", waiting ? null : now, "id", id));
        if (!waiting && e.lng("appointmentId") != null) db.update("UPDATE appointments SET status = 'COMPLETED', updated_at = :now WHERE tenant_id = :tenantId AND id = :a", map("now", now, "a", e.lng("appointmentId")));
        // Results the doctor had in front of them on this visit have been read.
        db.update("UPDATE clinical_orders SET status = 'COMPLETED', reviewed_at = :now, reviewed_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND encounter_id = :e AND status = 'RESULT_AVAILABLE'", map("now", now, "by", staff.actor(), "e", id));
        clinic.event("VISIT", id, waiting ? "WAITING_FOR_RESULTS" : "FINISHED", e.str("status"), waiting ? "AWAITING_INVESTIGATION" : "COMPLETED", null);
        audit.record("VISIT_FINISHED", "VISIT", id, staff.actor() + (waiting ? " sent the patient of " : " finished ") + e.str("encounterNo") + (waiting ? " for tests" : ""), e.lng("branchId"), null);
        out.put("waiting", waiting);
        return out;
    }

    // ------------------------------------------------------------------ admission

    public record AdmissionForm(@NotNull Long patientId, Long encounterId, @NotNull Long wardId, Long bedId, Long clinicianId, @Pattern(regexp = "OUTPATIENT|EMERGENCY|REFERRED|THEATRE|DIRECT") String source, @Size(max = 200) String referredFrom, @NotBlank @Size(max = 1000) String reason) {}

    @Transactional
    public DocRef admit(AdmissionForm f) {
        Row p = clinic.active(f.patientId());
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if (p.lng("admissionId") != null) throw ApiException.conflict("ALREADY_ADMITTED", p.str("fullName") + " is already on admission.");
        Long visit = f.encounterId() != null ? f.encounterId() : p.lng("encounterId");
        Row e = visit == null ? null : db.require("Visit", "SELECT arrival, referred_from, clinician_id, patient_id FROM encounters WHERE tenant_id = :tenantId AND id = :id", map("id", visit));
        if (e != null && !e.lng("patientId").equals(f.patientId())) throw ApiException.rule("WRONG_PATIENT", "That visit belongs to another patient.");
        String from = Clinic.text(f.referredFrom()) != null ? f.referredFrom().trim() : e == null ? null : e.str("referredFrom");
        String source = f.source() != null ? f.source() : "IN_THEATRE".equals(p.str("category")) ? "THEATRE" : e == null ? "DIRECT" : switch (e.str("arrival")) {
            case "EMERGENCY" -> "EMERGENCY";
            case "REFERRED" -> "REFERRED";
            default -> "OUTPATIENT";
        };
        if ("REFERRED".equals(source) && from == null) throw ApiException.rule("REFERRED_FROM", "Enter the clinic or hospital that referred the patient.");
        Row ward = bed(f.wardId(), f.bedId());
        Long doctor = f.clinicianId() != null ? f.clinicianId() : e == null ? null : e.lng("clinicianId");
        String no = numbers.next(DocType.ADMISSION);
        long id = db.insertDoc("admissions", map("admission_no", no, "patient_id", f.patientId(), "encounter_id", visit, "ward_id", f.wardId(), "bed_id", f.bedId(), "clinician_id", doctor, "branch_id", branch(), "source", source, "referred_from", from, "reason", f.reason().trim(), "status", "ADMITTED", "admitted_at", Clock.now()));
        db.insert("admission_moves", map("admission_id", id, "to_ward_id", f.wardId(), "to_bed_id", f.bedId(), "moved_by", Principals.userIdOrNull(), "moved_by_name", staff.actor(), "created_at", Clock.now()));
        db.update("UPDATE procedures SET admission_id = :a, updated_at = :now WHERE tenant_id = :tenantId AND patient_id = :p AND admission_id IS NULL AND status IN ('SCHEDULED','IN_THEATRE','RECOVERY')", map("a", id, "now", Clock.now(), "p", f.patientId()));
        clinic.event("ADMISSION", id, "ADMITTED", null, "ADMITTED", ward.str("name"));
        audit.record("ADMITTED", "ADMISSION", id, staff.actor() + " admitted " + p.str("patientNo") + " to " + ward.str("name") + ". " + no, branch(), null);
        notifications.sendTo(clinic.wardNurses(f.wardId()), NotificationEvent.HANDOVER_WAITING, "INFO", "A patient is being admitted to " + ward.str("name"), no + ".", "/hospital/clinical/ward", null);
        return new DocRef(id, no);
    }

    private Row bed(long wardId, Long bedId) {
        Row w = db.require("Ward", "SELECT id, name, kind FROM wards WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", wardId));
        if ("THEATRE".equals(w.str("kind"))) throw ApiException.rule("THEATRE", "Patients are admitted to a ward, not to the theatre.");
        if (bedId != null) {
            db.require("Bed", "SELECT id FROM beds WHERE tenant_id = :tenantId AND id = :b AND ward_id = :w AND status = 'ACTIVE' FOR UPDATE", map("b", bedId, "w", wardId));
            if (db.count("SELECT COUNT(*) FROM admissions WHERE tenant_id = :tenantId AND bed_id = :b AND status = 'ADMITTED'", map("b", bedId)) > 0) throw ApiException.conflict("BED_TAKEN", "Somebody is already in that bed.");
        }
        return w;
    }

    private Row stay(long id) {
        Row a = db.require("Admission", "SELECT * FROM admissions WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"ADMITTED".equals(a.str("status"))) throw ApiException.rule("DISCHARGED", "The patient has already been discharged.");
        return a;
    }

    @Transactional
    public void move(long id, long wardId, Long bedId, String reason) {
        Row a = stay(id);
        if (a.lng("wardId") == wardId && Objects.equals(a.lng("bedId"), bedId)) return;
        Row w = bed(wardId, bedId);
        db.update("UPDATE admissions SET ward_id = :w, bed_id = :b, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("w", wardId, "b", bedId, "now", Clock.now(), "id", id));
        db.insert("admission_moves", map("admission_id", id, "from_ward_id", a.lng("wardId"), "to_ward_id", wardId, "to_bed_id", bedId, "reason", Clinic.text(reason), "moved_by", Principals.userIdOrNull(), "moved_by_name", staff.actor(), "created_at", Clock.now()));
        clinic.event("ADMISSION", id, "MOVED", null, null, "To " + w.str("name"));
        if (a.lng("wardId") != wardId) notifications.sendTo(clinic.wardNurses(wardId), NotificationEvent.HANDOVER_WAITING, "INFO", "A patient is being moved to " + w.str("name"), a.str("admissionNo") + ".", "/hospital/clinical/ward", null);
    }

    public record DischargeForm(@NotNull @Pattern(regexp = "HOME|REFERRED_OUT|AGAINST_ADVICE|DIED|ABSCONDED") String outcome, Map<@Size(max = 40) String, @Size(max = 8000) String> summary, Long templateId, LocalDate followUpOn, @Size(max = 1000) String followUp) {}

    /** Closes the stay. Medicine still on the ward for the patient is listed, so it is returned rather than lost. */
    @Transactional
    public Map<String, Object> discharge(long id, DischargeForm f) {
        Row a = stay(id);
        long patient = a.lng("patientId");
        clinic.chart(patient);
        if (f.summary() == null || f.summary().values().stream().allMatch(v -> v == null || v.isBlank())) throw ApiException.rule("EMPTY_NOTE", "Write the discharge summary.");
        long note = chart.sign(new ChartService.NoteForm(patient, a.lng("encounterId"), null, f.templateId(), "DISCHARGE", null, f.summary()));
        Instant now = Clock.now();
        db.update("UPDATE admissions SET status = 'DISCHARGED', discharged_at = :now, outcome = :o, discharge_note_id = :n, discharged_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", now, "o", f.outcome(), "n", note, "by", staff.actor(), "id", id));
        db.update("UPDATE medication_doses d SET status = 'CANCELLED', updated_at = :now WHERE d.tenant_id = :tenantId AND d.patient_id = :p AND d.status = 'DUE' AND d.due_at > :now AND EXISTS (SELECT 1 FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = d.tenant_id AND l.id = d.line_id AND o.admission_id = :a)", map("now", now, "p", patient, "a", id));
        if ("DIED".equals(f.outcome())) db.update("UPDATE patients SET status = 'DECEASED', updated_at = :now WHERE tenant_id = :tenantId AND id = :p", map("now", now, "p", patient));
        clinic.event("ADMISSION", id, "DISCHARGED", "ADMITTED", "DISCHARGED", f.outcome());
        audit.record("DISCHARGED", "ADMISSION", id, staff.actor() + " discharged " + a.str("admissionNo") + " (" + f.outcome().toLowerCase().replace('_', ' ') + ")", a.lng("branchId"), null);
        Row next = f.followUpOn() == null || !"HOME".equals(f.outcome()) ? null : bookings.followUp(patient, a.lng("clinicianId"), f.followUpOn(), f.followUp());
        return map("noteId", note, "nextAppointment", next, "unused", medicines.unused(id));
    }

    // ------------------------------------------------------------------ wards

    @Transactional(readOnly = true)
    public List<Row> wards(boolean mine) {
        List<Row> out = db.list("""
                \nSELECT w.*, d.name AS department_name, s.name AS store_name, (SELECT COUNT(*) FROM admissions a WHERE a.tenant_id = w.tenant_id AND a.ward_id = w.id AND a.status = 'ADMITTED') AS patients FROM wards w LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id LEFT JOIN warehouses s ON s.tenant_id = w.tenant_id AND s.id = w.warehouse_id
                 WHERE w.tenant_id = :tenantId AND (NOT :mine OR (w.status = 'ACTIVE' AND (w.department_id = (SELECT e.department_id FROM employees e WHERE e.tenant_id = w.tenant_id AND e.id = :me) OR EXISTS (SELECT 1 FROM ward_assignments x WHERE x.tenant_id = w.tenant_id AND x.ward_id = w.id AND x.employee_id = :me AND x.from_date <= :t AND (x.to_date IS NULL OR x.to_date >= :t)))))
                 ORDER BY w.status, w.kind = 'THEATRE', w.name""", map("mine", mine, "me", Objects.requireNonNullElse(clinic.employee(), 0L), "t", staff.today()));
        List<Row> beds = db.list("SELECT b.id, b.ward_id, b.label, b.status, a.id AS admission_id FROM beds b LEFT JOIN admissions a ON a.tenant_id = b.tenant_id AND a.bed_id = b.id AND a.status = 'ADMITTED' WHERE b.tenant_id = :tenantId ORDER BY LENGTH(b.label), b.label");
        List<Row> people = db.list("SELECT x.id, x.ward_id, x.employee_id, e.full_name, e.job_title, x.from_date, x.to_date FROM ward_assignments x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND (x.to_date IS NULL OR x.to_date >= :t) ORDER BY e.full_name", map("t", staff.today()));
        for (Row w : out) w.with("beds", beds.stream().filter(b -> b.lng("wardId").equals(w.lng("id"))).toList()).with("staff", people.stream().filter(b -> b.lng("wardId").equals(w.lng("id"))).toList());
        return out;
    }

    public record WardForm(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "WARD|ICU|MATERNITY|EMERGENCY|THEATRE") String kind, Long departmentId, Long warehouseId, @Pattern(regexp = "ACTIVE|INACTIVE") String status, @Size(max = 200) List<@NotBlank @Size(max = 30) String> beds) {}

    @Transactional
    public long ward(Long id, WardForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "kind", f.kind(), "department_id", f.departmentId(), "warehouse_id", f.warehouseId(), "status", f.status() == null ? "ACTIVE" : f.status());
        if (id != null && "INACTIVE".equals(f.status()) && db.count("SELECT COUNT(*) FROM admissions WHERE tenant_id = :tenantId AND ward_id = :w AND status = 'ADMITTED'", map("w", id)) > 0) throw ApiException.rule("WARD_IN_USE", "There are still patients in this ward.");
        try {
            if (id == null) id = db.insertDoc("wards", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("UPDATE wards SET name = :name, kind = :kind, department_id = :department_id, warehouse_id = :warehouse_id, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "Ward was not found.");
            }
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a ward with that name.");
        }
        if (f.beds() != null) {
            Instant now = Clock.now();
            List<String> labels = f.beds().stream().map(String::trim).distinct().toList();
            if (db.count("SELECT COUNT(*) FROM beds b JOIN admissions a ON a.tenant_id = b.tenant_id AND a.bed_id = b.id AND a.status = 'ADMITTED' WHERE b.tenant_id = :tenantId AND b.ward_id = :w AND b.label NOT IN (:l)", map("w", id, "l", labels.isEmpty() ? List.of("") : labels)) > 0) throw ApiException.rule("BED_IN_USE", "A bed you removed has a patient in it.");
            db.update("UPDATE beds SET status = 'INACTIVE', updated_at = :now WHERE tenant_id = :tenantId AND ward_id = :w AND label NOT IN (:l)", map("now", now, "w", id, "l", labels.isEmpty() ? List.of("") : labels));
            for (String l : labels) db.update("INSERT INTO beds (tenant_id, ward_id, label, created_at, updated_at) VALUES (:tenantId, :w, :l, :now, :now) ON CONFLICT (tenant_id, ward_id, label) DO UPDATE SET status = 'ACTIVE', updated_at = :now", map("w", id, "l", l, "now", now));
        }
        audit.record("WARD_SAVED", "WARD", id, "Saved the ward " + f.name().trim());
        return id;
    }

    @Transactional
    public void assign(long wardId, long employeeId, LocalDate from, LocalDate to) {
        Row e = clinic.person(employeeId);
        db.require("Ward", "SELECT id FROM wards WHERE tenant_id = :tenantId AND id = :id", map("id", wardId));
        LocalDate a = from == null ? staff.today() : from;
        if (to != null && to.isBefore(a)) throw ApiException.rule("DATES", "The last day is before the first.");
        db.update("DELETE FROM ward_assignments WHERE tenant_id = :tenantId AND ward_id = :w AND employee_id = :e AND from_date >= :t", map("w", wardId, "e", employeeId, "t", staff.today()));
        db.update("UPDATE ward_assignments SET to_date = CAST(:a AS date) - 1, updated_at = :now WHERE tenant_id = :tenantId AND ward_id = :w AND employee_id = :e AND from_date < :a AND (to_date IS NULL OR to_date >= :a)", map("a", a, "now", Clock.now(), "w", wardId, "e", employeeId));
        db.insertDoc("ward_assignments", map("ward_id", wardId, "employee_id", employeeId, "from_date", a, "to_date", to));
        audit.record("WARD_ASSIGNED", "WARD", wardId, staff.actor() + " assigned " + e.str("fullName") + " to a ward");
    }

    @Transactional
    public void unassign(long id) {
        db.updateOne("UPDATE ward_assignments SET to_date = GREATEST(from_date, CAST(:t AS date) - 1), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("t", staff.today(), "now", Clock.now(), "id", id), "NOT_FOUND", "It was not found.");
        audit.record("WARD_UNASSIGNED", "WARD", null, staff.actor() + " ended a ward assignment");
    }

    // ------------------------------------------------------------------ theatre

    public record ProcedureForm(@NotNull Long patientId, Long orderId, Long theatreId, @NotBlank @Size(max = 200) String name, Long surgeonId, @Size(max = 160) String anaesthetist, @Size(max = 500) String team, @Size(max = 60) String anaesthesia, Instant scheduledAt) {}

    @Transactional
    public DocRef schedule(ProcedureForm f) {
        Row p = clinic.active(f.patientId());
        if (f.theatreId() != null) db.require("Theatre", "SELECT id FROM wards WHERE tenant_id = :tenantId AND id = :id AND kind = 'THEATRE' AND status = 'ACTIVE'", map("id", f.theatreId()));
        if (f.surgeonId() != null) clinic.person(f.surgeonId());
        String no = numbers.next(DocType.PROCEDURE);
        long id = db.insertDoc("procedures", map("procedure_no", no, "patient_id", f.patientId(), "encounter_id", p.lng("encounterId"), "admission_id", p.lng("admissionId"), "order_id", f.orderId(), "theatre_id", f.theatreId(), "name", f.name().trim(), "surgeon_id", f.surgeonId(), "anaesthetist", Clinic.text(f.anaesthetist()),
                "team", Clinic.text(f.team()), "anaesthesia", Clinic.text(f.anaesthesia()), "scheduled_at", f.scheduledAt(), "status", "SCHEDULED"));
        medicines.remember("PROCEDURE", f.name(), null);
        clinic.event("PROCEDURE", id, "SCHEDULED", null, "SCHEDULED", null);
        audit.record("PROCEDURE_SCHEDULED", "PROCEDURE", id, staff.actor() + " scheduled an operation for " + p.str("patientNo") + ". " + no);
        return new DocRef(id, no);
    }

    public record ProcedureStep(@NotNull @Pattern(regexp = "START|RECOVERY|COMPLETE|CANCEL") String step, @Size(max = 4000) String findings, @Size(max = 4000) String postOpPlan, @Size(max = 2000) String complications, @Size(max = 500) String reason) {}

    /** Start, recovery, complete. The patient shows as in theatre, then as an inpatient after theatre once admitted. */
    @Transactional
    public void step(long id, ProcedureStep f) {
        Row r = db.require("Operation", "SELECT * FROM procedures WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        String from = r.str("status"), to = switch (f.step()) {
            case "START" -> "IN_THEATRE";
            case "RECOVERY" -> "RECOVERY";
            case "COMPLETE" -> "COMPLETED";
            default -> "CANCELLED";
        };
        List<String> allowed = switch (f.step()) {
            case "START", "CANCEL" -> List.of("SCHEDULED");
            case "RECOVERY" -> List.of("IN_THEATRE");
            default -> List.of("IN_THEATRE", "RECOVERY");
        };
        if (!allowed.contains(from)) throw ApiException.conflict("WRONG_STEP", "The operation is already " + from.toLowerCase().replace('_', ' ') + ".");
        if ("CANCEL".equals(f.step()) && Clinic.text(f.reason()) == null) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        String findings = Clinic.text(f.findings());
        if ("COMPLETE".equals(f.step()) && findings == null && r.str("findings") == null) throw ApiException.rule("FINDINGS", "Write what was found and done.");
        Instant now = Clock.now();
        db.update("""
                \nUPDATE procedures SET status = :s, started_at = CASE WHEN :s = 'IN_THEATRE' THEN :now ELSE started_at END, ended_at = CASE WHEN :s IN ('RECOVERY','COMPLETED') THEN COALESCE(ended_at, :now) ELSE ended_at END, findings = COALESCE(:f, findings), post_op_plan = COALESCE(:p, post_op_plan), complications = COALESCE(:c, complications), updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id""", map("s", to, "now", now, "f", findings, "p", Clinic.text(f.postOpPlan()), "c", Clinic.text(f.complications()), "id", id));
        clinic.event("PROCEDURE", id, f.step(), from, to, f.reason());
        if ("COMPLETE".equals(f.step())) {
            Map<String, String> c = new java.util.LinkedHashMap<>();
            c.put("procedure", r.str("name"));
            c.put("findings", findings != null ? findings : r.str("findings"));
            c.put("postop", Clinic.text(f.postOpPlan()) != null ? f.postOpPlan() : r.str("postOpPlan"));
            c.put("complications", Clinic.text(f.complications()) != null ? f.complications() : r.str("complications"));
            chart.sign(new ChartService.NoteForm(r.lng("patientId"), r.lng("encounterId"), id, null, "THEATRE", "Theatre note: " + Clinic.cut(r.str("name"), 140), c));
            if (r.lng("orderId") != null) orders.report(r.lng("orderId"), c.get("findings"), c.get("postop"), "Recorded in theatre");
        }
    }

    @Transactional(readOnly = true)
    public List<Row> procedures(String view) {
        return db.list("""
                \nSELECT r.*, p.patient_no, p.full_name AS patient_name, p.sex, p.date_of_birth, p.allergies, s.full_name AS surgeon_name, t.name AS theatre_name, t.warehouse_id AS theatre_store_id, a.status AS admission_status, k.name AS ward_name, (SELECT COALESCE(SUM(u.total_value), 0) FROM stock_usages u WHERE u.tenant_id = r.tenant_id AND u.procedure_id = r.id) AS items_value,
                       (SELECT COUNT(*) FROM stock_usages u WHERE u.tenant_id = r.tenant_id AND u.procedure_id = r.id) AS items_recorded
                  FROM procedures r JOIN patients p ON p.tenant_id = r.tenant_id AND p.id = r.patient_id LEFT JOIN employees s ON s.tenant_id = r.tenant_id AND s.id = r.surgeon_id LEFT JOIN wards t ON t.tenant_id = r.tenant_id AND t.id = r.theatre_id LEFT JOIN admissions a ON a.tenant_id = r.tenant_id AND a.id = r.admission_id LEFT JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id
                 WHERE r.tenant_id = :tenantId AND (:v = 'ALL' OR (r.status IN ('COMPLETED','CANCELLED')) = (:v = 'DONE')) ORDER BY CASE r.status WHEN 'IN_THEATRE' THEN 0 WHEN 'RECOVERY' THEN 1 WHEN 'SCHEDULED' THEN 2 ELSE 3 END, CASE WHEN :v = 'OPEN' THEN r.scheduled_at END NULLS LAST, r.id DESC LIMIT 200""", map("v", view == null ? "OPEN" : view));
    }

    // ------------------------------------------------------------------ the front desk's page

    /** Today at a glance: appointments, the doctors on duty with their places, and where everybody is waiting. */
    @Transactional(readOnly = true)
    public Map<String, Object> desk() {
        LocalDate today = staff.today();
        return map("date", today, "waiting", db.list("SELECT stage, COUNT(*) AS n, MIN(stage_at) AS since FROM encounters WHERE tenant_id = :tenantId AND status NOT IN ('COMPLETED','CANCELLED','SCHEDULED') GROUP BY stage"),
                "seenToday", db.count("SELECT COUNT(*) FROM encounters WHERE tenant_id = :tenantId AND completed_at >= :d AND status = 'COMPLETED'", map("d", clinic.at(today, LocalTime.MIN))),
                "beds", db.require("Beds", "SELECT COUNT(*) AS total, COUNT(a.id) AS taken FROM beds b JOIN wards w ON w.tenant_id = b.tenant_id AND w.id = b.ward_id AND w.status = 'ACTIVE' LEFT JOIN admissions a ON a.tenant_id = b.tenant_id AND a.bed_id = b.id AND a.status = 'ADMITTED' WHERE b.tenant_id = :tenantId AND b.status = 'ACTIVE'", map()));
    }
}
