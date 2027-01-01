package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.documents.LetterheadImages;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Files attached to staff, suppliers, requests, patients, test reports, stock reports and explanations. Who may open one follows the record it is on. */
@Service
@RequiredArgsConstructor
public class AttachmentService {
    public static final String CATEGORY = "HOSPITAL_DOC";
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    private final TenantDb db;
    private final StoredFileService files;
    private final Staff staff;
    private final AuditService audit;
    private final Clinic clinic;

    public record Download(byte[] bytes, String name, String contentType) {}

    /** Writes too: opening a patient's papers is kept in the record of who read the chart. */
    @Transactional
    public List<Row> list(String type, long entityId) {
        require(type, entityId, false);
        return db.list("""
                SELECT d.id, d.title, d.expires_on, d.imported_from, d.created_at, f.original_name, f.content_type, f.size_bytes, u.full_name AS created_by_name
                  FROM hospital_documents d JOIN stored_files f ON f.tenant_id = d.tenant_id AND f.id = d.file_id
                  LEFT JOIN users u ON u.tenant_id = d.tenant_id AND u.id = d.created_by
                 WHERE d.tenant_id = :tenantId AND d.entity_type = :t AND d.entity_id = :e AND d.removed_at IS NULL ORDER BY d.id DESC""", map("t", type, "e", entityId));
    }

    @Transactional
    public long add(String type, long entityId, String title, LocalDate expiresOn, String name, byte[] bytes) {
        require(type, entityId, true);
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw ApiException.rule("FILE_TOO_LARGE", "Attach a file of up to 4 MB.");
        // The type comes from the content, never from the file name.
        String image = LetterheadImages.sniff(bytes);
        boolean pdf = bytes.length > 5 && new String(bytes, 0, 5, StandardCharsets.ISO_8859_1).equals("%PDF-");
        if (image == null && !pdf) throw ApiException.rule("UNSUPPORTED_FILE", "Attach a PDF, PNG, JPG or WebP file.");
        String ext = pdf ? "pdf" : "jpeg".equals(image) ? "jpg" : image;
        var f = files.save(CATEGORY, name, pdf ? "application/pdf" : "image/" + image, ext, bytes);
        String label = title == null || title.isBlank() ? (name == null ? "Document" : name) : title.trim();
        long id = db.insertDoc("hospital_documents", map("entity_type", type, "entity_id", entityId, "file_id", f.id(), "title", label.length() > 160 ? label.substring(0, 160) : label, "expires_on", expiresOn));
        audit.record("DOCUMENT_ADDED", type, entityId, "Attached " + label);
        return id;
    }

    /** Writes too: opening a patient's papers is kept in the record of who read the chart. */
    @Transactional
    public Download read(long id) {
        Row d = find(id);
        require(d.str("entityType"), d.lng("entityId"), false);
        Row f = files.find(d.lng("fileId"), CATEGORY);
        return new Download(files.read(d.lng("fileId"), CATEGORY), f.str("originalName"), f.str("contentType"));
    }

