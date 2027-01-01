package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Imaging, procedures, referrals and anything else a doctor asks another team to do. */
@Service
@RequiredArgsConstructor
public class OrderService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Numbers numbers;
    private final MedicationService medicines;
    private final NotificationService notifications;
    private final AuditService audit;

    public record OrderForm(@NotNull @Pattern(regexp = "IMAGING|PROCEDURE|REFERRAL|OTHER") String kind, @NotBlank @Size(max = 255) String title, @Pattern(regexp = "ROUTINE|URGENT|STAT") String priority, Long departmentId, @Size(max = 500) String indication, @Size(max = 1000) String instructions) {}

    @Transactional
    public DocRef place(long patientId, Long encounterId, OrderForm f) {
        clinic.chart(patientId);
        return create(clinic.active(patientId), encounterId, f.kind(), f.title().trim(), f.priority(), f.departmentId(), f.indication(), f.instructions());
    }

    DocRef create(Row patient, Long encounterId, String kind, String title, String priority, Long departmentId, String indication, String instructions) {
        if (encounterId != null && db.count("SELECT COUNT(*) FROM encounters WHERE tenant_id = :tenantId AND id = :e AND patient_id = :p", map("e", encounterId, "p", patient.lng("id"))) == 0) throw ApiException.rule("WRONG_PATIENT", "That visit belongs to another patient.");
        Row me = staff.me().orElse(null);
        Long branch = db.require("Branch", "SELECT COALESCE((SELECT e.branch_id FROM encounters e WHERE e.tenant_id = :tenantId AND e.id = :e), (SELECT a.branch_id FROM admissions a WHERE a.tenant_id = :tenantId AND a.id = :a), (SELECT MIN(b.id) FROM branches b WHERE b.tenant_id = :tenantId AND b.status = 'ACTIVE')) AS id",
                map("e", encounterId, "a", patient.lng("admissionId"))).lng("id");
        String no = numbers.next(DocType.CLINICAL_ORDER);
        long id = db.insertDoc("clinical_orders", map("order_no", no, "kind", kind, "patient_id", patient.lng("id"), "encounter_id", encounterId, "admission_id", patient.lng("admissionId"), "department_id", departmentId, "branch_id", branch, "clinician_id", me == null ? null : me.lng("id"),
                "clinician_user_id", Principals.userIdOrNull(), "clinician_name", staff.actor(), "priority", priority == null ? "ROUTINE" : priority, "title", Clinic.cut(title, 255), "indication", Clinic.text(indication), "instructions", Clinic.text(instructions), "inpatient", patient.lng("admissionId") != null, "status", "PENDING", "ordered_at", Clock.now()));
        clinic.event("ORDER", id, "ORDERED", null, "PENDING", null);
        audit.record("ORDERED", "ORDER", id, staff.actor() + " ordered " + kind.toLowerCase() + " for " + patient.str("patientNo") + ". " + no, branch, null);
        if (!"LAB".equals(kind)) {
            medicines.remember(kind, title, null);
            notifications.sendToOthers(NotificationEvent.SERVICE_ORDER_NEW, "STAT".equals(priority) ? "WARNING" : "INFO", "New request " + no, "From " + staff.actor() + ".", "/hospital/clinical/services?open=" + id, branch);
        }
        return new DocRef(id, no);
    }

    @Transactional(readOnly = true)
    public List<Row> queue(String view) {
        return db.list("""
                \nSELECT o.id, o.order_no, o.kind, o.title, o.priority, o.status, o.status_note, o.indication, o.instructions, o.ordered_at, o.clinician_name, o.inpatient, p.id AS patient_id, p.patient_no, p.full_name AS patient_name, p.sex, p.date_of_birth, d.name AS department_name, r.findings, r.conclusion, r.author_name AS reported_by, r.version_no
                  FROM clinical_orders o JOIN patients p ON p.tenant_id = o.tenant_id AND p.id = o.patient_id LEFT JOIN departments d ON d.tenant_id = o.tenant_id AND d.id = o.department_id
                  LEFT JOIN LATERAL (SELECT * FROM order_reports z WHERE z.tenant_id = o.tenant_id AND z.order_id = o.id ORDER BY z.version_no DESC LIMIT 1) r ON TRUE
                 WHERE o.tenant_id = :tenantId AND o.kind NOT IN ('MEDICATION','LAB') AND (:view = 'ALL' OR (o.status IN ('PENDING','ACCEPTED','IN_PROGRESS')) = (:view = 'WAITING'))""" + BranchScope.clause("o.branch_id") + " ORDER BY CASE o.priority WHEN 'STAT' THEN 0 WHEN 'URGENT' THEN 1 ELSE 2 END, o.id DESC LIMIT 200",
                BranchScope.params(map("view", view == null ? "WAITING" : view)));
    }

    /** ACCEPT, START, REJECT or CANCEL. */
    @Transactional
    public void act(long id, String action, String note) {
        Row o = order(id);
        if (!List.of("PENDING", "ACCEPTED", "IN_PROGRESS").contains(o.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This request is closed.");
        boolean stops = List.of("REJECT", "CANCEL").contains(action);
        if (stops && (Clinic.text(note) == null || note.trim().length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        if ("CANCEL".equals(action)) {
            clinic.chart(o.lng("patientId"));
            clinic.mine(o.lng("clinicianUserId"), "request");
        }
        else if (!Principals.can("clinical.reports")) throw ApiException.forbidden("NOT_PERMITTED", "Your role does not carry out requests.");
        String to = switch (action) {
            case "ACCEPT" -> "ACCEPTED";
            case "START" -> "IN_PROGRESS";
            case "REJECT" -> "REJECTED";
            default -> "CANCELLED";
        };
        db.update("UPDATE clinical_orders SET status = :s, status_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "n", Clinic.text(note), "now", Clock.now(), "id", id));
        clinic.event("ORDER", id, action, o.str("status"), to, note);
        if ("REJECT".equals(action)) tell(o, "WARNING", "A request was not accepted");
    }

    @Transactional
    public void report(long id, String findings, String conclusion, String reason) {
        Row o = order(id);
        if (List.of("REJECTED", "CANCELLED").contains(o.str("status"))) throw ApiException.rule("ORDER_CLOSED", "This request was closed without being done.");
        int v = (int) db.count("SELECT COUNT(*) FROM order_reports WHERE tenant_id = :tenantId AND order_id = :id", map("id", id)) + 1;
        if (v > 1 && (reason == null || reason.trim().length() < 5)) throw ApiException.rule("REASON_REQUIRED", "Say why the report is being changed. The first one is kept.");
        db.insert("order_reports", map("order_id", id, "version_no", v, "findings", findings.trim(), "conclusion", Clinic.text(conclusion), "reason", Clinic.text(reason), "author_id", Principals.userIdOrNull(), "author_name", staff.actor(), "created_at", Clock.now()));
        db.update("UPDATE clinical_orders SET status = 'RESULT_AVAILABLE', completed_at = COALESCE(completed_at, :now), reviewed_at = NULL, reviewed_by_name = NULL, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        clinic.event("ORDER", id, v == 1 ? "REPORTED" : "REPORT_AMENDED", o.str("status"), "RESULT_AVAILABLE", reason);
        tell(o, "SUCCESS", v == 1 ? "A report is ready" : "A report was amended");
        back(o.lng("encounterId"));
    }

    /** The doctor has read a result or report. */
    @Transactional
    public void review(long id) {
        Row o = order(id);
        clinic.chart(o.lng("patientId"));
        if (!"RESULT_AVAILABLE".equals(o.str("status"))) throw ApiException.rule("NO_RESULT", "There is no new result to review.");
        db.update("UPDATE clinical_orders SET status = 'COMPLETED', reviewed_at = :now, reviewed_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "by", staff.actor(), "id", id));
        clinic.event("ORDER", id, "REVIEWED", "RESULT_AVAILABLE", "COMPLETED", null);
    }

    /** Results the signed-in doctor has not read yet. */
    @Transactional(readOnly = true)
    public List<Row> unread() {
        return db.list("""
                \nSELECT o.id, o.order_no, o.kind, o.title, o.completed_at, p.id AS patient_id, p.patient_no, p.full_name AS patient_name, EXISTS (SELECT 1 FROM lab_items i JOIN lab_results r ON r.tenant_id = i.tenant_id AND r.item_id = i.id WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id AND r.abnormal AND r.verified_at IS NOT NULL) AS abnormal
                  FROM clinical_orders o JOIN patients p ON p.tenant_id = o.tenant_id AND p.id = o.patient_id WHERE o.tenant_id = :tenantId AND o.status = 'RESULT_AVAILABLE' AND o.clinician_user_id = :u ORDER BY abnormal DESC, o.completed_at LIMIT 100""", map("u", Principals.userIdOrNull()));
    }

    Row order(long id) {
        return db.require("Request", "SELECT * FROM clinical_orders WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    void tell(Row order, String severity, String title) {
        if (order.lng("clinicianUserId") != null) notifications.sendTo(List.of(order.lng("clinicianUserId")), NotificationEvent.RESULT_READY, severity, title, order.str("orderNo") + ", from " + staff.actor() + ".", "/hospital/clinical/patients/" + order.lng("patientId"), null);
    }

    /** Once nothing is outstanding, a patient waiting for results goes back to the doctor's queue. */
    void back(Long encounterId) {
        if (encounterId == null) return;
        Map<String, Object> p = map("e", encounterId, "now", Clock.now());
        if (db.update("""
                \nUPDATE encounters e SET stage = 'DOCTOR', stage_at = :now, status = 'AWAITING_REVIEW', updated_at = :now WHERE e.tenant_id = :tenantId AND e.id = :e AND e.stage = 'TESTS'
                   AND NOT EXISTS (SELECT 1 FROM clinical_orders o WHERE o.tenant_id = e.tenant_id AND o.encounter_id = e.id AND o.kind IN ('LAB','IMAGING') AND o.status IN ('PENDING','ACCEPTED','IN_PROGRESS'))""", p) > 0) {
            clinic.event("VISIT", encounterId, "RESULTS_READY", "TESTS", "DOCTOR", null);
        }
    }
}
