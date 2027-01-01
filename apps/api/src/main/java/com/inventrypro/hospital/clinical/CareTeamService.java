package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who a patient has been given to. The front desk, an administrator or the owner gives a patient to a doctor or nurse; a doctor may
 * hand over a patient of their own. From then on that person sees the whole record. Nothing here is ever deleted.
 */
@Service
@RequiredArgsConstructor
public class CareTeamService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final NotificationService notifications;
    private final AuditService audit;

    /** {@code instead}: the people who had the patient in the same capacity no longer do. */
    public record AssignForm(@NotNull Long employeeId, @NotNull @Pattern(regexp = "DOCTOR|NURSE") String kind, boolean instead, @Size(max = 500) String reason) {}

    private void allowed(long patientId, boolean write) {
        if (Principals.can("clinical.assign") || (!write && Principals.can("hospital.patients.manage") && !clinic.limited())) return;
        String basis = clinic.basis(patientId);
        // Somebody who only broke the glass, or only has the patient in a shared queue, has no patient to hand over.
        if (basis == null || (write && (!Principals.can("clinical.consult") || List.of("EMERGENCY_ACCESS", "IN_THE_QUEUE", "OPEN_POLICY").contains(basis)))) throw ApiException.forbidden("NOT_YOUR_PATIENT", "Ask the front desk or an administrator to give this patient to a colleague.");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> team(long patientId) {
        allowed(patientId, false);
        List<Row> all = db.list("""
                \nSELECT a.id, a.kind, a.employee_id, e.full_name, e.job_title, d.name AS department_name, a.reason, a.assigned_by_name, a.created_at, a.ended_at, a.ended_by_name FROM patient_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id
                  LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id WHERE a.tenant_id = :tenantId AND a.patient_id = :p ORDER BY a.id DESC LIMIT 100""", map("p", patientId));
        Row now = db.one("""
                \nSELECT v.full_name AS visit_doctor, w.full_name AS ward_doctor FROM patients p LEFT JOIN LATERAL (SELECT clinician_id FROM encounters x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED') ORDER BY x.id DESC LIMIT 1) e ON TRUE
                  LEFT JOIN admissions a ON a.tenant_id = p.tenant_id AND a.patient_id = p.id AND a.status = 'ADMITTED' LEFT JOIN employees v ON v.tenant_id = p.tenant_id AND v.id = e.clinician_id LEFT JOIN employees w ON w.tenant_id = p.tenant_id AND w.id = a.clinician_id
                 WHERE p.tenant_id = :tenantId AND p.id = :p""", map("p", patientId)).orElseThrow(() -> ApiException.notFound("Patient"));
        boolean hand = true;
        try {
            allowed(patientId, true);
        } catch (ApiException e) {
            hand = false;
        }
        return map("current", all.stream().filter(r -> r.get("endedAt") == null).toList(), "past", all.stream().filter(r -> r.get("endedAt") != null).toList(), "visitDoctor", now.str("visitDoctor"), "wardDoctor", now.str("wardDoctor"), "mayAssign", hand);
    }

    @Transactional
    public long assign(long patientId, AssignForm f) {
        allowed(patientId, true);
        Row p = clinic.patient(patientId);
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", patientId));
        String needs = "DOCTOR".equals(f.kind()) ? "clinical.consult" : "clinical.nursing";
        Row e = db.require("Staff member", """
                \nSELECT e.id, e.full_name, e.user_id, e.status, COALESCE(u.is_owner, FALSE) OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id WHERE ur.tenant_id = e.tenant_id AND ur.user_id = e.user_id AND rp.permission_code = :c) AS fit
                  FROM employees e LEFT JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id WHERE e.tenant_id = :tenantId AND e.id = :id""", map("id", f.employeeId(), "c", needs));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not at work.");
        if (!e.bool("fit")) throw ApiException.rule("NOT_CLINICAL", e.str("fullName") + " does not have a " + f.kind().toLowerCase() + "'s access.");
        String reason = Clinic.text(f.reason());
        if (f.instead()) {
            for (Row a : db.list("SELECT id, employee_id FROM patient_assignments WHERE tenant_id = :tenantId AND patient_id = :p AND kind = :k AND ended_at IS NULL AND employee_id <> :e", map("p", patientId, "k", f.kind(), "e", f.employeeId()))) finish(a.lng("id"));
        }
        Row held = db.one("SELECT id FROM patient_assignments WHERE tenant_id = :tenantId AND patient_id = :p AND employee_id = :e AND ended_at IS NULL", map("p", patientId, "e", f.employeeId())).orElse(null);
        long id = held != null ? held.lng("id") : db.insertDoc("patient_assignments", map("patient_id", patientId, "employee_id", f.employeeId(), "kind", f.kind(), "reason", reason, "assigned_by_name", staff.actor()));
        if ("DOCTOR".equals(f.kind()) && (f.instead() || p.lng("admissionId") != null || p.lng("encounterId") != null)) {
            // A visit another doctor is in the middle of stays theirs; one still waiting, and the stay on the ward, move with the patient.
            db.update("UPDATE encounters SET clinician_id = :e, updated_at = :now WHERE tenant_id = :tenantId AND patient_id = :p AND status NOT IN ('COMPLETED','CANCELLED') AND stage <> 'WITH_DOCTOR' AND (:i OR clinician_id IS NULL)", map("e", f.employeeId(), "now", Clock.now(), "p", patientId, "i", f.instead()));
            db.update("UPDATE admissions SET clinician_id = :e, updated_at = :now WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'ADMITTED' AND (:i OR clinician_id IS NULL)", map("e", f.employeeId(), "now", Clock.now(), "p", patientId, "i", f.instead()));
        }
        String what = staff.actor() + (f.instead() ? " moved " : " gave ") + p.str("patientNo") + " to " + e.str("fullName") + (reason == null ? "" : ": " + reason);
        clinic.event("CARE_TEAM", patientId, f.instead() ? "REASSIGNED" : "ASSIGNED", null, null, what);
        audit.record("PATIENT_ASSIGNED", "PATIENT", patientId, what);
        if (e.lng("userId") != null && !Objects.equals(e.lng("userId"), Principals.userIdOrNull())) notifications.sendTo(List.of(e.lng("userId")), NotificationEvent.APPOINTMENT_MINE, "INFO", "A patient was given to you", p.str("patientNo") + ", by " + staff.actor() + ".", "/hospital/clinical/patients/" + patientId, null);
        return id;
    }

    private void finish(long id) {
        db.update("UPDATE patient_assignments SET ended_at = :now, ended_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND ended_at IS NULL", map("now", Clock.now(), "by", staff.actor(), "id", id));
    }

    @Transactional
    public void end(long id, String reason) {
        Row a = db.require("Assignment", "SELECT a.*, e.full_name, p.patient_no FROM patient_assignments a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id WHERE a.tenant_id = :tenantId AND a.id = :id", map("id", id));
        allowed(a.lng("patientId"), true);
        if (a.get("endedAt") != null) throw ApiException.conflict("ALREADY_ENDED", "That has already ended.");
        finish(id);
        String what = staff.actor() + " took " + a.str("patientNo") + " off " + a.str("fullName") + "'s patients" + (Clinic.text(reason) == null ? "" : ": " + reason.trim());
        clinic.event("CARE_TEAM", a.lng("patientId"), "ENDED", null, null, what);
        audit.record("PATIENT_UNASSIGNED", "PATIENT", a.lng("patientId"), what);
    }
}
