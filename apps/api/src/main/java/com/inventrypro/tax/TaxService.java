package com.inventrypro.tax;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.org.Organisation;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Resolves which tax applies on a date and records the tax sub-ledger. No rate exists in code. */
@Service
@RequiredArgsConstructor
public class TaxService {
    private final TenantDb db;

    /** A resolved rule, frozen onto the document line so that later rate changes never alter history. */
    public record Rule(Long codeId, String treatment, BigDecimal rate) {
        public static final Rule NONE = new Rule(null, "EXEMPT", BigDecimal.ZERO);
    }

    public record Amounts(BigDecimal net, BigDecimal tax, BigDecimal gross) {}

    /** Output tax: a business that is not VAT-registered on the date charges none. */
    public Rule outputRule(Organisation org, Long productTaxCodeId, LocalDate date) {
        if (!org.vatRegisteredOn(date)) return new Rule(null, "NOT_REGISTERED", BigDecimal.ZERO);
        return rule(productTaxCodeId != null ? productTaxCodeId : defaultCode(), date);
    }

    /** Input tax follows what the supplier charged, so it depends on the chosen code and not on our own registration. */
    public Rule inputRule(Long taxCodeId, LocalDate date) {
        return taxCodeId == null ? Rule.NONE : rule(taxCodeId, date);
    }

    /** Input tax is an asset only for a registered business that opts to recover it; otherwise it is part of the cost. */
    public boolean recoverable(Organisation org, LocalDate date) {
        return org.vatRegisteredOn(date) && org.isInputTaxRecoverable();
    }

    private Long defaultCode() {
        return db.one("SELECT id FROM tax_codes WHERE tenant_id = :tenantId AND kind = 'VAT' AND is_default AND is_active", Map.of()).map(r -> r.lng("id")).orElse(null);
    }

    public Rule rule(Long codeId, LocalDate date) {
        if (codeId == null) return Rule.NONE;
        Row c = db.require("Tax code", "SELECT id, name, kind, treatment, is_active FROM tax_codes WHERE tenant_id = :tenantId AND id = :id", map("id", codeId));
        if (!"STANDARD".equals(c.str("treatment"))) return new Rule(codeId, c.str("treatment"), BigDecimal.ZERO);
        Row rate = db.one("""
                SELECT rate_percent FROM tax_rates WHERE tenant_id = :tenantId AND tax_code_id = :id AND effective_from <= :d
                   AND (effective_to IS NULL OR effective_to >= :d) ORDER BY effective_from DESC LIMIT 1""", map("id", codeId, "d", date))
                .orElseThrow(() -> ApiException.rule("NO_TAX_RATE", c.str("name") + " has no rate for " + date + ". Add one under Tax settings."));
        return new Rule(codeId, "STANDARD", rate.dec("ratePercent"));
    }

    /** Tax is rounded per line; totals are sums of rounded lines, so every document adds up on paper. */
    public static Amounts compute(BigDecimal amount, BigDecimal rate, boolean inclusive) {
        BigDecimal a = Money.of(amount);
        if (inclusive) {
            BigDecimal net = Money.netOfInclusive(a, rate);
            return new Amounts(net, a.subtract(net), a);
        }
        BigDecimal tax = Money.percent(a, rate);
        return new Amounts(a, tax, a.add(tax));
    }

    public enum Direction { OUTPUT, INPUT, WHT_RECEIVABLE, WHT_PAYABLE }

    /** Signed: pass negative amounts for returns, credit notes and cancellations. */
    public void record(Direction direction, long branchId, Rule rule, BigDecimal taxable, BigDecimal tax, boolean recoverable, LocalDate date,
                       String sourceType, long sourceId, String number, String partyType, Long partyId, Long journalId) {
        if (rule.codeId() == null && Money.isZero(tax)) {
            if (direction != Direction.OUTPUT) return;
        }
        db.insert("tax_transactions", map("branch_id", branchId, "direction", direction, "tax_code_id", rule.codeId(), "treatment", rule.treatment(),
                "rate_percent", rule.rate(), "taxable_amount", taxable, "tax_amount", tax, "is_recoverable", recoverable, "transaction_date", date,
                "source_type", sourceType, "source_id", sourceId, "source_number", number, "party_type", partyId == null ? null : partyType,
                "party_id", partyId, "journal_entry_id", journalId, "created_at", Clock.now()));
    }

    /** Writes the mirror image of everything a document recorded. */
    public void reverseSource(String sourceType, long sourceId, LocalDate date, Long journalId) {
        db.update("""
                INSERT INTO tax_transactions (tenant_id, branch_id, direction, tax_code_id, treatment, rate_percent, taxable_amount, tax_amount, is_recoverable,
                       transaction_date, source_type, source_id, source_number, party_type, party_id, journal_entry_id, created_at)
                SELECT tenant_id, branch_id, direction, tax_code_id, treatment, rate_percent, -taxable_amount, -tax_amount, is_recoverable,
                       :d, :newType, source_id, source_number, party_type, party_id, :j, :now
                  FROM tax_transactions WHERE tenant_id = :tenantId AND source_type = :t AND source_id = :s""",
                map("d", date, "newType", sourceType + "_REVERSAL", "j", journalId, "now", Clock.now(), "t", sourceType, "s", sourceId));
    }
}