    /** Hides an attachment. The entry stays in the activity log and the file is deleted. */
    @Transactional
    public void remove(long id) {
        Row d = find(id);
        require(d.str("entityType"), d.lng("entityId"), true);
        db.update("UPDATE hospital_documents SET removed_at = :now, removed_by = :u, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("now", Clock.now(), "u", Principals.userIdOrNull(), "id", id));
        files.delete(d.lng("fileId"));
        audit.record("DOCUMENT_REMOVED", d.str("entityType"), d.lng("entityId"), "Removed the attachment " + d.str("title"));
    }

    private Row find(long id) {
        return db.require("Document", "SELECT * FROM hospital_documents WHERE tenant_id = :tenantId AND id = :id AND removed_at IS NULL", map("id", id));
    }

    private void require(String type, long id, boolean write) {
        Long user = Principals.userIdOrNull();
        boolean ok;
        switch (type) {
            case "EMPLOYEE" -> {
                Row e = db.require("Staff member", "SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                ok = Principals.can("hospital.staff.manage") || (!write && user != null && Objects.equals(user, e.lng("userId")));
            }
            case "SUPPLIER" -> {
                db.require("Supplier", "SELECT id FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                ok = Principals.can(write ? "suppliers.manage" : "suppliers.view");
            }
            case "LEAVE" -> {
                Row l = db.require("Leave request", "SELECT l.status, l.employee_id, e.user_id FROM leave_requests l JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id WHERE l.tenant_id = :tenantId AND l.id = :id", map("id", id));
                boolean own = Objects.equals(user, l.lng("userId"));
                if (write && !"PENDING".equals(l.str("status"))) throw ApiException.rule("ALREADY_DECIDED", "This request has been decided, so its attachments are fixed.");
                if (!own) staff.visible(l.lng("employeeId"));
                ok = own || Principals.can("hospital.leave.manage") || (!write && Principals.can("hospital.leave.approve"));
            }
            case "REQUISITION", "EXPENSE_REQUEST" -> {
                String table = "REQUISITION".equals(type) ? "purchase_requisitions" : "expense_requests";
                Row r = db.require("Request", "SELECT status, created_by FROM " + table + " WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                boolean own = Objects.equals(user, r.lng("createdBy"));
                boolean open = List.of("DRAFT", "SUBMITTED", "RETURNED").contains(r.str("status"));
                if (write && !open && !Principals.can("hospital.quotations.manage")) throw ApiException.rule("ALREADY_DECIDED", "This request has been decided, so its attachments are fixed.");
                ok = own || ("REQUISITION".equals(type) ? Principals.can("hospital.quotations.manage") : Principals.can("hospital.expenses.pay"))
                        || (!write && (Principals.can("REQUISITION".equals(type) ? "hospital.procurement.view_all" : "expenses.view") || approver(type, id, user)));
            }
            // Clinical papers follow the chart: only those caring for the patient, and the opening is recorded.
            case "PATIENT" -> {
                clinic.chart(id);
                ok = true;
            }
            case "ORDER" -> {
                Row o = db.require("Order", "SELECT patient_id, kind FROM clinical_orders WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                ok = Principals.can("clinical.reports") && !"MEDICATION".equals(o.str("kind"));
                if (!ok && !write) {
                    clinic.chart(o.lng("patientId"));
                    ok = true;
                }
            }
            case "DAY_REPORT" -> {
                Row r = db.require("Report", "SELECT status, warehouse_id FROM day_reports WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                if (write && !"DRAFT".equals(r.str("status"))) throw ApiException.rule("ALREADY_SUBMITTED", "This report has been submitted, so its attachments are fixed.");
                ok = !write && Principals.can("accountability.review");
                if (!ok && Principals.can("accountability.report")) {
                    clinic.store(r.lng("warehouseId"));
                    ok = true;
                }
            }
            case "EXPLANATION" -> {
                Row x = db.require("Explanation", "SELECT x.status, e.user_id FROM variance_explanations x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND x.id = :id", map("id", id));
                boolean own = user != null && Objects.equals(user, x.lng("userId"));
                if (write && own && !"REQUESTED".equals(x.str("status"))) throw ApiException.rule("ALREADY_ANSWERED", "You have answered, so your evidence is fixed.");
                ok = own || (!write && Principals.can("accountability.review"));
            }
            default -> throw ApiException.badRequest("DOCUMENT_TYPE", "Files cannot be attached to that.");
        }
        if (!ok) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot " + (write ? "change" : "open") + " these documents.");
    }

    /** Anybody who has acted on the request, been given it, or holds a role that approves one of its stages. */
    private boolean approver(String type, long id, Long user) {
        if (user == null) return false;
        return db.count("""
                SELECT COUNT(*) FROM approval_requests r JOIN approval_request_stages s ON s.tenant_id = r.tenant_id AND s.request_id = r.id
                  JOIN approval_workflow_stages w ON w.tenant_id = s.tenant_id AND w.id = s.stage_id
                 WHERE r.tenant_id = :tenantId AND r.document_type = :t AND r.document_id = :id AND (
                       w.user_id = :u OR w.escalate_user_id = :u
                    OR EXISTS (SELECT 1 FROM user_roles ur WHERE ur.tenant_id = w.tenant_id AND ur.user_id = :u AND ur.role_id IN (w.role_id, w.escalate_role_id))
                    OR EXISTS (SELECT 1 FROM approval_delegations g WHERE g.tenant_id = s.tenant_id AND g.request_stage_id = s.id AND g.to_user_id = :u)
                    OR EXISTS (SELECT 1 FROM departments d JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.head_employee_id
                                WHERE d.tenant_id = r.tenant_id AND d.id = r.department_id AND e.user_id = :u))""",
                map("t", "REQUISITION".equals(type) ? "REQUISITION" : "EXPENSE", "id", id, "u", user)) > 0;
    }
}
