package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The hospital's own approval chains. A chain is edited as a draft, checked, tried out with an amount, then activated;
 * activating freezes it. Requests already under way keep the version they started with.
 *
 * <p>A stage covers amounts above {@code aboveAmount} up to and including {@code upToAmount}, so stages that share a
 * boundary meet exactly: ₦500,000.00 belongs to "up to 500,000" and ₦500,000.01 to "above 500,000".
 */
@Service
@RequiredArgsConstructor
public class WorkflowService {
    public static final List<String> CATEGORIES = List.of("ROUTINE", "EMERGENCY", "MEDICAL_SUPPLIES", "PHARMACEUTICALS", "EQUIPMENT", "CAPITAL");

    private final TenantDb db;
    private final AuditService audit;

    public record WorkflowForm(@NotBlank @Size(max = 120) String name, @NotBlank @Pattern(regexp = "REQUISITION|EXPENSE") String documentType, List<@NotBlank String> categories) {}

    public record StageForm(@NotBlank @Size(max = 120) String name, @NotBlank @Pattern(regexp = "ROLE|USER|DEPARTMENT_HEAD") String assigneeType, Long roleId, Long userId, boolean sameDepartment,
                            Long departmentId, @DecimalMin("0") BigDecimal aboveAmount, @DecimalMin("0.01") BigDecimal upToAmount, boolean mandatory, @Min(1) @Max(10) int approvalsRequired,
                            @NotBlank @Pattern(regexp = "REJECT|RETURN|PREVIOUS_STAGE") String onReject, @Min(1) @Max(2160) Integer escalateAfterHours, Long escalateRoleId, Long escalateUserId,
                            boolean allowDelegation, boolean active) {}

    /** Stages in the order they are approved. */
    public record DraftForm(boolean distinctApprovers, @Size(max = 500) String notes, @NotEmpty @Size(max = 15) List<@Valid StageForm> stages) {}

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public Map<String, Object> dashboard() {
        List<Row> workflows = db.list("""
                SELECT w.id, w.name, w.document_type, w.categories, w.status, w.updated_at,
                       (SELECT COUNT(*) FROM approval_requests r JOIN approval_workflow_versions v ON v.tenant_id = r.tenant_id AND v.id = r.version_id
                         WHERE r.tenant_id = w.tenant_id AND v.workflow_id = w.id AND r.status IN ('PENDING','INFO_REQUESTED','RETURNED')) AS pending
                  FROM approval_workflows w WHERE w.tenant_id = :tenantId ORDER BY w.status, w.document_type DESC, w.id""");
        for (Row w : workflows) {
            w.put("categories", categories(w));
            List<Row> versions = db.list("SELECT id, version_no, status, distinct_approvers, notes, activated_by_name, activated_at, retired_at, created_at FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w ORDER BY version_no DESC",
                    map("w", w.lng("id")));
            versions.forEach(v -> v.put("stages", stages(v.lng("id"))));
            w.put("versions", versions);
        }
        return map("workflows", workflows, "roles", db.list("SELECT id, name FROM roles WHERE tenant_id = :tenantId ORDER BY name"),
                "users", db.list("SELECT id, full_name AS name FROM users WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY full_name"),
                "departments", db.list("SELECT id, name FROM departments WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name"), "categories", CATEGORIES);
    }

    static List<String> categories(Row w) {
        return w.str("categories") == null ? List.of() : Arrays.asList(w.str("categories").split(","));
    }

    List<Row> stages(long version) {
        return db.list("""
                SELECT s.*, r.name AS role_name, u.full_name AS user_name, d.name AS department_name, er.name AS escalate_role_name, eu.full_name AS escalate_user_name
                  FROM approval_workflow_stages s LEFT JOIN roles r ON r.tenant_id = s.tenant_id AND r.id = s.role_id LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.user_id
                  LEFT JOIN departments d ON d.tenant_id = s.tenant_id AND d.id = s.department_id LEFT JOIN roles er ON er.tenant_id = s.tenant_id AND er.id = s.escalate_role_id
                  LEFT JOIN users eu ON eu.tenant_id = s.tenant_id AND eu.id = s.escalate_user_id
                 WHERE s.tenant_id = :tenantId AND s.version_id = :v ORDER BY s.sequence_no""", map("v", version));
    }

    // ------------------------------------------------------------------ editing

