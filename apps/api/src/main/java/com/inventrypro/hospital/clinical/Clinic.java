package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.security.RequestInfo;
import com.inventrypro.tenancy.TenantDb;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** What every clinical service shares: who may open a chart, where a patient is now, and the permanent history of a record. */
@Component
@RequiredArgsConstructor
public class Clinic {
    private final TenantDb db;
    private final Staff staff;

    /**
     * Joins for a patient alias {@code p}: the open admission (adm), the visit in progress (enc) and the latest operation of this
     * stay (thr). {@link #CATEGORY} turns them into the one word staff ask for.
     */
    public static final String NOW = """
             \nLEFT JOIN LATERAL (SELECT a.id, a.admission_no, a.ward_id, a.bed_id, a.source, a.referred_from, a.admitted_at, a.clinician_id, a.reason FROM admissions a
                                WHERE a.tenant_id = p.tenant_id AND a.patient_id = p.id AND a.status = 'ADMITTED') adm ON TRUE
             LEFT JOIN LATERAL (SELECT e.id, e.kind, e.arrival, e.referred_from, e.stage, e.stage_at, e.status, e.triage, e.complaint, e.clinician_id, e.department_id, e.arrived_at FROM encounters e
                                WHERE e.tenant_id = p.tenant_id AND e.patient_id = p.id AND e.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED') ORDER BY e.id DESC LIMIT 1) enc ON TRUE
             LEFT JOIN LATERAL (SELECT r.id, r.name, r.status, r.ended_at FROM procedures r WHERE r.tenant_id = p.tenant_id AND r.patient_id = p.id
                                  AND (r.status IN ('IN_THEATRE','RECOVERY') OR (r.status = 'COMPLETED' AND adm.id IS NOT NULL AND (r.admission_id = adm.id OR r.ended_at >= adm.admitted_at - INTERVAL '1 day'))) ORDER BY r.id DESC LIMIT 1) thr ON TRUE
             LEFT JOIN wards wd ON wd.tenant_id = p.tenant_id AND wd.id = adm.ward_id LEFT JOIN beds bd ON bd.tenant_id = p.tenant_id AND bd.id = adm.bed_id
            """;
    public static final String CATEGORY = """
            \nCASE WHEN thr.status IN ('IN_THEATRE','RECOVERY') THEN 'IN_THEATRE' WHEN adm.id IS NOT NULL AND thr.id IS NOT NULL THEN 'POST_THEATRE' WHEN adm.id IS NOT NULL THEN 'INPATIENT'
                 WHEN enc.arrival = 'EMERGENCY' OR enc.kind = 'EMERGENCY' THEN 'EMERGENCY' WHEN enc.id IS NOT NULL THEN 'OUTPATIENT' ELSE 'NOT_HERE' END""";
    public static final String NOW_COLUMNS = CATEGORY + """
             \nAS category, COALESCE(adm.referred_from, enc.referred_from) AS referred_from, (COALESCE(adm.source, '') = 'EMERGENCY' OR COALESCE(enc.arrival, '') = 'EMERGENCY') AS came_as_emergency,
             adm.id AS admission_id, adm.admission_no, adm.admitted_at, adm.reason AS admission_reason, wd.name AS ward_name, bd.label AS bed_label, thr.name AS procedure_name, enc.id AS encounter_id, enc.stage""";

    public Row patient(long id) {
        return db.require("Patient", """
                \nSELECT p.id, p.patient_no, p.full_name, p.sex, p.date_of_birth, p.phone, p.email, p.blood_group, p.allergies, p.status, p.photo_file_id,
                """ + NOW_COLUMNS + " FROM patients p" + NOW + " WHERE p.tenant_id = :tenantId AND p.id = :id", map("id", id));
    }

    public Row active(long patientId) {
        Row p = patient(patientId);
        if ("DUPLICATE".equals(p.str("status"))) throw ApiException.rule("DUPLICATE_RECORD", "This record was marked as a duplicate. Use the patient's main record.");
        if (!"ACTIVE".equals(p.str("status"))) throw ApiException.rule("PATIENT_INACTIVE", p.str("fullName") + "'s record is not active.");
        return p;
    }

