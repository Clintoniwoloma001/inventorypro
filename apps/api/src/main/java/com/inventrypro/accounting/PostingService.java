package com.inventrypro.accounting;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.inventrypro.common.SqlRows.map;

/**
 * The single writer of the general ledger. Every module posts through here, inside its own transaction, so stock, money
 * and ledger commit or roll back together. Entries are never updated or deleted; corrections are reversals.
 */
@Service
@RequiredArgsConstructor
public class PostingService {
    private final TenantDb db;
    private final PeriodService periods;
    private final Numbers numbers;
    private final OrgSettings settings;

    @Transactional(propagation = Propagation.MANDATORY)
    public DocRef post(Journal j) {
        List<Journal.Line> lines = balanceBranches(j.lines);
        BigDecimal debit = lines.stream().map(Journal.Line::debit).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal credit = lines.stream().map(Journal.Line::credit).reduce(Money.ZERO, BigDecimal::add);
        if (lines.size() < 2 || debit.signum() <= 0) throw ApiException.rule("EMPTY_JOURNAL", "A journal needs at least one debit and one credit.");
        if (!Money.eq(debit, credit)) {
            throw ApiException.rule("UNBALANCED_JOURNAL", "Debits (" + debit + ") and credits (" + credit + ") must be equal.");
        }
        Row period = periods.requireOpen(j.date);
        Map<Long, Row> accounts = loadAccounts(lines);
        String no = numbers.next(DocType.JOURNAL);
        long id = db.insert("journal_entries", map("entry_no", no, "entry_date", j.date, "period_id", period.lng("id"), "entry_type", j.type,
                "source_type", j.sourceType, "source_id", j.sourceId, "source_event", j.event, "source_number", j.number, "memo", clip(j.memo, 500),
                "currency", settings.current().getCurrency(), "total_debit", debit, "total_credit", credit, "reversal_of_id", j.reversalOf,
                "posted_by", Principals.userIdOrNull(), "posted_at", Clock.now()));
        int n = 1;
        for (Journal.Line l : lines) {
            long account = l.accountId() != null ? l.accountId() : systemId(l.system());
            if (l.accountId() != null && !accounts.containsKey(account)) throw ApiException.notFound("Account");
            db.insert("journal_lines", map("journal_entry_id", id, "line_no", n++, "account_id", account, "branch_id", l.branchId(), "debit", l.debit(),
                    "credit", l.credit(), "description", clip(l.description(), 255), "party_type", l.partyType(), "party_id", l.partyId()));
        }
        return new DocRef(id, no);
    }

