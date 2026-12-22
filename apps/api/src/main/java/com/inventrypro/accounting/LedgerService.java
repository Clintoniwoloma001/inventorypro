package com.inventrypro.accounting;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

/** Chart of accounts, journals, manual entries and the financial statements, all read straight from the ledger. */
@Service
@RequiredArgsConstructor
public class LedgerService {
    /** Control accounts are kept in step with sub-ledgers (stock, receivables, payables, tax); only their own modules may post to them. */
    private static final Set<String> CONTROL = Set.of("ACCOUNTS_RECEIVABLE", "ACCOUNTS_PAYABLE", "INVENTORY", "INVENTORY_IN_TRANSIT", "GRNI",
            "INPUT_VAT", "OUTPUT_VAT", "INTERBRANCH");

    private final TenantDb db;
    private final PostingService posting;
    private final OrgSettings settings;
    private final NotificationService notifications;
    private final AuditService audit;

    public record JournalLine(@NotNull Long accountId, @DecimalMin("0") BigDecimal debit, @DecimalMin("0") BigDecimal credit, @Size(max = 255) String description) {}

    public record JournalRequest(LocalDate date, @NotBlank @Size(max = 500) String memo, @NotNull @Size(min = 2, max = 100) List<@Valid JournalLine> lines) {}

    public record AccountForm(@NotBlank @Size(max = 20) @Pattern(regexp = "[0-9A-Za-z.-]+") String code, @NotBlank @Size(max = 120) String name,
                              @NotNull @Pattern(regexp = "ASSET|LIABILITY|EQUITY|REVENUE|COGS|EXPENSE") String type, Long parentId, @Size(max = 255) String description) {}

    public record Reason(@NotBlank @Size(max = 300) String reason) {}

    // ------------------------------------------------------------------ accounts

    @Transactional(readOnly = true)
    public List<Row> accounts(LocalDate asOf) {
        List<Row> rows = db.list("""
                SELECT a.id, a.code, a.name, a.type, a.normal_balance, a.parent_id, a.is_postable AS postable, a.is_active AS active, a.system_key, a.description,
                       COALESCE(SUM(CASE WHEN j.entry_date <= :d THEN l.debit ELSE 0 END), 0) AS debit, COALESCE(SUM(CASE WHEN j.entry_date <= :d THEN l.credit ELSE 0 END), 0) AS credit
                  FROM accounts a LEFT JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                  LEFT JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                 WHERE a.tenant_id = :tenantId GROUP BY a.id ORDER BY a.code""", map("d", asOf));
        Map<Long, Row> byId = new LinkedHashMap<>();
        rows.forEach(r -> byId.put(r.lng("id"), r.with("balance", signed(r))));
        // Headings show the total of the accounts beneath them.
        // Each account adds its raw debit-minus-credit, shown in the heading's own normal balance, so contra accounts subtract.
        for (Row r : rows) {
            Long parent = r.lng("parentId");
            BigDecimal net = r.dec("debit").subtract(r.dec("credit"));
            while (parent != null && byId.containsKey(parent)) {
                Row p = byId.get(parent);
                if (!p.bool("postable")) p.with("balance", p.dec("balance").add("DEBIT".equals(p.str("normalBalance")) ? net : net.negate()));
                parent = p.lng("parentId");
            }
        }
        return rows;
    }

    private static BigDecimal signed(Row r) {
        BigDecimal d = r.dec("debit").subtract(r.dec("credit"));
        return "DEBIT".equals(r.str("normalBalance")) ? d : d.negate();
    }

    @Transactional
    public Row createAccount(AccountForm f) {
        if (f.parentId() != null) {
            Row p = db.require("Parent account", "SELECT id, type FROM accounts WHERE tenant_id = :tenantId AND id = :id", map("id", f.parentId()));
            if (!p.str("type").equals(f.type())) throw ApiException.rule("PARENT_TYPE", "The heading must be of the same type as the account.");
        }
        String normal = List.of("ASSET", "COGS", "EXPENSE").contains(f.type()) ? "DEBIT" : "CREDIT";
        try {
            long id = db.insertDoc("accounts", map("code", f.code().trim(), "name", f.name().trim(), "type", f.type(), "normal_balance", normal, "parent_id", f.parentId(),
                    "is_postable", true, "is_active", true, "cash_flow_category", "EQUITY".equals(f.type()) ? "FINANCING" : "OPERATING", "description", f.description()));
            audit.record("ACCOUNT_CREATED", "ACCOUNT", id, "Added account " + f.code() + " " + f.name());
            return new Row().with("id", id);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CODE_IN_USE", "Account code " + f.code() + " is already used.");
        }
    }

    // ------------------------------------------------------------------ journals