    // ------------------------------------------------------------------ history

    public void event(String type, long id, String action, String from, String to, String note) {
        db.insert("record_events", map("entity_type", type, "entity_id", id, "action", action, "from_status", from, "to_status", to, "note", cut(note, 1000), "user_id", Principals.userIdOrNull(), "user_name", staff.actor(),
                "created_at", Clock.now()));
    }

    public List<Row> events(String type, long id) {
        return db.list("SELECT action, from_status, to_status, note, user_name, created_at FROM record_events WHERE tenant_id = :tenantId AND entity_type = :t AND entity_id = :id ORDER BY id", map("t", type, "id", id));
    }

    public static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    public static String text(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ------------------------------------------------------------------ people

    public String actor() {
        return staff.actor();
    }

    public Long employee() {
        return staff.me().map(e -> e.lng("id")).orElse(null);
    }

    public Row person(long employeeId) {
        Row e = db.require("Staff member", "SELECT id, full_name, user_id, department_id, status FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", employeeId));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is no longer active.");
        return e;
    }

    // ------------------------------------------------------------------ who may open a chart

    /**
     * Why a patient {@code p} is in the signed-in person's care, as SQL. One rule for opening a chart and for every list, so nobody
     * is shown a patient they could not open. Use with {@link #reader(Map)}.
     */
    public static final String BASIS = """
             \n(CASE
                  WHEN EXISTS (SELECT 1 FROM patient_assignments x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.employee_id = :rdE AND x.ended_at IS NULL) THEN 'ASSIGNED'
                  WHEN EXISTS (SELECT 1 FROM encounters x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.clinician_id = :rdE AND x.status <> 'CANCELLED') THEN 'THEIR_PATIENT'
                  WHEN EXISTS (SELECT 1 FROM admissions x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.clinician_id = :rdE) THEN 'THEIR_PATIENT'
                  WHEN EXISTS (SELECT 1 FROM procedures x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.surgeon_id = :rdE AND x.status <> 'CANCELLED') THEN 'THEIR_PATIENT'
                  WHEN EXISTS (SELECT 1 FROM pregnancies x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.clinician_id = :rdE) THEN 'THEIR_PATIENT'
                  WHEN EXISTS (SELECT 1 FROM fertility_files x WHERE x.tenant_id = p.tenant_id AND p.id IN (x.patient_id, x.partner_id) AND x.consultant_id = :rdE) THEN 'THEIR_PATIENT'
                  WHEN :rdDoctor AND EXISTS (SELECT 1 FROM clinical_notes x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.author_id = :rdU) THEN 'THEIR_PATIENT'
                  WHEN EXISTS (SELECT 1 FROM appointments x JOIN doctor_profiles d ON d.tenant_id = x.tenant_id AND d.id = x.doctor_id WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND (d.employee_id = :rdE OR (:rdDoctor AND x.created_by = :rdU)) AND x.status NOT IN ('CANCELLED','NO_SHOW')) THEN 'APPOINTMENT'
                  WHEN :rdDoctor AND p.created_by = :rdU THEN 'REGISTERED'
                  WHEN (:rdNurse OR :rdDoctor) AND EXISTS (SELECT 1 FROM admissions x JOIN wards w ON w.tenant_id = x.tenant_id AND w.id = x.ward_id WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.status = 'ADMITTED'
                         AND ((:rdNurse AND w.department_id = :rdD) OR EXISTS (SELECT 1 FROM ward_assignments a WHERE a.tenant_id = w.tenant_id AND a.ward_id = w.id AND a.employee_id = :rdE AND a.from_date <= :rdToday AND (a.to_date IS NULL OR a.to_date >= :rdToday)))) THEN 'WARD'
                  WHEN (:rdNurse OR :rdDoctor) AND EXISTS (SELECT 1 FROM procedures x JOIN wards w ON w.tenant_id = x.tenant_id AND w.id = x.theatre_id WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.status IN ('SCHEDULED','IN_THEATRE','RECOVERY')
                         AND ((:rdNurse AND w.department_id = :rdD) OR EXISTS (SELECT 1 FROM ward_assignments a WHERE a.tenant_id = w.tenant_id AND a.ward_id = w.id AND a.employee_id = :rdE AND a.from_date <= :rdToday AND (a.to_date IS NULL OR a.to_date >= :rdToday)))) THEN 'THEATRE'
                  WHEN EXISTS (SELECT 1 FROM encounters x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED')
                         AND ((:rdNurse AND x.stage IN ('VITALS','DOCTOR','TESTS')) OR (:rdDoctor AND x.clinician_id IS NULL AND x.stage <> 'FRONT_DESK'))) THEN 'IN_THE_QUEUE'
                  WHEN EXISTS (SELECT 1 FROM patient_access_grants g WHERE g.tenant_id = p.tenant_id AND g.patient_id = p.id AND g.user_id = :rdU AND g.expires_at > :rdNow) THEN 'EMERGENCY_ACCESS'
                  WHEN :rdOwner THEN 'OWNER'
                  WHEN NOT (SELECT h.restrict_charts FROM hospital_profiles h WHERE h.tenant_id = p.tenant_id) THEN 'OPEN_POLICY' END)""";