    @Transactional
    public long create(WorkflowForm f) {
        String cats = check(f);
        long id;
        try {
            id = db.insertDoc("approval_workflows", map("name", f.name().trim(), "document_type", f.documentType(), "categories", cats, "status", "INACTIVE"));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a workflow called " + f.name().trim() + ".");
        }
        db.insertDoc("approval_workflow_versions", map("workflow_id", id, "version_no", 1));
        audit.record("WORKFLOW_CREATED", "WORKFLOW", id, "Created approval workflow " + f.name().trim());
        return id;
    }

    @Transactional
    public void edit(long id, WorkflowForm f) {
        Row w = lock(id);
        String cats = check(f);
        if (!w.str("documentType").equals(f.documentType())) throw ApiException.rule("DOCUMENT_TYPE", "The kind of request cannot change. Create another workflow.");
        try {
            db.update("UPDATE approval_workflows SET name = :n, categories = :c, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("n", f.name().trim(), "c", cats, "now", Clock.now(), "id", id));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a workflow called " + f.name().trim() + ".");
        }
        if ("ACTIVE".equals(w.str("status"))) overlap(id, f.documentType(), cats);
        audit.record("WORKFLOW_UPDATED", "WORKFLOW", id, "Changed what workflow " + f.name().trim() + " covers", null, map("before", map("name", w.str("name"), "categories", w.str("categories")), "after", f));
    }

    private static String check(WorkflowForm f) {
        if (f.categories() == null || f.categories().isEmpty()) return null;
        if ("EXPENSE".equals(f.documentType())) throw ApiException.rule("CATEGORIES", "Expense workflows cover every expense; categories are for requisitions.");
        for (String c : f.categories()) if (!CATEGORIES.contains(c)) throw ApiException.badRequest("CATEGORIES", "Unknown category " + c + ".");
        return String.join(",", new TreeSet<>(f.categories()));
    }