    @Transactional(readOnly = true)
    public PageResult journals(String q, Long accountId, LocalDate from, LocalDate to, String source, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.page("""
                j.id, j.entry_no, j.entry_date, j.entry_type, j.source_type, j.source_id, j.source_number, j.memo, j.total_debit, j.reversal_of_id,
                u.full_name AS posted_by_name, j.posted_at,
                EXISTS (SELECT 1 FROM journal_entries r WHERE r.tenant_id = j.tenant_id AND r.reversal_of_id = j.id) AS reversed""", """
                FROM journal_entries j LEFT JOIN users u ON u.tenant_id = j.tenant_id AND u.id = j.posted_by
                 WHERE j.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR j.entry_no ILIKE :like OR j.memo ILIKE :like OR j.source_number ILIKE :like)
                   AND (CAST(:from AS date) IS NULL OR j.entry_date >= :from) AND (CAST(:to AS date) IS NULL OR j.entry_date <= :to) AND (CAST(:src AS text) IS NULL OR j.source_type = :src)
                   AND (CAST(:acc AS bigint) IS NULL OR EXISTS (SELECT 1 FROM journal_lines l WHERE l.tenant_id = j.tenant_id AND l.journal_entry_id = j.id AND l.account_id = :acc))""",
                "j.entry_date DESC, j.id DESC", map("like", like, "from", from, "to", to, "src", source == null || source.isBlank() ? null : source, "acc", accountId), page, size);
    }

    @Transactional(readOnly = true)
    public Row journal(long id) {
        Row j = db.require("Journal", """
                SELECT j.*, u.full_name AS posted_by_name FROM journal_entries j LEFT JOIN users u ON u.tenant_id = j.tenant_id AND u.id = j.posted_by
                 WHERE j.tenant_id = :tenantId AND j.id = :id""", map("id", id));
        j.with("lines", db.list("""
                SELECT l.line_no, l.account_id, a.code AS account_code, a.name AS account_name, l.debit, l.credit, l.description, b.name AS branch_name, l.party_type, l.party_id,
                       COALESCE(c.name, s.name) AS party_name
                  FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id JOIN branches b ON b.tenant_id = l.tenant_id AND b.id = l.branch_id
                  LEFT JOIN customers c ON l.party_type = 'CUSTOMER' AND c.tenant_id = l.tenant_id AND c.id = l.party_id
                  LEFT JOIN suppliers s ON l.party_type = 'SUPPLIER' AND s.tenant_id = l.tenant_id AND s.id = l.party_id
                 WHERE l.tenant_id = :tenantId AND l.journal_entry_id = :id ORDER BY l.line_no""", map("id", id)));
        j.with("reversedBy", db.one("SELECT id, entry_no FROM journal_entries WHERE tenant_id = :tenantId AND reversal_of_id = :id", map("id", id)).orElse(null));
        return j;
    }

    @Transactional
    public DocRef postManual(JournalRequest r) {
        LocalDate date = settings.postingDate(r.date());
        long branch = settings.defaultBranchId();
        List<Long> ids = r.lines().stream().map(JournalLine::accountId).distinct().toList();
        for (Row a : db.list("SELECT id, name, system_key FROM accounts WHERE tenant_id = :tenantId AND id IN (:ids)", map("ids", ids))) {
            if (a.str("systemKey") != null && CONTROL.contains(a.str("systemKey"))) {
                throw ApiException.rule("CONTROL_ACCOUNT", a.str("name") + " is kept by its own module (sales, purchases, stock or tax). Use that screen instead of a journal.");
            }
        }
        long mj = db.insertDoc("manual_journals", map("memo", r.memo().trim()));
        Journal j = Journal.of(date, "MANUAL", mj, "POSTED", null, r.memo().trim());
        for (JournalLine l : r.lines()) {
            BigDecimal d = Money.of(l.debit()), c = Money.of(l.credit());
            if (d.signum() > 0 && c.signum() > 0) throw ApiException.rule("BOTH_SIDES", "A line can have a debit or a credit, not both.");
            if (d.signum() > 0) j.dr(l.accountId(), branch, d, l.description());
            if (c.signum() > 0) j.cr(l.accountId(), branch, c, l.description());
        }
        DocRef ref = posting.post(j);
        notifications.sendToOthers(NotificationEvent.JOURNAL_POSTED, "INFO", "Manual journal " + ref.number() + " posted", r.memo().trim(), "/app/accounting?tab=journals&id=" + ref.id(), branch);
        audit.record("JOURNAL_POSTED", "JOURNAL", ref.id(), "Posted manual journal " + ref.number() + ": " + r.memo().trim(), branch, null);
        return ref;
    }

    /** Only hand-keyed journals are reversed here; documents are reversed by cancelling the document itself. */
    @Transactional
    public DocRef reverse(long id, String reason) {
        Row j = db.require("Journal", "SELECT id, entry_no, source_type FROM journal_entries WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        if (!"MANUAL".equals(j.str("sourceType"))) {
            throw ApiException.rule("DOCUMENT_JOURNAL", j.str("entryNo") + " was posted by a " + j.str("sourceType").toLowerCase().replace('_', ' ') + ". Cancel or correct that document instead.");
        }
        DocRef ref = posting.reverse(id, settings.today(), reason);
        audit.record("JOURNAL_REVERSED", "JOURNAL", id, "Reversed " + j.str("entryNo") + ": " + reason);
        return ref;
    }

    // ------------------------------------------------------------------ statements