    private Map<Long, Row> loadAccounts(List<Journal.Line> lines) {
        List<Long> ids = lines.stream().map(Journal.Line::accountId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, Row> found = new HashMap<>();
        if (ids.isEmpty()) return found;
        for (Row a : db.list("SELECT id, name, is_postable, is_active FROM accounts WHERE tenant_id = :tenantId AND id IN (:ids)", map("ids", ids))) {
            if (!a.bool("isPostable")) throw ApiException.rule("HEADER_ACCOUNT", a.str("name") + " is a heading. Choose an account beneath it.");
            if (!a.bool("isActive")) throw ApiException.rule("ACCOUNT_INACTIVE", a.str("name") + " is not active.");
            found.put(a.lng("id"), a);
        }
        return found;
    }

    /** When one entry spans branches, the inter-branch control account keeps each branch's own books in balance. */
    private static List<Journal.Line> balanceBranches(List<Journal.Line> lines) {
        Map<Long, BigDecimal> net = new TreeMap<>();
        lines.forEach(l -> net.merge(l.branchId(), l.debit().subtract(l.credit()), BigDecimal::add));
        if (net.size() < 2) return lines;
        List<Journal.Line> out = new ArrayList<>(lines);
        net.forEach((branch, diff) -> {
            if (diff.signum() != 0) {
                out.add(new Journal.Line(null, SystemAccount.INTERBRANCH, branch, Money.of(diff.negate().max(BigDecimal.ZERO)),
                        Money.of(diff.max(BigDecimal.ZERO)), "Inter-branch control", null, null));
            }
        });
        return out;
    }

    public long systemId(SystemAccount key) {
        return db.one("SELECT id FROM accounts WHERE tenant_id = :tenantId AND system_key = :k", map("k", key))
                .orElseThrow(() -> new IllegalStateException("System account missing: " + key)).lng("id");
    }

    /**
     * Posts the mirror image of an entry. {@code date} must fall in an open period, so a closed month is corrected in the
     * current one. A unique key guarantees an entry is reversed at most once.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public DocRef reverse(long entryId, LocalDate date, String reason) {
        Row e = db.require("Journal", "SELECT * FROM journal_entries WHERE tenant_id = :tenantId AND id = :id", map("id", entryId));
        if ("REVERSAL".equals(e.str("entryType"))) throw ApiException.rule("IS_REVERSAL", "A reversal cannot itself be reversed. Post a new journal instead.");
        if (db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId AND reversal_of_id = :id", map("id", entryId)) > 0) {
            throw ApiException.conflict("ALREADY_REVERSED", e.str("entryNo") + " has already been reversed.");
        }
        if (date.isBefore(e.date("entryDate"))) throw ApiException.rule("REVERSAL_DATE", "The reversal cannot be dated before the original entry.");
        Journal r = Journal.of(Journal.Type.REVERSAL, date, e.str("sourceType"), e.lng("sourceId"), clip("REV:" + e.str("entryNo"), 30),
                e.str("sourceNumber"), "Reversal of " + e.str("entryNo") + ": " + reason);
        r.reversalOf = entryId;
        for (Row l : db.list("SELECT * FROM journal_lines WHERE tenant_id = :tenantId AND journal_entry_id = :id ORDER BY line_no", map("id", entryId))) {
            r.party(l.str("partyType"), l.lng("partyId"));
            if (l.dec("debit").signum() > 0) r.cr(l.lng("accountId"), l.lng("branchId"), l.dec("debit"), l.str("description"));
            else r.dr(l.lng("accountId"), l.lng("branchId"), l.dec("credit"), l.str("description"));
        }
        requireNotReconciled(entryId);
        return post(r);
    }

    /** Reverses every entry raised by a document, e.g. both the sale and its cost entry. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseSource(String sourceType, long sourceId, LocalDate date, String reason) {
        List<Row> entries = db.list("""
                SELECT j.id FROM journal_entries j WHERE j.tenant_id = :tenantId AND j.source_type = :t AND j.source_id = :s AND j.entry_type <> 'REVERSAL'
                   AND NOT EXISTS (SELECT 1 FROM journal_entries r WHERE r.tenant_id = j.tenant_id AND r.reversal_of_id = j.id) ORDER BY j.id""",
                map("t", sourceType, "s", sourceId));
        if (entries.isEmpty()) throw new IllegalStateException("No journal to reverse for " + sourceType + " " + sourceId);
        entries.forEach(e -> reverse(e.lng("id"), date, reason));
    }

    private void requireNotReconciled(long entryId) {
        if (db.count("""
                SELECT COUNT(*) FROM reconciliation_items i JOIN bank_reconciliations b ON b.tenant_id = i.tenant_id AND b.id = i.reconciliation_id
                  JOIN journal_lines l ON l.tenant_id = i.tenant_id AND l.id = i.journal_line_id
                 WHERE i.tenant_id = :tenantId AND l.journal_entry_id = :e AND b.status = 'COMPLETED'""", map("e", entryId)) > 0) {
            throw ApiException.rule("RECONCILED", "This transaction is part of a completed bank reconciliation. Record a refund or adjusting entry instead.");
        }
    }

    private static String clip(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }
}