    private Row lock(long id) {
        return db.require("Workflow", "SELECT * FROM approval_workflows WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    /** Opens a draft to edit: a copy of the active version, or the existing draft. */
    @Transactional
    public long draft(long workflowId) {
        Row w = lock(workflowId);
        Row draft = db.one("SELECT id FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w AND status = 'DRAFT'", map("w", workflowId)).orElse(null);
        if (draft != null) return draft.lng("id");
        Row last = db.require("Version", "SELECT id, distinct_approvers FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w ORDER BY (status = 'ACTIVE') DESC, version_no DESC LIMIT 1", map("w", workflowId));
        long next = db.count("SELECT MAX(version_no) + 1 FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w", map("w", workflowId));
        long id = db.insertDoc("approval_workflow_versions", map("workflow_id", workflowId, "version_no", next, "distinct_approvers", last.bool("distinctApprovers")));
        db.update("""
                INSERT INTO approval_workflow_stages (tenant_id, version_id, sequence_no, name, assignee_type, role_id, user_id, same_department, department_id, above_amount, up_to_amount, mandatory,
                       approvals_required, on_reject, escalate_after_hours, escalate_role_id, escalate_user_id, allow_delegation, active)
                SELECT tenant_id, :v, sequence_no, name, assignee_type, role_id, user_id, same_department, department_id, above_amount, up_to_amount, mandatory,
                       approvals_required, on_reject, escalate_after_hours, escalate_role_id, escalate_user_id, allow_delegation, active
                  FROM approval_workflow_stages WHERE tenant_id = :tenantId AND version_id = :old""", map("v", id, "old", last.lng("id")));
        audit.record("WORKFLOW_DRAFTED", "WORKFLOW", workflowId, "Started version " + next + " of workflow " + w.str("name"));
        return id;
    }

    @Transactional
    public void saveDraft(long workflowId, DraftForm f) {
        Row w = lock(workflowId);
        long version = draft(workflowId);
        List<Row> before = stages(version);
        db.update("DELETE FROM approval_workflow_stages WHERE tenant_id = :tenantId AND version_id = :v", map("v", version));
        int n = 1;
        for (StageForm s : f.stages()) {
            if (s.upToAmount() != null && s.upToAmount().compareTo(s.aboveAmount() == null ? BigDecimal.ZERO : s.aboveAmount()) <= 0) {
                throw ApiException.rule("AMOUNT_RANGE", "In " + s.name() + ", the upper amount must be more than the lower amount.");
            }
            boolean role = "ROLE".equals(s.assigneeType()), user = "USER".equals(s.assigneeType());
            if (role && s.roleId() == null) throw ApiException.rule("APPROVER_REQUIRED", "Choose the role that approves " + s.name() + ".");
            if (user && s.userId() == null) throw ApiException.rule("APPROVER_REQUIRED", "Choose the person who approves " + s.name() + ".");
            if (!role && s.approvalsRequired() > 1) throw ApiException.rule("APPROVALS_REQUIRED", s.name() + " has a single approver, so it can only need one approval.");
            if (s.escalateAfterHours() != null && s.escalateRoleId() == null && s.escalateUserId() == null) throw ApiException.rule("ESCALATION", "Choose who " + s.name() + " is escalated to.");
            for (Long r : Arrays.asList(role ? s.roleId() : null, s.escalateRoleId())) if (r != null) db.require("Role", "SELECT id FROM roles WHERE tenant_id = :tenantId AND id = :id", map("id", r));
            for (Long u : Arrays.asList(user ? s.userId() : null, s.escalateUserId())) if (u != null) db.require("User", "SELECT id FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", u));
            if (s.departmentId() != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", s.departmentId()));
            db.insert("approval_workflow_stages", map("version_id", version, "sequence_no", n++, "name", s.name().trim(), "assignee_type", s.assigneeType(), "role_id", role ? s.roleId() : null, "user_id", user ? s.userId() : null,
                    "same_department", role && s.sameDepartment(), "department_id", role ? s.departmentId() : null, "above_amount", s.aboveAmount(), "up_to_amount", s.upToAmount(), "mandatory", s.mandatory(),
                    "approvals_required", s.approvalsRequired(), "on_reject", s.onReject(), "escalate_after_hours", s.escalateAfterHours(), "escalate_role_id", s.escalateRoleId(), "escalate_user_id", s.escalateUserId(),
                    "allow_delegation", s.allowDelegation(), "active", s.active()));
        }
        db.update("UPDATE approval_workflow_versions SET distinct_approvers = :d, notes = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :v", map("d", f.distinctApprovers(), "n", f.notes(), "now", Clock.now(), "v", version));
        audit.record("WORKFLOW_DRAFT_SAVED", "WORKFLOW", workflowId, "Changed the draft of workflow " + w.str("name") + " (" + f.stages().size() + " stages)", null, map("before", before, "after", f.stages()));
    }

    // ------------------------------------------------------------------ checking and activating

    static boolean applies(Row s, BigDecimal amount) {
        return s.bool("active") && (s.get("aboveAmount") == null || amount.compareTo(s.dec("aboveAmount")) > 0) && (s.get("upToAmount") == null || amount.compareTo(s.dec("upToAmount")) <= 0);
    }

    /** Every amount range the stages create, with the stages that apply in it. */
    static List<Map<String, Object>> bands(List<Row> stages) {
        TreeSet<BigDecimal> edges = new TreeSet<>();
        for (Row s : stages) {
            if (!s.bool("active")) continue;
            if (s.get("aboveAmount") != null && s.dec("aboveAmount").signum() > 0) edges.add(s.dec("aboveAmount"));
            if (s.get("upToAmount") != null) edges.add(s.dec("upToAmount"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        BigDecimal from = null;
        List<BigDecimal> uppers = new ArrayList<>(edges);
        uppers.add(null);
        for (BigDecimal to : uppers) {
            BigDecimal probe = to != null ? to : from == null ? BigDecimal.ONE : from.add(BigDecimal.ONE);
            List<Row> on = stages.stream().filter(s -> applies(s, probe)).toList();
            out.add(map("above", from, "upTo", to, "stages", on.stream().map(s -> s.str("name")).toList(), "covered", on.stream().anyMatch(s -> s.bool("mandatory"))));
            from = to;
        }
        return out;
    }

    /** Problems that stop a version from being activated, in plain words. */
    private List<String> problems(Row w, List<Row> stages) {
        List<String> out = new ArrayList<>();
        if (stages.stream().noneMatch(s -> s.bool("active"))) out.add("Add at least one active stage.");
        else for (Map<String, Object> b : bands(stages)) {
            if (Boolean.FALSE.equals(b.get("covered"))) out.add("Amounts " + range(b) + " have no mandatory stage, so nobody would have to approve them.");
        }
        for (Row s : stages) {
            if (!s.bool("active")) continue;
            if ("DEPARTMENT_HEAD".equals(s.str("assigneeType"))) {
                List<Row> none = db.list("""
                        SELECT d.name FROM departments d LEFT JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.head_employee_id LEFT JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id AND u.status = 'ACTIVE'
                         WHERE d.tenant_id = :tenantId AND d.status = 'ACTIVE' AND u.id IS NULL ORDER BY d.name""");
                if (!none.isEmpty() && s.bool("mandatory") && s.get("escalateRoleId") == null && s.get("escalateUserId") == null) {
                    out.add(s.str("name") + ": these departments have no head with an active account: " + String.join(", ", none.stream().map(r -> r.str("name")).toList()) + ". Appoint heads or add an escalation.");
                }
            } else {
                long people = "USER".equals(s.str("assigneeType")) ? db.count("SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId AND id = :u AND status = 'ACTIVE'", map("u", s.lng("userId")))
                        : db.count("SELECT COUNT(DISTINCT u.id) FROM user_roles ur JOIN users u ON u.tenant_id = ur.tenant_id AND u.id = ur.user_id AND u.status = 'ACTIVE' WHERE ur.tenant_id = :tenantId AND ur.role_id = :r", map("r", s.lng("roleId")));
                if (people < s.integer("approvalsRequired")) out.add(s.str("name") + " needs " + s.integer("approvalsRequired") + " approver(s) but only " + people + " active account(s) can approve it.");
            }
        }
        return out;
    }

    private static String range(Map<String, Object> b) {
        Object from = b.get("above"), to = b.get("upTo");
        String a = from == null ? null : com.inventrypro.audit.LossPrevention.naira((BigDecimal) from), z = to == null ? null : com.inventrypro.audit.LossPrevention.naira((BigDecimal) to);
        return a == null ? (z == null ? "of any size" : "up to " + z) : z == null ? "above " + a : "above " + a + " and up to " + z;
    }

    /** No two active workflows may claim the same kind of request. */
    private void overlap(long id, String type, String cats) {
        for (Row o : db.list("SELECT name, categories FROM approval_workflows WHERE tenant_id = :tenantId AND id <> :id AND document_type = :t AND status = 'ACTIVE' FOR UPDATE", map("id", id, "t", type))) {
            boolean clash = cats == null ? o.str("categories") == null : o.str("categories") != null && categories(o).stream().anyMatch(List.of(cats.split(","))::contains);
            if (clash) throw ApiException.rule("WORKFLOW_OVERLAP", "The active workflow " + o.str("name") + " already covers " + (cats == null ? "every other category" : "one of these categories") + ". Deactivate it or change its categories first.");
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> check(long versionId) {
        Row v = version(versionId);
        List<Row> stages = stages(versionId);
        return map("problems", problems(v, stages), "bands", bands(stages));
    }

    private Row version(long id) {
        return db.require("Workflow version", """
                SELECT v.*, w.name, w.document_type, w.categories FROM approval_workflow_versions v JOIN approval_workflows w ON w.tenant_id = v.tenant_id AND w.id = v.workflow_id
                 WHERE v.tenant_id = :tenantId AND v.id = :id""", map("id", id));
    }

    @Transactional
    public void activate(long workflowId) {
        Row w = lock(workflowId);
        Row v = db.one("SELECT * FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w AND status = 'DRAFT' FOR UPDATE", map("w", workflowId)).orElse(null);
        if (v == null) {
            v = db.one("SELECT * FROM approval_workflow_versions WHERE tenant_id = :tenantId AND workflow_id = :w AND status = 'ACTIVE'", map("w", workflowId))
                    .orElseThrow(() -> ApiException.rule("NO_DRAFT", "There is no draft to activate."));
            if ("ACTIVE".equals(w.str("status"))) throw ApiException.conflict("ALREADY_ACTIVE", "This workflow is already active.");
        }
        List<String> problems = problems(w, stages(v.lng("id")));
        if (!problems.isEmpty()) throw ApiException.rule("WORKFLOW_INCOMPLETE", problems.getFirst(), Map.of("problems", problems));
        overlap(workflowId, w.str("documentType"), w.str("categories"));
        var now = Clock.now();
        if ("DRAFT".equals(v.str("status"))) {
            db.update("UPDATE approval_workflow_versions SET status = 'RETIRED', retired_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND workflow_id = :w AND status = 'ACTIVE'", map("now", now, "w", workflowId));
            db.update("UPDATE approval_workflow_versions SET status = 'ACTIVE', activated_by = :u, activated_by_name = :n, activated_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                    map("u", Principals.userIdOrNull(), "n", Principals.current().map(p -> p.name()).orElse("InventryPro"), "now", now, "id", v.lng("id")));
        }
        db.update("UPDATE approval_workflows SET status = 'ACTIVE', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", now, "id", workflowId));
        audit.record("WORKFLOW_ACTIVATED", "WORKFLOW", workflowId, "Activated version " + v.integer("versionNo") + " of workflow " + w.str("name"));
    }

    /** New requests stop using it. Those under way are finished with it. */
    @Transactional
    public void deactivate(long workflowId) {
        Row w = lock(workflowId);
        db.updateOne("UPDATE approval_workflows SET status = 'INACTIVE', updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("now", Clock.now(), "id", workflowId), "NOT_ACTIVE", "This workflow is not active.");
        audit.record("WORKFLOW_DEACTIVATED", "WORKFLOW", workflowId, "Deactivated workflow " + w.str("name"));
    }

    /** Which stages an amount would go through, without creating anything. */
    @Transactional(readOnly = true)
    public Map<String, Object> simulate(long versionId, BigDecimal amount, String category) {
        Row v = version(versionId);
        if (amount == null || amount.signum() <= 0) throw ApiException.badRequest("AMOUNT", "Enter an amount above zero.");
        boolean covers = "EXPENSE".equals(v.str("documentType")) || v.str("categories") == null || categories(v).contains(category);
        List<Row> route = stages(versionId).stream().filter(s -> applies(s, amount)).toList();
        return map("covers", covers, "route", route, "approved", route.stream().anyMatch(s -> s.bool("mandatory")), "bands", bands(stages(versionId)));
    }

    /** The active version for a request, preferring a workflow that names its category. */
    Row resolve(String type, String category) {
        return db.one("""
                SELECT v.id, v.distinct_approvers, v.version_no, w.name FROM approval_workflows w JOIN approval_workflow_versions v ON v.tenant_id = w.tenant_id AND v.workflow_id = w.id AND v.status = 'ACTIVE'
                 WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' AND w.document_type = :t AND (w.categories IS NULL OR :c = ANY (string_to_array(w.categories, ',')))
                 ORDER BY w.categories IS NULL, w.id LIMIT 1""", map("t", type, "c", category))
                .orElseThrow(() -> ApiException.rule("NO_WORKFLOW", "No approval workflow is active for this kind of request. Ask your hospital's administrator to set one up under Settings, Procurement approvals."));
    }

    /** A common chain to start from, as a draft: nothing applies until somebody reviews and activates it. */
    @Transactional
    public long starter(String type) {
        boolean requisition = "REQUISITION".equals(type);
        long id = create(new WorkflowForm(requisition ? "Procurement approval" : "Expense approval", type, List.of()));
        Long admin = role("HOSPITAL_ADMINISTRATOR"), owner = role("BUSINESS_OWNER"), buyer = role("PROCUREMENT_OFFICER"), accounts = role("ACCOUNTS_OFFICER");
        List<StageForm> s = new ArrayList<>();
        s.add(new StageForm("Department head", "DEPARTMENT_HEAD", null, null, false, null, null, null, true, 1, "RETURN", 48, admin, null, true, true));
        s.add(requisition ? new StageForm("Procurement review", "ROLE", buyer, null, false, null, null, null, true, 1, "RETURN", 48, admin, null, true, true)
                : new StageForm("Accounts review", "ROLE", accounts, null, false, null, null, null, true, 1, "RETURN", 48, admin, null, true, true));
        s.add(new StageForm("Hospital administrator", "ROLE", admin, null, false, null, new BigDecimal("100000"), null, true, 1, "REJECT", 72, owner, null, true, true));
        s.add(new StageForm("Hospital owner", "ROLE", owner, null, false, null, new BigDecimal("1000000"), null, true, 1, "REJECT", null, null, null, true, true));
        saveDraft(id, new DraftForm(true, "Starting point. Review the people and amounts before activating.", s));
        return id;
    }

    private Long role(String code) {
        return db.require("Role", "SELECT id FROM roles WHERE tenant_id = :tenantId AND code = :c", map("c", code)).lng("id");
    }
}