    @Transactional(readOnly = true)
    public Map<String, Object> trialBalance(LocalDate asOf) {
        List<Row> rows = accounts(asOf).stream().filter(r -> r.bool("postable") && (r.dec("debit").signum() != 0 || r.dec("credit").signum() != 0)).toList();
        List<Row> out = new ArrayList<>();
        BigDecimal dr = Money.ZERO, cr = Money.ZERO;
        for (Row r : rows) {
            BigDecimal net = r.dec("debit").subtract(r.dec("credit"));
            Row line = new Row().with("id", r.lng("id")).with("code", r.str("code")).with("name", r.str("name")).with("type", r.str("type"))
                    .with("debit", net.signum() > 0 ? net : Money.ZERO).with("credit", net.signum() < 0 ? net.negate() : Money.ZERO);
            dr = dr.add(line.dec("debit"));
            cr = cr.add(line.dec("credit"));
            out.add(line);
        }
        return map("asOf", asOf, "lines", out, "totalDebit", dr, "totalCredit", cr, "balanced", Money.eq(dr, cr));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> profitAndLoss(LocalDate from, LocalDate to) {
        List<Row> rows = db.list("""
                SELECT a.id, a.code, a.name, a.type, COALESCE(SUM(l.credit - l.debit), 0) AS amount
                  FROM accounts a JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                  JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                 WHERE a.tenant_id = :tenantId AND a.type IN ('REVENUE','COGS','EXPENSE') AND j.entry_date BETWEEN :f AND :t AND j.entry_type <> 'CLOSING'
                 GROUP BY a.id HAVING SUM(l.credit - l.debit) <> 0 ORDER BY a.code""", map("f", from, "t", to));
        List<Row> revenue = new ArrayList<>(), cogs = new ArrayList<>(), expenses = new ArrayList<>();
        BigDecimal rev = Money.ZERO, cost = Money.ZERO, exp = Money.ZERO;
        for (Row r : rows) {
            switch (r.str("type")) {
                case "REVENUE" -> { revenue.add(r); rev = rev.add(r.dec("amount")); }
                case "COGS" -> { r.with("amount", r.dec("amount").negate()); cogs.add(r); cost = cost.add(r.dec("amount")); }
                default -> { r.with("amount", r.dec("amount").negate()); expenses.add(r); exp = exp.add(r.dec("amount")); }
            }
        }
        BigDecimal gross = rev.subtract(cost);
        return map("from", from, "to", to, "revenue", revenue, "totalRevenue", rev, "costOfSales", cogs, "totalCostOfSales", cost, "grossProfit", gross,
                "expenses", expenses, "totalExpenses", exp, "netProfit", gross.subtract(exp));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> balanceSheet(LocalDate asOf) {
        List<Row> rows = db.list("""
                SELECT a.id, a.code, a.name, a.type, a.normal_balance, COALESCE(SUM(l.debit - l.credit), 0) AS net
                  FROM accounts a JOIN journal_lines l ON l.tenant_id = a.tenant_id AND l.account_id = a.id
                  JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                 WHERE a.tenant_id = :tenantId AND j.entry_date <= :d GROUP BY a.id HAVING SUM(l.debit - l.credit) <> 0 ORDER BY a.code""", map("d", asOf));
        List<Row> assets = new ArrayList<>(), liabilities = new ArrayList<>(), equity = new ArrayList<>();
        BigDecimal a = Money.ZERO, l = Money.ZERO, e = Money.ZERO, earnings = Money.ZERO;
        for (Row r : rows) {
            BigDecimal net = r.dec("net");
            switch (r.str("type")) {
                case "ASSET" -> { assets.add(r.with("amount", net)); a = a.add(net); }
                case "LIABILITY" -> { liabilities.add(r.with("amount", net.negate())); l = l.add(net.negate()); }
                case "EQUITY" -> { equity.add(r.with("amount", net.negate())); e = e.add(net.negate()); }
                default -> earnings = earnings.subtract(net);
            }
        }
        return map("asOf", asOf, "assets", assets, "totalAssets", a, "liabilities", liabilities, "totalLiabilities", l, "equity", equity,
                "totalEquity", e, "currentEarnings", earnings, "totalLiabilitiesAndEquity", l.add(e).add(earnings), "balanced", Money.eq(a, l.add(e).add(earnings)));
    }

    @Transactional(readOnly = true)
    public PageResult ledger(long accountId, LocalDate from, LocalDate to, int page, int size) {
        db.require("Account", "SELECT id FROM accounts WHERE tenant_id = :tenantId AND id = :id", map("id", accountId));
        return db.page("""
                l.id, j.id AS journal_id, j.entry_no, j.entry_date, j.memo, j.source_type, j.source_number, l.debit, l.credit, l.description""", """
                FROM journal_lines l JOIN journal_entries j ON j.tenant_id = l.tenant_id AND j.id = l.journal_entry_id
                 WHERE l.tenant_id = :tenantId AND l.account_id = :a AND (CAST(:from AS date) IS NULL OR j.entry_date >= :from) AND (CAST(:to AS date) IS NULL OR j.entry_date <= :to)""",
                "j.entry_date DESC, l.id DESC", map("a", accountId, "from", from, "to", to), page, size);
    }
}
