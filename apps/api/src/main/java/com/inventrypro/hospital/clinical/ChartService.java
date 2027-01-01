package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.DispensingService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The patient's chart: every past visit in full, history, allergies, observations, notes and diagnoses. */
@Service
@RequiredArgsConstructor
public class ChartService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final MedicationService medicines;
    private final DispensingService dispensing;
    private final NotificationService notifications;
    private final AuditService audit;

    // ------------------------------------------------------------------ reading

    /** Everything a clinician needs on one screen, with the last visits written out in full. */
    @Transactional
    public Row chart(long patientId, int visits) {
        clinic.chart(patientId);
        return summary(patientId, null).with("visits", visits(patientId, null, visits));
    }

    Row summary(long patientId, Long notVisit) {
        Row p = clinic.patient(patientId);
        Map<String, Object> k = map("p", patientId);
        p.put("allergyList", db.list("SELECT id, substance, reaction, severity, status, noted_on, recorded_by_name FROM patient_allergies WHERE tenant_id = :tenantId AND patient_id = :p AND status <> 'ENTERED_IN_ERROR' ORDER BY status, substance", k));
        p.put("history", db.list("SELECT id, kind, details, since, status, recorded_by_name, created_at FROM patient_histories WHERE tenant_id = :tenantId AND patient_id = :p AND status <> 'ENTERED_IN_ERROR' ORDER BY kind, id", k));
        p.put("diagnoses", db.list("SELECT id, code, code_system, title, rank, certainty, status, diagnosed_on, clinician_name, notes, encounter_id FROM diagnoses WHERE tenant_id = :tenantId AND patient_id = :p AND status <> 'RULED_OUT' ORDER BY status IN ('RESOLVED','HISTORICAL'), id DESC LIMIT 60", k));
        p.put("taking", medicines.taking(patientId));
        p.put("holding", dispensing.current(patientId));
        p.put("vitals", latest(patientId));
        p.put("escalations", db.list("SELECT id, level, concern, raised_by_name, created_at FROM escalations WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'OPEN' ORDER BY id DESC", k));
        p.put("nextAppointment", db.one("""
                \nSELECT a.id, a.booking_ref, a.starts_at, a.status, d.display_name AS doctor_name, a.complaint FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id
                 WHERE a.tenant_id = :tenantId AND a.patient_id = :p AND a.starts_at > :now AND a.status IN ('PENDING','CONFIRMED','NEEDS_NEW_TIME') ORDER BY a.starts_at LIMIT 1""", map("p", patientId, "now", Clock.now())).orElse(null));
        p.put("alsoRecordedAs", db.list("SELECT id, patient_no, full_name FROM patients WHERE tenant_id = :tenantId AND merged_into_id = :p", k));
        return p;
    }

    /** The newest value of each observation. */
    private List<Row> latest(long patientId) {
        return db.list("SELECT z.* FROM (SELECT DISTINCT ON (o.code) o.code, o.label, o.value, o.unit, o.out_of_range, o.taken_at, o.recorded_by_name FROM observations o" + LIVE + " AND o.patient_id = :p ORDER BY o.code, o.taken_at DESC, o.id DESC) z JOIN observation_types t ON t.tenant_id = :tenantId AND t.code = z.code ORDER BY t.sort_order", map("p", patientId));
    }

    /** Observations that a later correction has not replaced. */
    private static final String LIVE = " WHERE o.tenant_id = :tenantId AND NOT EXISTS (SELECT 1 FROM observations c WHERE c.tenant_id = o.tenant_id AND c.corrects_id = o.id)";

    /** Past visits, newest first, each with its notes, vitals, diagnoses, tests, medicines and plan. Records linked as duplicates are included. */
    List<Row> visits(long patientId, Long exceptId, int limit) {
        List<Row> out = db.list("""
                \nSELECT e.id, e.encounter_no, e.kind, e.arrival, e.referred_from, e.triage, e.complaint, e.status, e.stage, e.disposition, e.follow_up, e.follow_up_on, e.arrived_at, e.started_at, e.completed_at, d.name AS department_name, c.full_name AS clinician_name
                  FROM encounters e LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id LEFT JOIN employees c ON c.tenant_id = e.tenant_id AND c.id = e.clinician_id
                 WHERE e.tenant_id = :tenantId AND e.patient_id IN (SELECT x.id FROM patients x WHERE x.tenant_id = :tenantId AND (x.id = :p OR x.merged_into_id = :p)) AND e.status NOT IN ('CANCELLED','SCHEDULED') AND (CAST(:not AS bigint) IS NULL OR e.id <> :not)
                 ORDER BY COALESCE(e.arrived_at, e.created_at) DESC, e.id DESC LIMIT :n""", map("p", patientId, "not", exceptId, "n", Math.clamp(limit, 1, 50)));
        fill(out);
        return out;
    }

    void fill(List<Row> visits) {
        if (visits.isEmpty()) return;
        Map<String, Object> k = map("ids", visits.stream().map(v -> v.lng("id")).toList());
        Map<Long, List<Row>> notes = by(db.list("SELECT id, encounter_id, kind, title, content, status, version_no, author_name, signed_at, updated_at FROM clinical_notes WHERE tenant_id = :tenantId AND encounter_id IN (:ids) ORDER BY id", k));
        Map<Long, List<Row>> vitals = by(db.list("SELECT o.id, o.encounter_id, o.code, o.label, o.value, o.unit, o.out_of_range, o.taken_at, o.recorded_by_name FROM observations o" + LIVE + " AND o.encounter_id IN (:ids) ORDER BY o.taken_at DESC, o.id", k));
        Map<Long, List<Row>> dx = by(db.list("SELECT id, encounter_id, code, title, rank, certainty, status FROM diagnoses WHERE tenant_id = :tenantId AND encounter_id IN (:ids) ORDER BY rank, id", k));
        Map<Long, List<Row>> meds = by(db.list("SELECT l.*, o.encounter_id, o.order_no, " + MED_NET + " AS dispensed, (SELECT MIN(x.expiry_date) FROM dispensing_lines x WHERE x.tenant_id = l.tenant_id AND x.medication_line_id = l.id AND x.original_line_id IS NULL) AS supplied_expiry FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = :tenantId AND o.encounter_id IN (:ids) ORDER BY l.id", k));
        meds.values().forEach(l -> l.forEach(m -> m.put("directions", MedicationService.directions(m))));
        Map<Long, List<Row>> tests = by(db.list("""
                \nSELECT i.id, o.encounter_id, i.order_id, i.test_name, i.status, r.results, r.abnormal, r.comments, r.interpretation, r.verified_by_name, r.verified_at FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                  LEFT JOIN LATERAL (SELECT * FROM lab_results z WHERE z.tenant_id = i.tenant_id AND z.item_id = i.id AND z.verified_at IS NOT NULL ORDER BY z.version_no DESC LIMIT 1) r ON TRUE WHERE i.tenant_id = :tenantId AND o.encounter_id IN (:ids) ORDER BY i.id""", k));
        Map<Long, List<Row>> orders = by(db.list("""
                \nSELECT o.id, o.encounter_id, o.order_no, o.kind, o.title, o.status, o.priority, r.findings, r.conclusion, r.author_name AS reported_by FROM clinical_orders o LEFT JOIN LATERAL (SELECT * FROM order_reports z WHERE z.tenant_id = o.tenant_id AND z.order_id = o.id ORDER BY z.version_no DESC LIMIT 1) r ON TRUE
                 WHERE o.tenant_id = :tenantId AND o.encounter_id IN (:ids) AND o.kind NOT IN ('MEDICATION','LAB') ORDER BY o.id""", k));
        for (Row v : visits) {
            Long id = v.lng("id");
            v.with("notes", notes.getOrDefault(id, List.of())).with("vitals", vitals.getOrDefault(id, List.of())).with("diagnoses", dx.getOrDefault(id, List.of())).with("medicines", meds.getOrDefault(id, List.of())).with("tests", tests.getOrDefault(id, List.of())).with("orders", orders.getOrDefault(id, List.of()));
        }
    }

    static final String MED_NET = "COALESCE((SELECT SUM(CASE WHEN x.original_line_id IS NULL THEN x.quantity ELSE -x.quantity END) FROM dispensing_lines x LEFT JOIN dispensing_lines y ON y.tenant_id = x.tenant_id AND y.id = x.original_line_id WHERE x.tenant_id = l.tenant_id AND COALESCE(x.medication_line_id, y.medication_line_id) = l.id), 0)";

    private static Map<Long, List<Row>> by(List<Row> rows) {
        return rows.stream().collect(Collectors.groupingBy(r -> r.lng("encounterId"), LinkedHashMap::new, Collectors.toList()));
    }

    /** One list of everything that ever happened, newest first. {@code kind} narrows it. */
    @Transactional
    public List<Row> timeline(long patientId, String kind, LocalDate from, LocalDate to) {
        clinic.chart(patientId);
        List<Row> rows = db.list("""
                \nWITH ps AS (SELECT id FROM patients WHERE tenant_id = :tenantId AND (id = :p OR merged_into_id = :p))
                SELECT z.* FROM (
                  SELECT 'REGISTRATION' AS kind, p.id AS ref_id, p.created_at AS at, 'Registered as ' || p.patient_no AS title, CAST(NULL AS text) AS detail, CAST(NULL AS text) AS who, 'ACTIVE' AS status FROM patients p WHERE p.tenant_id = :tenantId AND p.id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'VISIT', e.id, COALESCE(e.arrived_at, e.created_at), 'Visit ' || e.encounter_no, concat_ws('. ', e.complaint, 'Referred from ' || e.referred_from, e.follow_up), c.full_name, e.status FROM encounters e LEFT JOIN employees c ON c.tenant_id = e.tenant_id AND c.id = e.clinician_id WHERE e.tenant_id = :tenantId AND e.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'NOTE', n.id, COALESCE(n.signed_at, n.created_at), n.title, (SELECT string_agg(v.value, ' · ') FROM jsonb_each_text(n.content) v WHERE v.value <> ''), n.author_name, n.status FROM clinical_notes n WHERE n.tenant_id = :tenantId AND n.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'DIAGNOSIS', g.id, g.created_at, g.title, concat_ws(' ', g.code, lower(g.certainty)), g.clinician_name, g.status FROM diagnoses g WHERE g.tenant_id = :tenantId AND g.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'HISTORY', h.id, h.created_at, initcap(h.kind) || ' history', h.details, h.recorded_by_name, h.status FROM patient_histories h WHERE h.tenant_id = :tenantId AND h.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'ALLERGY', y.id, y.created_at, 'Allergy to ' || y.substance, y.reaction, y.recorded_by_name, y.status FROM patient_allergies y WHERE y.tenant_id = :tenantId AND y.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'PRESCRIPTION', l.id, l.created_at, l.medicine_name, trim_scale(l.dose) || ' ' || l.dose_unit || ', ' || l.frequency || ', ' || l.duration_days || ' days', o.clinician_name, l.status FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = :tenantId AND l.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'DISPENSED', d.id, d.created_at, d.dispense_no, (SELECT string_agg(trim_scale(x.quantity) || ' ' || x.unit_code || ' ' || x.product_name, ', ') FROM dispensing_lines x WHERE x.tenant_id = d.tenant_id AND x.dispensing_id = d.id), d.given_by_name, d.kind FROM dispensings d WHERE d.tenant_id = :tenantId AND d.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'GIVEN', g.id, g.given_at, l.medicine_name, concat_ws('. ', trim_scale(g.dose) || ' ' || g.dose_unit, g.reason, g.response), g.nurse_name, g.outcome FROM medication_administrations g JOIN medication_lines l ON l.tenant_id = g.tenant_id AND l.id = g.line_id WHERE g.tenant_id = :tenantId AND g.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'VITALS', MIN(o.id), o.taken_at, 'Observations', string_agg(o.label || ' ' || trim_scale(o.value) || COALESCE(' ' || o.unit, ''), ', ' ORDER BY o.id), MIN(o.recorded_by_name), 'RECORDED' FROM observations o WHERE o.tenant_id = :tenantId AND o.patient_id IN (SELECT id FROM ps) GROUP BY o.set_no, o.taken_at
                  UNION ALL SELECT 'LAB', i.id, COALESCE(i.released_at, i.created_at), i.test_name, (SELECT LEFT(string_agg(concat_ws(' ', v ->> 'label', v ->> 'value', v ->> 'unit'), ', ' ORDER BY n), 1000) || CASE WHEN r.abnormal THEN ' (abnormal)' ELSE '' END FROM (SELECT * FROM lab_results z WHERE z.tenant_id = i.tenant_id AND z.item_id = i.id AND z.verified_at IS NOT NULL ORDER BY z.version_no DESC LIMIT 1) r, jsonb_array_elements(r.results) WITH ORDINALITY AS x(v, n) WHERE COALESCE(v ->> 'value', '') <> '' GROUP BY r.abnormal), o.clinician_name, i.status FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id WHERE i.tenant_id = :tenantId AND i.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT o.kind, o.id, o.ordered_at, o.title, (SELECT r.findings FROM order_reports r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id ORDER BY r.version_no DESC LIMIT 1), o.clinician_name, o.status FROM clinical_orders o WHERE o.tenant_id = :tenantId AND o.patient_id IN (SELECT id FROM ps) AND o.kind NOT IN ('MEDICATION','LAB')
                  UNION ALL SELECT 'ADMISSION', a.id, a.admitted_at, 'Admitted, ' || a.admission_no, a.reason, NULL, a.status FROM admissions a WHERE a.tenant_id = :tenantId AND a.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'DISCHARGE', a.id, a.discharged_at, 'Discharged, ' || a.admission_no, lower(replace(a.outcome, '_', ' ')), a.discharged_by_name, a.status FROM admissions a WHERE a.tenant_id = :tenantId AND a.patient_id IN (SELECT id FROM ps) AND a.discharged_at IS NOT NULL
                  UNION ALL SELECT 'THEATRE', r.id, COALESCE(r.started_at, r.scheduled_at, r.created_at), r.name, concat_ws('. ', r.findings, r.post_op_plan), s.full_name, r.status FROM procedures r LEFT JOIN employees s ON s.tenant_id = r.tenant_id AND s.id = r.surgeon_id WHERE r.tenant_id = :tenantId AND r.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'CARE_PLAN', c.id, c.created_at, c.problem, c.actions, c.author_name, c.status FROM care_plans c WHERE c.tenant_id = :tenantId AND c.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'APPOINTMENT', a.id, a.starts_at, 'Appointment ' || a.booking_ref, a.complaint, d.display_name, a.status FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id WHERE a.tenant_id = :tenantId AND a.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'DOCUMENT', h.id, h.created_at, h.title, NULL, u.full_name, 'FILED' FROM hospital_documents h LEFT JOIN users u ON u.tenant_id = h.tenant_id AND u.id = h.created_by WHERE h.tenant_id = :tenantId AND h.entity_type = 'PATIENT' AND h.entity_id IN (SELECT id FROM ps) AND h.removed_at IS NULL
                  UNION ALL SELECT 'SPECIALTY', x.id, x.happened_at, x.kind, (SELECT left(string_agg(v.key || ' ' || v.value, ', '), 600) FROM jsonb_each_text(x.data) v), x.author_name, CASE WHEN x.void_reason IS NULL THEN 'RECORDED' ELSE 'CANCELLED' END FROM specialty_entries x WHERE x.tenant_id = :tenantId AND x.patient_id IN (SELECT id FROM ps)
                  UNION ALL SELECT 'PREVIOUS', r.id, COALESCE(r.happened_at, r.created_at), r.title, 'From ' || r.source || COALESCE('. ' || left(r.details, 400), ''), r.recorded_by, 'RECORDED' FROM previous_records r WHERE r.tenant_id = :tenantId AND r.patient_id IN (SELECT id FROM ps) AND r.kind <> 'DOSE' AND r.source_ref NOT LIKE 'REGISTRATION:%'
                    AND NOT EXISTS (SELECT 1 FROM previous_records n WHERE n.tenant_id = r.tenant_id AND n.source = r.source AND n.kind = r.kind AND n.source_ref = r.source_ref AND n.version_no > r.version_no)
                ) z WHERE (CAST(:k AS text) IS NULL OR z.kind = :k) AND (CAST(:from AS date) IS NULL OR z.at >= :from) AND (CAST(:to AS date) IS NULL OR z.at < CAST(:to AS date) + 1) ORDER BY z.at DESC, z.ref_id DESC LIMIT 400""",
                map("p", patientId, "k", Clinic.text(kind), "from", from, "to", to));
        rows.stream().filter(r -> "SPECIALTY".equals(r.str("kind"))).forEach(com.inventrypro.hospital.specialty.RecordForms::describe);
        return rows;
    }

    // ------------------------------------------------------------------ emergency access

    @Transactional
    public Instant breakGlass(long patientId, String reason) {
        Row p = clinic.patient(patientId);
        if (Principals.userIdOrNull() == null || !Principals.can("clinical.chart")) throw ApiException.forbidden("NOT_PERMITTED", "Your role does not open clinical records.");
        String why = reason == null ? "" : reason.trim();
        if (why.length() < 10) throw ApiException.rule("REASON_REQUIRED", "Explain the emergency in at least 10 characters.");
        Instant now = Clock.now(), until = now.plus(8, ChronoUnit.HOURS);
        db.insert("patient_access_grants", map("patient_id", patientId, "user_id", Principals.userIdOrNull(), "user_name", staff.actor(), "reason", why, "expires_at", until, "created_at", now));
        audit.record("CHART_EMERGENCY_ACCESS", "PATIENT", patientId, staff.actor() + " opened the chart of " + p.str("patientNo") + " as an emergency: " + why);
        notifications.sendToOthers(NotificationEvent.CHART_EMERGENCY_ACCESS, "WARNING", "A patient chart was opened as an emergency", staff.actor() + " opened " + p.str("patientNo") + ". Review the reason.", "/hospital/clinical/access", null);
        return until;
    }

    @Transactional(readOnly = true)
    public List<Row> grants(String review) {
        return db.list("SELECT g.*, p.patient_no, (SELECT COUNT(*) FROM patient_access_log l WHERE l.tenant_id = g.tenant_id AND l.patient_id = g.patient_id AND l.user_id = g.user_id AND l.created_at >= g.created_at AND l.basis = 'EMERGENCY_ACCESS') AS opened FROM patient_access_grants g JOIN patients p ON p.tenant_id = g.tenant_id AND p.id = g.patient_id WHERE g.tenant_id = :tenantId AND (CAST(:r AS text) IS NULL OR g.review = :r) ORDER BY g.id DESC LIMIT 200", map("r", Clinic.text(review)));
    }

    @Transactional
    public void review(long grantId, boolean justified, String note) {
        Row g = db.require("Access record", "SELECT * FROM patient_access_grants WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", grantId));
        if (Objects.equals(g.lng("userId"), Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "You cannot review your own access.");
        if (!"PENDING".equals(g.str("review"))) throw ApiException.conflict("ALREADY_DECIDED", "This has been reviewed.");
        db.update("UPDATE patient_access_grants SET review = :r, reviewed_by = :u, reviewed_by_name = :by, reviewed_at = :now, review_note = :n WHERE tenant_id = :tenantId AND id = :id", map("r", justified ? "JUSTIFIED" : "NOT_JUSTIFIED", "u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "n", Clinic.text(note), "id", grantId));
        audit.record("CHART_ACCESS_REVIEWED", "PATIENT", g.lng("patientId"), staff.actor() + " found the emergency access of " + g.str("userName") + (justified ? " justified" : " not justified"));
    }

    @Transactional(readOnly = true)
    public List<Row> accessLog(long patientId) {
        return db.list("SELECT user_name, basis, created_at FROM patient_access_log WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY id DESC LIMIT 200", map("p", patientId));
    }

    // ------------------------------------------------------------------ allergies, history

    public record AllergyForm(@NotBlank @Size(max = 160) String substance, @Size(max = 255) String reaction, @Pattern(regexp = "MILD|MODERATE|SEVERE|UNKNOWN") String severity) {}

    @Transactional
    public long allergy(long patientId, AllergyForm f) {
        clinic.chart(patientId);
        long id = db.insertDoc("patient_allergies", map("patient_id", patientId, "substance", f.substance().trim(), "reaction", Clinic.text(f.reaction()), "severity", f.severity() == null ? "UNKNOWN" : f.severity(), "noted_on", staff.today(), "recorded_by_name", staff.actor()));
        audit.record("ALLERGY_RECORDED", "PATIENT", patientId, staff.actor() + " recorded an allergy");
        return id;
    }

    public record HistoryForm(@NotNull @Pattern(regexp = "MEDICAL|SURGICAL|FAMILY|SOCIAL|CONDITION") String kind, @NotBlank @Size(max = 1000) String details, @Size(max = 60) String since) {}

    @Transactional
    public long history(long patientId, HistoryForm f) {
        clinic.chart(patientId);
        return db.insertDoc("patient_histories", map("patient_id", patientId, "kind", f.kind(), "details", f.details().trim(), "since", Clinic.text(f.since()), "recorded_by_name", staff.actor()));
    }

    /** Nothing is deleted: an entry is marked resolved or entered in error, with a reason. */
    @Transactional
    public void settle(String what, long id, String status, String reason) {
        String table = "allergy".equals(what) ? "patient_allergies" : "patient_histories";
        Row r = db.require("Entry", "SELECT patient_id, status FROM " + table + " WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        clinic.chart(r.lng("patientId"));
        db.update("UPDATE " + table + " SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", status, "now", Clock.now(), "id", id));
        clinic.event("allergy".equals(what) ? "ALLERGY" : "HISTORY", id, status, r.str("status"), status, reason);
    }

    // ------------------------------------------------------------------ observations

    public record Reading(@NotBlank @Size(max = 20) String code, @NotNull BigDecimal value) {}

    public record VitalsForm(@NotNull Long patientId, Long encounterId, @NotEmpty @Size(max = 30) List<@Valid Reading> readings, @Size(max = 255) String context, Instant takenAt) {}

    @Transactional
    public long vitals(VitalsForm f) {
        clinic.chart(f.patientId());
        Row p = clinic.active(f.patientId());
        if (f.encounterId() != null) sameVisit(f.encounterId(), f.patientId());
        Instant now = Clock.now(), at = f.takenAt() == null ? now : f.takenAt();
        if (at.isAfter(now.plusSeconds(60))) throw ApiException.rule("TAKEN_AT", "The time cannot be in the future.");
        Map<String, Row> types = db.list("SELECT * FROM observation_types WHERE tenant_id = :tenantId AND status = 'ACTIVE'").stream().collect(Collectors.toMap(t -> t.str("code"), t -> t));
        long set = db.count("SELECT nextval(pg_get_serial_sequence('observations', 'id')) WHERE :tenantId IS NOT NULL", map());
        Map<String, BigDecimal> all = new LinkedHashMap<>();
        f.readings().forEach(r -> all.put(r.code(), r.value()));
        BigDecimal kg = all.get("WEIGHT"), cm = all.get("HEIGHT");
        if (kg != null && cm == null) cm = db.one("SELECT o.value FROM observations o" + LIVE + " AND o.patient_id = :p AND o.code = 'HEIGHT' ORDER BY o.taken_at DESC LIMIT 1", map("p", f.patientId())).map(r -> r.dec("value")).orElse(null);
        if (kg != null && cm != null && cm.signum() > 0 && types.containsKey("BMI")) all.putIfAbsent("BMI", kg.multiply(BigDecimal.valueOf(10_000)).divide(cm.multiply(cm), 1, RoundingMode.HALF_UP));
        for (var e : all.entrySet()) {
            Row t = types.get(e.getKey());
            if (t == null) throw ApiException.badRequest("OBSERVATION", "That observation is not set up.");
            BigDecimal v = e.getValue();
            if ((t.get("minValue") != null && v.compareTo(t.dec("minValue")) < 0) || (t.get("maxValue") != null && v.compareTo(t.dec("maxValue")) > 0)) throw ApiException.rule("CHECK_VALUE", t.str("label") + " of " + v.toPlainString() + " looks like a typing mistake. Check it.");
            db.insert("observations", map("patient_id", f.patientId(), "encounter_id", f.encounterId(), "admission_id", p.lng("admissionId"), "set_no", set, "code", e.getKey(), "label", t.str("label"), "value", v, "unit", t.str("unit"),
                    "out_of_range", (t.get("refLow") != null && v.compareTo(t.dec("refLow")) < 0) || (t.get("refHigh") != null && v.compareTo(t.dec("refHigh")) > 0), "context", Clinic.text(f.context()), "taken_at", at, "recorded_by", Principals.userIdOrNull(), "recorded_by_name", staff.actor(), "created_at", now));
        }
        return set;
    }

    /** The wrong value stays on record, marked as corrected. */
    @Transactional
    public void correct(long observationId, BigDecimal value, String reason) {
        Row o = db.require("Observation", "SELECT * FROM observations WHERE tenant_id = :tenantId AND id = :id", map("id", observationId));
        clinic.chart(o.lng("patientId"));
        clinic.mine(o.lng("recordedBy"), "value");
        if (reason == null || reason.trim().length() < 5) throw ApiException.rule("REASON_REQUIRED", "Say why it is being corrected.");
        if (db.count("SELECT COUNT(*) FROM observations WHERE tenant_id = :tenantId AND corrects_id = :id", map("id", observationId)) > 0) throw ApiException.conflict("ALREADY_CORRECTED", "This value was already corrected.");
        Row t = db.require("Observation", "SELECT * FROM observation_types WHERE tenant_id = :tenantId AND code = :c", map("c", o.str("code")));
        if ((t.get("minValue") != null && value.compareTo(t.dec("minValue")) < 0) || (t.get("maxValue") != null && value.compareTo(t.dec("maxValue")) > 0)) throw ApiException.rule("CHECK_VALUE", "That value looks like a typing mistake. Check it.");
        db.insert("observations", map("patient_id", o.lng("patientId"), "encounter_id", o.lng("encounterId"), "admission_id", o.lng("admissionId"), "set_no", o.lng("setNo"), "code", o.str("code"), "label", o.str("label"), "value", value, "unit", o.str("unit"),
                "out_of_range", (t.get("refLow") != null && value.compareTo(t.dec("refLow")) < 0) || (t.get("refHigh") != null && value.compareTo(t.dec("refHigh")) > 0), "context", o.str("context"), "taken_at", o.instant("takenAt"), "corrects_id", observationId, "correction_reason", reason.trim(),
                "recorded_by", Principals.userIdOrNull(), "recorded_by_name", staff.actor(), "created_at", Clock.now()));
    }

    @Transactional
    public List<Row> trend(long patientId) {
        clinic.chart(patientId);
        return db.list("SELECT o.id, o.code, o.label, o.value, o.unit, o.out_of_range, o.taken_at, o.recorded_by_name, o.context, o.corrects_id, o.correction_reason, o.recorded_by IS NOT DISTINCT FROM :me AS mine FROM observations o" + LIVE + " AND o.patient_id = :p ORDER BY o.taken_at DESC, o.id DESC LIMIT 1000", map("p", patientId, "me", Principals.userIdOrNull()));
    }

    void sameVisit(long encounterId, long patientId) {
        if (db.count("SELECT COUNT(*) FROM encounters WHERE tenant_id = :tenantId AND id = :e AND patient_id = :p", map("e", encounterId, "p", patientId)) == 0) throw ApiException.rule("WRONG_PATIENT", "That visit belongs to another patient.");
    }

    // ------------------------------------------------------------------ notes

    public record NoteForm(@NotNull Long patientId, Long encounterId, Long procedureId, Long templateId, @NotNull @Pattern(regexp = "CONSULTATION|PROGRESS|NURSING|DISCHARGE|THEATRE") String kind, @Size(max = 160) String title, @NotEmpty @Size(max = 30) Map<@Size(max = 40) String, @Size(max = 8000) String> content) {}

    /** Signs a note: version 1, with the author and time. */
    @Transactional
    public long sign(NoteForm f) {
        if (!Principals.isSystem() && !Principals.can("NURSING".equals(f.kind()) ? "clinical.nursing" : "clinical.consult") && !Principals.can("clinical.consult")) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot write this note.");
        clinic.chart(f.patientId());
        Row p = clinic.active(f.patientId());
        if (f.encounterId() != null) sameVisit(f.encounterId(), f.patientId());
        Map<String, String> content = new LinkedHashMap<>();
        f.content().forEach((k, v) -> {
            if (v != null && !v.isBlank()) content.put(k, v.trim());
        });
        if (content.isEmpty()) throw ApiException.rule("EMPTY_NOTE", "Write something before signing.");
        String title = Clinic.text(f.title()) != null ? f.title().trim() : f.templateId() == null ? kindName(f.kind()) : db.require("Template", "SELECT name FROM note_templates WHERE tenant_id = :tenantId AND id = :id", map("id", f.templateId())).str("name");
        Instant now = Clock.now();
        long id = db.insertDoc("clinical_notes", map("patient_id", f.patientId(), "encounter_id", f.encounterId(), "admission_id", p.lng("admissionId"), "procedure_id", f.procedureId(), "template_id", f.templateId(), "kind", f.kind(), "title", title, "content", SqlRows.json(content), "status", "SIGNED", "version_no", 1,
                "author_id", Principals.userIdOrNull(), "author_name", staff.actor(), "signed_at", now));
        db.insert("clinical_note_versions", map("note_id", id, "version_no", 1, "content", SqlRows.json(content), "author_id", Principals.userIdOrNull(), "author_name", staff.actor(), "created_at", now));
        return id;
    }

    private static String kindName(String k) {
        return switch (k) {
            case "CONSULTATION" -> "Consultation";
            case "NURSING" -> "Nursing note";
            case "DISCHARGE" -> "Discharge summary";
            case "THEATRE" -> "Theatre note";
            default -> "Progress note";
        };
    }

    /** A correction is a new version; what was signed before can always be read. */
    @Transactional
    public int amend(long noteId, Map<String, String> content, String reason) {
        Row n = db.require("Note", "SELECT * FROM clinical_notes WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", noteId));
        clinic.chart(n.lng("patientId"));
        clinic.mine(n.lng("authorId"), "note");
        if (reason == null || reason.trim().length() < 5) throw ApiException.rule("REASON_REQUIRED", "Say why the note is being changed.");
        Map<String, String> c = new LinkedHashMap<>();
        content.forEach((k, v) -> {
            if (v != null && !v.isBlank()) c.put(k, v.trim());
        });
        if (c.isEmpty()) throw ApiException.rule("EMPTY_NOTE", "The note cannot be empty.");
        int v = n.integer("versionNo") + 1;
        db.insert("clinical_note_versions", map("note_id", noteId, "version_no", v, "content", SqlRows.json(c), "reason", reason.trim(), "author_id", Principals.userIdOrNull(), "author_name", staff.actor(), "created_at", Clock.now()));
        db.update("UPDATE clinical_notes SET content = :c, version_no = :v, status = 'AMENDED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("c", SqlRows.json(c), "v", v, "now", Clock.now(), "id", noteId));
        audit.record("NOTE_AMENDED", "PATIENT", n.lng("patientId"), staff.actor() + " amended a signed note (version " + v + ")");
        return v;
    }

    @Transactional
    public List<Row> versions(long noteId) {
        clinic.chart(db.require("Note", "SELECT patient_id FROM clinical_notes WHERE tenant_id = :tenantId AND id = :id", map("id", noteId)).lng("patientId"));
        return db.list("SELECT v.version_no, v.content, v.reason, v.author_name, v.created_at, n.author_id = :me AS mine FROM clinical_note_versions v JOIN clinical_notes n ON n.tenant_id = v.tenant_id AND n.id = v.note_id WHERE v.tenant_id = :tenantId AND v.note_id = :id ORDER BY v.version_no DESC", map("id", noteId, "me", Principals.userIdOrNull()));
    }

    @Transactional(readOnly = true)
    public List<Row> templates() {
        return db.list("SELECT id, name, kind, sections, status FROM note_templates WHERE tenant_id = :tenantId ORDER BY status, kind, id");
    }

    public record Section(@NotBlank @Pattern(regexp = "[a-z][a-z0-9_]{0,39}") String key, @NotBlank @Size(max = 80) String label) {}

    public record TemplateForm(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "CONSULTATION|PROGRESS|NURSING|DISCHARGE|THEATRE") String kind, @NotEmpty @Size(max = 20) List<@Valid Section> sections, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional
    public long template(Long id, TemplateForm f) {
        if (f.sections().stream().map(Section::key).distinct().count() != f.sections().size()) throw ApiException.rule("DUPLICATE_SECTION", "Two sections have the same name.");
        Map<String, Object> c = map("name", f.name().trim(), "kind", f.kind(), "sections", SqlRows.json(f.sections()), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) return db.insertDoc("note_templates", c);
            c.put("id", id);
            c.put("now", Clock.now());
            db.updateOne("UPDATE note_templates SET name = :name, kind = :kind, sections = :sections, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "Template was not found.");
            return id;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a template with that name.");
        }
    }

    // ------------------------------------------------------------------ diagnoses

    @Transactional(readOnly = true)
    public List<Row> codes(String q) {
        String t = Clinic.text(q);
        return db.list("""
                \nSELECT c.id, c.system, c.code, c.title, (SELECT COUNT(*) FROM diagnoses d WHERE d.tenant_id = :tenantId AND d.code = c.code) AS uses FROM clinical_codes c
                 WHERE (c.tenant_id IS NULL OR c.tenant_id = :tenantId) AND (CAST(:like AS text) IS NULL OR c.title ILIKE :like OR c.code ILIKE :start) ORDER BY uses DESC, c.title LIMIT 40""", map("like", t == null ? null : "%" + t + "%", "start", t == null ? null : t + "%"));
    }

    public record CodeForm(@NotNull @Pattern(regexp = "ICD10|ICD11|LOCAL") String system, @NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 255) String title) {}

    @Transactional
    public long code(CodeForm f) {
        try {
            return db.insert("clinical_codes", map("system", f.system(), "code", f.code().trim().toUpperCase(), "title", f.title().trim()));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("CODE_EXISTS", "That code is already in the list.");
        }
    }

    public record DiagnosisForm(@Size(max = 10) String system, @Size(max = 20) String code, @NotBlank @Size(max = 255) String title, @Pattern(regexp = "PRIMARY|SECONDARY|DIFFERENTIAL") String rank, @Pattern(regexp = "PROVISIONAL|CONFIRMED") String certainty, @Pattern(regexp = "ACTIVE|CHRONIC|HISTORICAL") String status, @Size(max = 1000) String notes) {}

    @Transactional
    public long diagnose(long patientId, Long encounterId, DiagnosisForm f) {
        clinic.chart(patientId);
        Row p = clinic.active(patientId);
        if (encounterId != null) sameVisit(encounterId, patientId);
        String system = null, code = Clinic.text(f.code()), title = f.title().trim();
        if (code != null) {
            // The catalogue's own words, so a code always means the same thing.
            Row c = db.one("SELECT system, code, title FROM clinical_codes WHERE (tenant_id IS NULL OR tenant_id = :tenantId) AND code = :c AND system = :s", map("c", code, "s", f.system() == null ? "ICD10" : f.system())).orElseThrow(() -> ApiException.notFound("Diagnosis code"));
            system = c.str("system");
            title = c.str("title");
        }
        long id = db.insertDoc("diagnoses", map("patient_id", patientId, "encounter_id", encounterId, "admission_id", p.lng("admissionId"), "code_system", system, "code", code, "title", title, "rank", f.rank() == null ? "PRIMARY" : f.rank(), "certainty", f.certainty() == null ? "PROVISIONAL" : f.certainty(),
                "status", f.status() == null ? "ACTIVE" : f.status(), "diagnosed_on", staff.today(), "clinician_id", clinic.employee(), "clinician_name", staff.actor(), "notes", Clinic.text(f.notes())));
        clinic.event("DIAGNOSIS", id, "RECORDED", null, "ACTIVE", null);
        return id;
    }

    @Transactional
    public void diagnosis(long id, String status, String certainty, String reason) {
        Row d = db.require("Diagnosis", "SELECT * FROM diagnoses WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        clinic.chart(d.lng("patientId"));
        clinic.mine(d.lng("createdBy"), "diagnosis");
        String s = status == null ? d.str("status") : status, c = certainty == null ? d.str("certainty") : certainty;
        db.update("UPDATE diagnoses SET status = :s, certainty = :c, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", s, "c", c, "now", Clock.now(), "id", id));
        clinic.event("DIAGNOSIS", id, "CHANGED", d.str("status") + " " + d.str("certainty"), s + " " + c, reason);
    }

    // ------------------------------------------------------------------ care plans and escalation

    public record PlanForm(@NotNull Long patientId, Long encounterId, @Pattern(regexp = "NURSING|TREATMENT") String kind, @NotBlank @Size(max = 500) String problem, @Size(max = 500) String goal, @NotBlank @Size(max = 2000) String actions, @Size(max = 1000) String response, LocalDate reviewOn, @Pattern(regexp = "ACTIVE|MET|STOPPED") String status) {}

    @Transactional
    public long plan(Long id, PlanForm f) {
        clinic.chart(f.patientId());
        Map<String, Object> c = map("patient_id", f.patientId(), "encounter_id", f.encounterId(), "admission_id", clinic.patient(f.patientId()).lng("admissionId"), "kind", f.kind() == null ? "NURSING" : f.kind(), "problem", f.problem().trim(), "goal", Clinic.text(f.goal()), "actions", f.actions().trim(), "response", Clinic.text(f.response()),
                "review_on", f.reviewOn(), "status", f.status() == null ? "ACTIVE" : f.status());
        if (id == null) {
            c.put("author_name", staff.actor());
            id = db.insertDoc("care_plans", c);
            clinic.event("CARE_PLAN", id, "CREATED", null, "ACTIVE", null);
            return id;
        }
        Row old = db.require("Care plan", "SELECT * FROM care_plans WHERE tenant_id = :tenantId AND id = :id AND patient_id = :p", map("id", id, "p", f.patientId()));
        if (!Objects.equals(old.lng("createdBy"), Principals.userIdOrNull())) {
            // The next shift adds what happened under its own name; what the author planned stays as written.
            for (String k : List.of("problem", "goal", "actions")) c.put(k, old.str(k));
            c.put("review_on", old.date("reviewOn"));
            String before = Objects.requireNonNullElse(old.str("response"), ""), added = Objects.requireNonNullElse(Clinic.text(f.response()), "");
            if (added.startsWith(before)) added = added.substring(before.length()).trim();
            String all = added.isEmpty() ? before : (before.isEmpty() ? "" : before + "\n") + added + " (" + staff.actor() + ")";
            if (all.length() > 1000) throw ApiException.rule("TOO_LONG", "This plan is full. Start a new one.");
            c.put("response", Clinic.text(all));
        }
        c.put("id", id);
        c.put("now", Clock.now());
        db.update("UPDATE care_plans SET problem = :problem, goal = :goal, actions = :actions, response = :response, review_on = :review_on, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
        clinic.event("CARE_PLAN", id, "CHANGED", old.str("status"), (String) c.get("status"), "Before: " + old.str("problem") + ". " + old.str("actions") + (old.str("response") == null ? "" : ". " + old.str("response")));
        return id;
    }

    @Transactional
    public List<Row> plans(long patientId) {
        clinic.chart(patientId);
        return db.list("SELECT * FROM care_plans WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY status, id DESC", map("p", patientId));
    }

    public record EscalateForm(@NotNull Long patientId, @NotNull @Pattern(regexp = "CONCERN|URGENT|EMERGENCY") String level, @NotBlank @Size(min = 5, max = 1000) String concern) {}

    @Transactional
    public long escalate(EscalateForm f) {
        clinic.chart(f.patientId());
        Row p = clinic.patient(f.patientId());
        Instant now = Clock.now();
        long id = db.insert("escalations", map("patient_id", f.patientId(), "admission_id", p.lng("admissionId"), "level", f.level(), "concern", f.concern().trim(), "raised_by", Principals.userIdOrNull(), "raised_by_name", staff.actor(), "created_at", now, "updated_at", now));
        notifications.sendToOthers(NotificationEvent.PATIENT_ESCALATION, "CONCERN".equals(f.level()) ? "WARNING" : "CRITICAL", "A patient needs to be seen" + (p.str("wardName") == null ? "" : " in " + p.str("wardName")), p.str("patientNo") + (p.str("bedLabel") == null ? "" : ", bed " + p.str("bedLabel")) + ". Raised by " + staff.actor() + ".", "/hospital/clinical/patients/" + f.patientId(), null);
        return id;
    }

    @Transactional
    public void answer(long id, String answer) {
        Row e = db.require("Escalation", "SELECT * FROM escalations WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        clinic.chart(e.lng("patientId"));
        if (!"OPEN".equals(e.str("status"))) throw ApiException.conflict("ALREADY_ANSWERED", "This was already answered.");
        db.update("UPDATE escalations SET status = 'ANSWERED', answered_by_name = :by, answered_at = :now, answer = :a, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("by", staff.actor(), "now", Clock.now(), "a", answer.trim(), "id", id));
        clinic.event("ESCALATION", id, "ANSWERED", "OPEN", "ANSWERED", answer);
    }

    // ------------------------------------------------------------------ identity: numbers, consent, duplicates

    public record IdentifierForm(@NotNull @Pattern(regexp = "NIN|NHIA|HOSPITAL_NO|PASSPORT|OTHER") String kind, @NotBlank @Size(max = 80) String value) {}

    @Transactional(readOnly = true)
    public Row identity(long patientId) {
        Row p = db.require("Patient", """
                \nSELECT p.* FROM patients p WHERE p.tenant_id = :tenantId AND p.id = :p""", map("p", patientId));
        List.of("tenantId", "createdBy").forEach(p::remove);
        boolean all = Principals.can("hospital.patients.manage");
        List<Row> ids = db.list("SELECT id, kind, value FROM patient_identifiers WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY id", map("p", patientId));
        // National numbers are shown in full only to the people who register patients.
        if (!all) ids.forEach(i -> i.put("value", "•••• " + i.str("value").substring(Math.max(0, i.str("value").length() - 3))));
        p.put("identifiers", ids);
        p.put("consents", db.list("SELECT id, kind, given, given_by_name, relationship, notes, recorded_by_name, created_at FROM patient_consents WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY id DESC", map("p", patientId)));
        p.put("duplicates", db.list("""
                \nSELECT d.id, d.reasons, d.status, x.id AS other_id, x.patient_no, x.full_name, x.phone, x.date_of_birth FROM patient_duplicates d JOIN patients x ON x.tenant_id = d.tenant_id AND x.id = CASE WHEN d.patient_id = :p THEN d.other_id ELSE d.patient_id END
                 WHERE d.tenant_id = :tenantId AND :p IN (d.patient_id, d.other_id) ORDER BY d.status, d.id""", map("p", patientId)));
        return p;
    }

    @Transactional
    public long identifier(long patientId, IdentifierForm f) {
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", patientId));
        String v = f.value().trim();
        if ("NIN".equals(f.kind()) && !v.matches("\\d{11}")) throw ApiException.rule("NIN", "A NIN has 11 digits.");
        try {
            return db.insertDoc("patient_identifiers", map("patient_id", patientId, "kind", f.kind(), "value", v));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("NUMBER_IN_USE", "That number is already recorded for a patient. This may be the same person.");
        }
    }

    public record ConsentForm(@NotNull @Pattern(regexp = "TREATMENT|DATA_PROCESSING|PHOTOGRAPH|PROCEDURE|INFORMATION_SHARING|MESSAGES") String kind, boolean given, @NotBlank @Size(max = 160) String givenByName, @Size(max = 60) String relationship, @Size(max = 500) String notes) {}

    @Transactional
    public long consent(long patientId, ConsentForm f) {
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", patientId));
        return db.insert("patient_consents", map("patient_id", patientId, "kind", f.kind(), "given", f.given(), "given_by_name", f.givenByName().trim(), "relationship", Clinic.text(f.relationship()), "notes", Clinic.text(f.notes()), "recorded_by", Principals.userIdOrNull(), "recorded_by_name", staff.actor(), "created_at", Clock.now()));
    }

    /** Looks for records that may be one person: same phone, or same name and birthday. Nothing is joined by this. */
    @Transactional
    public List<Row> duplicates() {
        db.update("""
                \nINSERT INTO patient_duplicates (tenant_id, patient_id, other_id, reasons, created_at, updated_at)
                SELECT :tenantId, a.id, b.id, concat_ws(', ', CASE WHEN lower(a.full_name) = lower(b.full_name) THEN 'Same name' END, CASE WHEN a.date_of_birth = b.date_of_birth THEN 'Same date of birth' END, CASE WHEN length(regexp_replace(a.phone, '[^0-9]', '', 'g')) >= 7 AND regexp_replace(a.phone, '[^0-9]', '', 'g') = regexp_replace(b.phone, '[^0-9]', '', 'g') THEN 'Same phone' END), :now, :now
                  FROM patients a JOIN patients b ON b.tenant_id = a.tenant_id AND b.id > a.id AND b.status <> 'DUPLICATE'
                   AND ((lower(a.full_name) = lower(b.full_name) AND (a.date_of_birth = b.date_of_birth OR a.date_of_birth IS NULL OR b.date_of_birth IS NULL)) OR (a.date_of_birth = b.date_of_birth AND length(regexp_replace(a.phone, '[^0-9]', '', 'g')) >= 7 AND regexp_replace(a.phone, '[^0-9]', '', 'g') = regexp_replace(b.phone, '[^0-9]', '', 'g')))
                 WHERE a.tenant_id = :tenantId AND a.status <> 'DUPLICATE' ON CONFLICT DO NOTHING""", map("now", Clock.now()));
        return db.list("""
                \nSELECT d.id, d.reasons, d.created_at, a.id AS patient_id, a.patient_no, a.full_name, a.phone, a.date_of_birth, b.id AS other_id, b.patient_no AS other_no, b.full_name AS other_name, b.phone AS other_phone, b.date_of_birth AS other_date_of_birth
                  FROM patient_duplicates d JOIN patients a ON a.tenant_id = d.tenant_id AND a.id = d.patient_id JOIN patients b ON b.tenant_id = d.tenant_id AND b.id = d.other_id WHERE d.tenant_id = :tenantId AND d.status = 'OPEN' ORDER BY d.id""");
    }

    /** {@code keepId} is the record to go on using; null means they are different people. No visit, medicine or result is moved. */
    @Transactional
    public void resolve(long id, Long keepId, String note) {
        Row d = db.require("Possible duplicate", "SELECT * FROM patient_duplicates WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"OPEN".equals(d.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This was already decided.");
        if (note == null || note.trim().length() < 5) throw ApiException.rule("REASON_REQUIRED", "Say how you know.");
        if (keepId != null) {
            if (!keepId.equals(d.lng("patientId")) && !keepId.equals(d.lng("otherId"))) throw ApiException.badRequest("KEEP", "Choose one of the two records.");
            long drop = keepId.equals(d.lng("patientId")) ? d.lng("otherId") : d.lng("patientId");
            if (clinic.patient(drop).lng("admissionId") != null) throw ApiException.rule("STILL_ADMITTED", "The record you are closing has an open admission. Finish that first.");
            clinic.active(keepId);
            db.update("UPDATE patients SET status = 'DUPLICATE', merged_into_id = :k, updated_at = :now WHERE tenant_id = :tenantId AND id = :d", map("k", keepId, "now", Clock.now(), "d", drop));
            db.update("UPDATE patients SET merged_into_id = :k, updated_at = :now WHERE tenant_id = :tenantId AND merged_into_id = :d", map("k", keepId, "now", Clock.now(), "d", drop));
            audit.record("PATIENTS_LINKED", "PATIENT", keepId, staff.actor() + " marked patient record " + drop + " as a duplicate of " + keepId + ": " + note.trim());
        }
        db.update("UPDATE patient_duplicates SET status = :s, decided_by = :u, decided_by_name = :by, decided_at = :now, decision_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", keepId == null ? "DIFFERENT" : "SAME", "u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "n", note.trim(), "id", id));
    }

    // ------------------------------------------------------------------ settings

    @Transactional(readOnly = true)
    public List<Row> observationTypes() {
        return db.list("SELECT * FROM observation_types WHERE tenant_id = :tenantId ORDER BY sort_order, label");
    }

    public record ObservationTypeForm(@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{1,19}") String code, @NotBlank @Size(max = 80) String label, @Size(max = 20) String unit, BigDecimal minValue, BigDecimal maxValue, BigDecimal refLow, BigDecimal refHigh, @Size(max = 200) String refSource, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional
    public void observationType(ObservationTypeForm f) {
        if ((f.refLow() != null || f.refHigh() != null) && Clinic.text(f.refSource()) == null) throw ApiException.rule("SOURCE_REQUIRED", "Say where the reference range comes from.");
        db.update("""
                \nINSERT INTO observation_types (tenant_id, code, label, unit, min_value, max_value, ref_low, ref_high, ref_source, sort_order, status, created_at, updated_at) VALUES (:tenantId, :c, :l, :u, :min, :max, :lo, :hi, :src, 50, :s, :now, :now)
                ON CONFLICT (tenant_id, code) DO UPDATE SET label = :l, unit = :u, min_value = :min, max_value = :max, ref_low = :lo, ref_high = :hi, ref_source = :src, status = :s, updated_at = :now""",
                map("c", f.code(), "l", f.label().trim(), "u", Clinic.text(f.unit()), "min", f.minValue(), "max", f.maxValue(), "lo", f.refLow(), "hi", f.refHigh(), "src", Clinic.text(f.refSource()), "s", f.status() == null ? "ACTIVE" : f.status(), "now", Clock.now()));
        audit.record("OBSERVATION_TYPE", "OBSERVATION_TYPE", null, "Saved the observation " + f.label().trim());
    }

    static <T> List<T> orEmpty(List<T> l) {
        return l == null ? new ArrayList<>() : l;
    }
}
