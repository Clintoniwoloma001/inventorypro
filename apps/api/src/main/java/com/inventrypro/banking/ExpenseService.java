package com.inventrypro.banking;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.org.Organisation;
import com.inventrypro.tax.TaxService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/** Running costs paid from a cash or bank account: rent, fuel, salaries and so on. */
@Service
@RequiredArgsConstructor
public class ExpenseService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final PostingService posting;
    private final TaxService tax;
    private final Numbers numbers;
    private final MoneyAccountService moneyAccounts;
    private final NotificationService notifications;
    private final AuditService audit;

    public record ExpenseRequest(LocalDate date, @NotNull Long expenseAccountId, @NotBlank @Size(max = 500) String description,
                                 @NotNull @DecimalMin("0.01") BigDecimal amount, Long taxCodeId, @NotNull Long moneyAccountId,
                                 @Size(max = 160) String payee, @Size(max = 100) String reference) {}

    public record MoneyAccountForm(@NotNull @Pattern(regexp = "CASH|BANK|CARD_TERMINAL") String kind, @NotBlank @Size(max = 120) String name,
                                   Long branchId, @Size(max = 120) String bankName, @Size(max = 40) String accountNumber) {}

    /** The amount is net of VAT; recoverable VAT goes to Input VAT, otherwise it is part of the expense. */
    @Transactional
    public DocRef create(ExpenseRequest r) {
        Organisation org = settings.current();
        LocalDate date = settings.postingDate(r.date());
        Row account = db.require("Expense account", "SELECT id, name, type, is_postable, is_active FROM accounts WHERE tenant_id = :tenantId AND id = :id", map("id", r.expenseAccountId()));
        if (!List.of("EXPENSE", "COGS").contains(account.str("type")) || !account.bool("isPostable")) {
            throw ApiException.rule("NOT_EXPENSE", "Choose an expense account, such as Rent or Transport.");
        }
        Row money = moneyAccounts.resolve(r.moneyAccountId(), "CASH", settings.defaultBranchId());
        long branch = money.lng("branchId");
        settings.requireTradingBranch(branch);
        TaxService.Rule rule = tax.inputRule(r.taxCodeId(), date);
        BigDecimal net = Money.of(r.amount());
        BigDecimal vat = Money.percent(net, rule.rate());
        boolean recoverable = vat.signum() > 0 && tax.recoverable(org, date);
        BigDecimal total = net.add(vat);
        String no = numbers.next(DocType.EXPENSE);
        long id = db.insertDoc("expenses", map("expense_no", no, "branch_id", branch, "expense_date", date, "payee", r.payee(), "expense_account_id", r.expenseAccountId(),
                "description", r.description().trim(), "net_amount", net, "tax_code_id", rule.codeId(), "tax_rate", rule.rate(), "tax_amount", vat,
                "tax_recoverable", recoverable, "total", total, "money_account_id", money.lng("id"), "reference", r.reference(), "status", "POSTED"));
        Journal j = Journal.of(date, "EXPENSE", id, "POSTED", no, r.description().trim())
                .dr(r.expenseAccountId(), branch, recoverable ? net : total, r.description().trim())
                .dr(SystemAccount.INPUT_VAT, branch, recoverable ? vat : Money.ZERO, "Input VAT")
                .cr(money.lng("glAccountId"), branch, total, "Paid from " + money.str("name"));
        long journal = posting.post(j).id();
        if (rule.codeId() != null) tax.record(TaxService.Direction.INPUT, branch, rule, net, vat, recoverable, date, "EXPENSE", id, no, null, null, journal);
        notifications.sendToOthers(NotificationEvent.EXPENSE_RECORDED, "INFO", "Expense " + no + ": " + account.str("name"),
                total + " paid from " + money.str("name") + " — " + r.description().trim(), "/app/accounting?tab=expenses", branch);
        audit.record("EXPENSE_RECORDED", "EXPENSE", id, "Recorded expense " + no + " of " + total + " (" + account.str("name") + ")", branch, null);
        return new DocRef(id, no);
    }

    @Transactional
    public DocRef reverse(long id, String reason) {
        Row e = db.require("Expense", "SELECT * FROM expenses WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"POSTED".equals(e.str("status"))) throw ApiException.conflict("ALREADY_REVERSED", e.str("expenseNo") + " is already reversed.");
        LocalDate date = settings.today();
        posting.reverseSource("EXPENSE", id, date, reason);
        tax.reverseSource("EXPENSE", id, date, null);
        db.update("UPDATE expenses SET status = 'REVERSED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        audit.record("EXPENSE_REVERSED", "EXPENSE", id, "Reversed expense " + e.str("expenseNo") + ": " + reason, e.lng("branchId"), null);
        return new DocRef(id, e.str("expenseNo"));
    }

    @Transactional(readOnly = true)
    public PageResult list(String q, LocalDate from, LocalDate to, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.page("""
                e.id, e.expense_no, e.expense_date, e.payee, e.description, e.net_amount, e.tax_amount, e.total, e.status, e.reference,
                a.code AS account_code, a.name AS account_name, m.name AS paid_from, u.full_name AS created_by_name""", """
                FROM expenses e JOIN accounts a ON a.tenant_id = e.tenant_id AND a.id = e.expense_account_id
                  LEFT JOIN money_accounts m ON m.tenant_id = e.tenant_id AND m.id = e.money_account_id
                  LEFT JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.created_by
                 WHERE e.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR e.description ILIKE :like OR e.payee ILIKE :like OR e.expense_no ILIKE :like)
                   AND (CAST(:from AS date) IS NULL OR e.expense_date >= :from) AND (CAST(:to AS date) IS NULL OR e.expense_date <= :to)""",
                "e.expense_date DESC, e.id DESC", map("like", like, "from", from, "to", to), page, size);
    }

    @Transactional
    public Row createMoneyAccount(MoneyAccountForm f) {
        long branch = f.branchId() != null ? f.branchId() : settings.defaultBranchId();
        settings.requireTradingBranch(branch);
        boolean first = db.count("SELECT COUNT(*) FROM money_accounts WHERE tenant_id = :tenantId AND kind = :k AND branch_id = :b", map("k", f.kind(), "b", branch)) == 0;
        long id = moneyAccounts.create(f.kind(), f.name().trim(), branch, f.bankName(), f.accountNumber(), first);
        audit.record("MONEY_ACCOUNT_CREATED", "MONEY_ACCOUNT", id, "Added " + f.kind().toLowerCase() + " account " + f.name().trim());
        return new Row().with("id", id);
    }
}