    public Map<String, Object> reader(Map<String, Object> m) {
        AuthPrincipal me = Principals.current().orElse(null);
        Row e = me == null ? null : staff.me().orElse(null);
        m.put("rdE", e == null ? 0L : e.lng("id"));
        m.put("rdD", e == null || e.lng("departmentId") == null ? 0L : e.lng("departmentId"));
        m.put("rdU", me == null || me.userId() == null ? 0L : me.userId());
        m.put("rdNurse", me != null && !me.owner() && me.can("clinical.nursing"));
        m.put("rdDoctor", me != null && !me.owner() && me.can("clinical.consult"));
        m.put("rdOwner", me != null && me.owner());
        m.put("rdNow", Clock.now());
        m.put("rdToday", staff.today());
        return m;
    }

    /** Doctors and nurses are shown only their own patients. The owner, and the people who give patients to doctors, see everybody. */
    public boolean limited() {
        AuthPrincipal me = Principals.current().orElse(null);
        return me != null && me.type() == AuthPrincipal.Type.USER && !me.owner() && me.can("clinical.chart") && !me.can("clinical.assign");
    }

    /** SQL limiting a patient alias {@code p} to the reader's own patients. Always use with {@link #reader(Map)}. */
    public String only() {
        return limited() ? " AND " + BASIS + " IS NOT NULL" : "";
    }

    /** Why the signed-in person may open this patient's chart, or null. */
    public String basis(long patientId) {
        AuthPrincipal me = Principals.current().orElse(null);
        if (me == null) return "SYSTEM";
        if (me.type() != AuthPrincipal.Type.USER || !me.can("clinical.chart")) return null;
        return db.one("SELECT " + BASIS + " AS basis FROM patients p WHERE p.tenant_id = :tenantId AND p.id = :id", reader(map("id", patientId))).map(r -> r.str("basis")).orElse(null);
    }

    /** What somebody else wrote stays as they wrote it, for everybody including the owner. */
    public void mine(Long author, String what) {
        if (!Objects.equals(author, Principals.userIdOrNull())) throw ApiException.forbidden("NOT_YOURS", "Only the person who wrote this " + what + " can change it. Add your own instead.");
    }

