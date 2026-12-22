package com.inventrypro.accounting;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/**
 * Receivable and payable sub-ledger. Each document that touches a control account adds an item, and allocations match
 * settlements to charges. For every party, open charges minus open settlements equals their balance in the ledger.
 */
@Component
@RequiredArgsConstructor
public class OpenItems {
    private final TenantDb db;

    public enum Party {
        CUSTOMER("customer_id", "customers"), SUPPLIER("supplier_id", "suppliers");
        public final String column;
        public final String table;

        Party(String column, String table) {
            this.column = column;
            this.table = table;
        }
    }

    public enum Side { CHARGE, SETTLEMENT }

    public record Allocation(Long itemId, BigDecimal amount) {}

    /** Locks the party row, which serialises credit checks and allocations for that party. */
    public Row lockParty(Party party, long id) {
        return db.require(party == Party.CUSTOMER ? "Customer" : "Supplier",
                "SELECT * FROM " + party.table + " WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    public long add(Party party, long partyId, long branchId, Side side, String docType, long docId, String number, LocalDate date, LocalDate due,
                    BigDecimal amount, String memo) {
        return db.insertDoc("open_items", map("party_type", party, party.column, partyId, "branch_id", branchId, "side", side, "doc_type", docType,
                "doc_id", docId, "doc_number", number, "doc_date", date, "due_date", due, "amount", amount, "open_amount", amount, "memo", memo));
    }

    public BigDecimal balance(Party party, long partyId) {
        return db.decimal("SELECT COALESCE(SUM(CASE WHEN side = 'CHARGE' THEN open_amount ELSE -open_amount END), 0) FROM open_items WHERE tenant_id = :tenantId AND "
                + party.column + " = :p", map("p", partyId));
    }

    public Row find(Party party, String docType, long docId) {
        return db.one("SELECT * FROM open_items WHERE tenant_id = :tenantId AND party_type = :p AND doc_type = :t AND doc_id = :d FOR UPDATE",
                map("p", party, "t", docType, "d", docId)).orElse(null);
    }

    public void allocate(long chargeId, long settlementId, BigDecimal amount, LocalDate date) {
        reduce(chargeId, "CHARGE", amount);
        reduce(settlementId, "SETTLEMENT", amount);
        if (db.count("""
                SELECT COUNT(*) FROM open_items c JOIN open_items s ON s.tenant_id = c.tenant_id AND s.id = :s
                 WHERE c.tenant_id = :tenantId AND c.id = :c AND c.customer_id IS NOT DISTINCT FROM s.customer_id AND c.supplier_id IS NOT DISTINCT FROM s.supplier_id""",
                map("c", chargeId, "s", settlementId)) != 1) {
            throw ApiException.rule("PARTY_MISMATCH", "A payment can only settle documents of the same customer or supplier.");
        }
        db.insert("open_item_allocations", map("charge_item_id", chargeId, "settlement_item_id", settlementId, "amount", amount, "allocated_on", date,
                "created_by", Principals.userIdOrNull(), "created_at", Clock.now()));
    }

    private void reduce(long id, String side, BigDecimal amount) {
        int n = db.update("""
                UPDATE open_items SET open_amount = open_amount - :a, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id AND side = :side AND open_amount >= :a""", map("a", amount, "now", Clock.now(), "id", id, "side", side));
        if (n != 1) throw ApiException.rule("OVER_ALLOCATED", "The amount is more than what is still open on that document.");
    }

    /** Applies a settlement to the documents the user chose, or to the oldest due documents first. Any rest stays as credit. */
    public void settle(Party party, long partyId, long settlementId, BigDecimal amount, List<Allocation> chosen, LocalDate date) {
        if (chosen != null && !chosen.isEmpty()) {
            BigDecimal total = chosen.stream().map(a -> Money.of(a.amount())).reduce(Money.ZERO, BigDecimal::add);
            if (total.compareTo(amount) > 0) throw ApiException.rule("OVER_ALLOCATED", "You allocated more than the payment.");
            for (Allocation a : chosen) {
                if (a.amount() == null || a.amount().signum() <= 0) throw ApiException.badRequest("INVALID_AMOUNT", "Allocated amounts must be above zero.");
                db.require("Document", "SELECT id FROM open_items WHERE tenant_id = :tenantId AND id = :id AND " + party.column + " = :p", map("id", a.itemId(), "p", partyId));
                allocate(a.itemId(), settlementId, Money.of(a.amount()), date);
            }
            return;
        }
        BigDecimal left = amount;
        for (Row c : db.list("SELECT id, open_amount FROM open_items WHERE tenant_id = :tenantId AND " + party.column
                + " = :p AND side = 'CHARGE' AND open_amount > 0 ORDER BY due_date, id FOR UPDATE", map("p", partyId))) {
            if (left.signum() <= 0) break;
            BigDecimal part = left.min(c.dec("openAmount"));
            allocate(c.lng("id"), settlementId, part, date);
            left = left.subtract(part);
        }
    }

    /** Undoes the matching of a settlement, reopening what it had paid. */
    public void releaseSettlement(long settlementId) {
        for (Row a : db.list("SELECT * FROM open_item_allocations WHERE tenant_id = :tenantId AND settlement_item_id = :s AND reversed_at IS NULL FOR UPDATE", map("s", settlementId))) {
            for (Long item : List.of(a.lng("chargeItemId"), a.lng("settlementItemId"))) {
                db.update("UPDATE open_items SET open_amount = open_amount + :a, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                        map("a", a.dec("amount"), "now", Clock.now(), "id", item));
            }
            db.update("UPDATE open_item_allocations SET reversed_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", a.lng("id")));
        }
    }
}
