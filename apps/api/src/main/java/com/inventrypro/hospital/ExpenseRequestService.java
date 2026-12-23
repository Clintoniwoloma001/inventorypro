package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.banking.ExpenseService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Money staff ask for: submitted, approved through the hospital's chain, then paid by accounts, who record the real expense. */
@Service
@RequiredArgsConstructor
public class ExpenseRequestService implements Approvable {
    private final TenantDb db;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final ApprovalService approvals;
    private final ExpenseService expenses;
    private final NotificationService notifications;
    private final Staff staff;
    private final AuditService audit;

    public record Form(@NotNull @Pattern(regexp = "EXPENSE|PETTY_CASH") String kind, Long departmentId, @NotNull Long expenseAccountId, @NotBlank @Size(max = 500) String description, @Size(max = 160) String payee,
                       @NotNull @DecimalMin("0.01") BigDecimal amount, LocalDate neededOn) {}

    public record PayForm(@NotNull Long moneyAccountId, LocalDate date, @Size(max = 100) String reference) {}

    @Transactional(readOnly = true)
    public List<Row> accounts() {
        return db.list("SELECT id, code, name FROM accounts WHERE tenant_id = :tenantId AND type = 'EXPENSE' AND is_postable AND is_active ORDER BY name");
    }

    /** Creates and submits a request, or changes and resubmits one that was returned. */
    @Transactional
    public DocRef submit(Long id, Form f) {
        Row account = db.require("Expense category", "SELECT id, name FROM accounts WHERE tenant_id = :tenantId AND id = :id AND type = 'EXPENSE' AND is_postable AND is_active", map("id", f.expenseAccountId()));
        Row me = staff.me().orElse(null);
        Long department = f.departmentId() != null ? f.departmentId() : me == null ? null : me.lng("departmentId");
        if (department == null) throw ApiException.rule("DEPARTMENT_REQUIRED", "Choose the department this is for.");
        db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", department));
        long branch = me != null && me.lng("branchId") != null ? me.lng("branchId") : settings.defaultBranchId();
        BigDecimal amount = Money.of(f.amount());
        Map<String, Object> c = map("kind", f.kind(), "branch_id", branch, "department_id", department, "expense_account_id", f.expenseAccountId(), "description", f.description().trim(), "payee", f.payee(), "amount", amount,
                "needed_on", f.neededOn(), "status", "SUBMITTED");
        String no;
        if (id == null) {
            no = numbers.next(DocType.EXPENSE_REQUEST);
            c.put("request_no", no);
            id = db.insertDoc("expense_requests", c);
        } else {
            Row old = lock(id);
            own(old);
            if (!"RETURNED".equals(old.str("status"))) throw ApiException.conflict("NOT_EDITABLE", "Only a request that was returned to you can be changed.");
            no = old.str("requestNo");
            c.put("id", id);
            c.put("now", Clock.now());
            db.update("""
                    UPDATE expense_requests SET kind = :kind, branch_id = :branch_id, department_id = :department_id, expense_account_id = :expense_account_id, description = :description, payee = :payee, amount = :amount,
                           needed_on = :needed_on, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c);
        }
        audit.record("EXPENSE_REQUESTED", "EXPENSE_REQUEST", id, "Requested " + LossPrevention.naira(amount) + " for " + account.str("name") + ": " + f.description().trim() + " (" + no + ")", branch, null);
        String title = f.description().trim();
        approvals.submit(new ApprovalService.Submission("EXPENSE", id, no, title.length() > 200 ? title.substring(0, 199) + "…" : title, null, amount, department, branch));
        return new DocRef(id, no);
    }

    private Row lock(long id) {
        return db.require("Expense request", "SELECT * FROM expense_requests WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    private static void own(Row r) {
        if (!Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_PERMITTED", "Only the person who raised the request can do that.");
    }

    @Transactional
    public void cancel(long id, String reason) {
        Row r = lock(id);
        own(r);
        if (!List.of("SUBMITTED", "RETURNED").contains(r.str("status"))) throw ApiException.conflict("NOT_CANCELLABLE", "This request has already been decided.");
        approvals.cancel("EXPENSE", id, reason);
        status(id, "CANCELLED");
        audit.record("EXPENSE_REQUEST_CANCELLED", "EXPENSE_REQUEST", id, "Cancelled " + r.str("requestNo") + ": " + reason, r.lng("branchId"), null);
    }

    /** Records the payment as a real expense. The amount is the approved one; the person asking cannot pay themself. */
    @Transactional
    public DocRef pay(long id, PayForm f) {
        Row r = lock(id);
        if (!"APPROVED".equals(r.str("status"))) throw ApiException.rule("NOT_APPROVED", r.str("requestNo") + " is not approved, or has already been paid.");
        if (Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("OWN_REQUEST", "You cannot pay your own request.");
        DocRef e = expenses.create(new ExpenseService.ExpenseRequest(f.date(), r.lng("expenseAccountId"), r.str("description"), r.dec("amount"), null, f.moneyAccountId(), r.str("payee"), f.reference() == null || f.reference().isBlank() ? r.str("requestNo") : f.reference()));
        db.update("UPDATE expense_requests SET status = 'PAID', expense_id = :e, paid_by = :u, paid_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("e", e.id(), "u", Principals.userIdOrNull(), "now", Clock.now(), "id", id));
        audit.record("EXPENSE_REQUEST_PAID", "EXPENSE_REQUEST", id, "Paid " + r.str("requestNo") + ", " + LossPrevention.naira(r.dec("amount")) + ", as " + e.number(), r.lng("branchId"), null);
        if (r.lng("createdBy") != null) notifications.sendTo(List.of(r.lng("createdBy")), NotificationEvent.APPROVAL_UPDATE, "SUCCESS", r.str("requestNo") + " was paid", LossPrevention.naira(r.dec("amount")) + " for " + r.str("description"), link(id), null);
        return e;
    }

    private void status(long id, String s) {
        db.update("UPDATE expense_requests SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", s, "now", Clock.now(), "id", id));
    }

    @Override
    public String type() {
        return "EXPENSE";
    }

    @Override
    public String link(long id) {
        return "/hospital/expenses?view=" + id;
    }

    @Override
    public void approved(long id) {
        status(id, "APPROVED");
        Row r = lock(id);
        List<Long> payers = db.list("""
                SELECT DISTINCT u.id FROM users u JOIN user_roles ur ON ur.tenant_id = u.tenant_id AND ur.user_id = u.id JOIN role_permissions p ON p.tenant_id = ur.tenant_id AND p.role_id = ur.role_id AND p.permission_code = 'hospital.expenses.pay'
                 WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE'""").stream().map(u -> u.lng("id")).toList();
        notifications.sendTo(payers, NotificationEvent.EXPENSE_TO_PAY, "INFO", r.str("requestNo") + " is approved for payment", LossPrevention.naira(r.dec("amount")) + ": " + r.str("description"), link(id), null);
    }

    @Override
    public void rejected(long id) {
        status(id, "REJECTED");
    }

    @Override
    public void returned(long id) {
        status(id, "RETURNED");
    }

    @Transactional(readOnly = true)
    public PageResult list(String status, String kind, Long departmentId, boolean mine, int page, int size) {
        boolean all = !mine && (Principals.can("expenses.view") || Principals.can("hospital.expenses.pay"));
        Map<String, Object> p = map("s", status == null || status.isBlank() ? null : status, "k", kind == null || kind.isBlank() ? null : kind, "d", departmentId, "me", Objects.requireNonNullElse(Principals.userIdOrNull(), 0L));
        return db.page("""
                r.id, r.request_no, r.kind, r.description, r.payee, r.amount, r.needed_on, r.status, r.created_at, r.created_by, r.paid_at, d.name AS department_name, a.name AS category_name, u.full_name AS requester_name,
                ar.id AS approval_id, st.name AS stage_name""", """
                \nFROM expense_requests r LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id JOIN accounts a ON a.tenant_id = r.tenant_id AND a.id = r.expense_account_id
                  LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by LEFT JOIN approval_requests ar ON ar.tenant_id = r.tenant_id AND ar.document_type = 'EXPENSE' AND ar.document_id = r.id
                  LEFT JOIN approval_request_stages st ON st.tenant_id = ar.tenant_id AND st.request_id = ar.id AND st.status = 'ACTIVE'
                 WHERE r.tenant_id = :tenantId AND (CAST(:s AS text) IS NULL OR r.status = :s) AND (CAST(:k AS text) IS NULL OR r.kind = :k) AND (CAST(:d AS bigint) IS NULL OR r.department_id = :d)"""
                + (all ? BranchScope.clause("r.branch_id") : " AND r.created_by = :me"), "r.id DESC", all ? BranchScope.params(p) : p, page, size);
    }

    @Transactional
    public Row get(long id) {
        Row r = db.require("Expense request", """
                SELECT r.*, d.name AS department_name, a.name AS category_name, u.full_name AS requester_name, e.expense_no, pu.full_name AS paid_by_name FROM expense_requests r
                  LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id JOIN accounts a ON a.tenant_id = r.tenant_id AND a.id = r.expense_account_id
                  LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by LEFT JOIN expenses e ON e.tenant_id = r.tenant_id AND e.id = r.expense_id LEFT JOIN users pu ON pu.tenant_id = r.tenant_id AND pu.id = r.paid_by
                 WHERE r.tenant_id = :tenantId AND r.id = :id""", map("id", id));
        boolean own = Objects.equals(r.lng("createdBy"), Principals.userIdOrNull()), listed = own || Principals.can("expenses.view") || Principals.can("hospital.expenses.pay");
        Long approval = approvals.requestId("EXPENSE", id);
        if (approval != null) {
            try {
                r.put("approval", approvals.view(approval));
                listed = true;
            } catch (ApiException e) {
                if (!listed) throw ApiException.notFound("Expense request");
            }
        }
        if (!listed) throw ApiException.notFound("Expense request");
        return r.with("own", own);
    }
}