    /** Refuses unless the reader cares for this patient, and keeps a record that the chart was opened. */
    public void chart(long patientId) {
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", patientId));
        String basis = basis(patientId);
        if (basis == null) {
            if (!Principals.can("clinical.chart") || Principals.current().map(p -> p.type() != AuthPrincipal.Type.USER).orElse(false)) throw ApiException.forbidden("NOT_PERMITTED", "Your role does not open clinical records.");
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "CHART_RESTRICTED", "This patient is not under your care. In an emergency you can open the record by giving a reason, which is reviewed afterwards.", map("patientId", patientId));
        }
        opened(patientId, basis);
    }

    /** Lists of patients under one kind of care are for people who open charts, and for the fertility laboratory where it is involved. */
    public void clinician(boolean laboratoryToo) {
        if (!Principals.can("clinical.chart") && !(laboratoryToo && Principals.can("fertility.lab"))) throw ApiException.forbidden("NOT_PERMITTED", "Your role does not open clinical records.");
    }

    /** Keeps a permanent record that somebody read this patient's record, and why they could. */
    public void opened(long patientId, String basis) {
        Long user = Principals.userIdOrNull();
        if (user == null) return;
        Instant now = Clock.now();
        if (db.count("SELECT COUNT(*) FROM patient_access_log WHERE tenant_id = :tenantId AND patient_id = :p AND user_id = :u AND basis = :b AND created_at > :since", map("p", patientId, "u", user, "b", basis, "since", now.minus(Duration.ofMinutes(15)))) == 0) {
            db.insert("patient_access_log", map("patient_id", patientId, "user_id", user, "user_name", staff.actor(), "basis", basis, "ip_address", RequestInfo.current().ip(), "created_at", now));
        }
    }

    // ------------------------------------------------------------------ stores

    /** Stores the signed-in person works from: their department's, their wards', or all for people who run the stores. */
    public List<Row> stores() {
        Row e = staff.me().orElse(null);
        return db.list("""
                \nSELECT w.id, w.name, w.branch_id, w.department_id, d.name AS department_name, (SELECT k.id FROM wards k WHERE k.tenant_id = w.tenant_id AND k.warehouse_id = w.id AND k.status = 'ACTIVE' ORDER BY k.id LIMIT 1) AS ward_id,
                       (SELECT k.kind FROM wards k WHERE k.tenant_id = w.tenant_id AND k.warehouse_id = w.id AND k.status = 'ACTIVE' ORDER BY k.id LIMIT 1) AS ward_kind
                  FROM warehouses w LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id
                 WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' AND (:all OR w.department_id = :d OR EXISTS (SELECT 1 FROM wards k JOIN ward_assignments a ON a.tenant_id = k.tenant_id AND a.ward_id = k.id
                       WHERE k.tenant_id = w.tenant_id AND k.warehouse_id = w.id AND a.employee_id = :e AND a.from_date <= :today AND (a.to_date IS NULL OR a.to_date >= :today)))""" + com.inventrypro.common.BranchScope.clause("w.branch_id") + " ORDER BY w.name",
                com.inventrypro.common.BranchScope.params(map("all", Principals.isSystem() || Principals.can("hospital.stock.manage") || Principals.can("hospital.stock.issue") || Principals.can("accountability.settings"), "d", e == null || e.lng("departmentId") == null ? 0L : e.lng("departmentId"),
                        "e", e == null ? 0L : e.lng("id"), "today", staff.today())));
    }

    public Row store(long id) {
        return stores().stream().filter(s -> s.lng("id") == id).findFirst().orElseThrow(() -> ApiException.forbidden("NOT_YOUR_STORE", "That store does not belong to your department or ward."));
    }

    public LocalDate today() {
        return staff.today();
    }

    public Instant at(LocalDate d, java.time.LocalTime t) {
        return d.atTime(t).atZone(staff.zone()).toInstant();
    }

    public java.time.ZoneId zone() {
        return staff.zone();
    }

    /** Accounts of the people looking after a ward today. */
    public List<Long> wardNurses(Long wardId) {
        if (wardId == null) return List.of();
        return db.list("""
                \nSELECT DISTINCT u.id FROM ward_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id AND e.status = 'ACTIVE' JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id AND u.status = 'ACTIVE'
                 WHERE a.tenant_id = :tenantId AND a.ward_id = :w AND a.from_date <= :d AND (a.to_date IS NULL OR a.to_date >= :d)""", map("w", wardId, "d", staff.today())).stream().map(r -> r.lng("id")).toList();
    }
}
