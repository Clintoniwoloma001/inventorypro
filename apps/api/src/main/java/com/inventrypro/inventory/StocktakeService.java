package com.inventrypro.inventory;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * A stock count (audit) of a shop or the warehouse: what the records say against what is on the shelf. The record is read
 * at the moment each product is counted and only the difference is posted at the end, so selling may go on during a count.
 */
@Service
@RequiredArgsConstructor
public class StocktakeService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final StockLedger ledger;
    private final StockCorrections corrections;
    private final AuditService audit;

    public record Start(@NotNull Long warehouseId, @Size(max = 500) String notes) {}

    /** A null count clears what was entered. */
    public record Counted(@NotNull Long productId, @DecimalMin("0") @DecimalMax("999999999") BigDecimal quantity, @Size(max = 255) String notes) {}

    public record Counts(@NotEmpty @Size(max = 500) List<@Valid Counted> lines) {}

    @Transactional(readOnly = true)
    public PageResult list(Long warehouseId, int page, int size) {
        return db.page("""
                s.id, s.stocktake_no, s.warehouse_id, w.name AS warehouse_name, s.count_date, s.status, s.notes, s.created_at, s.approved_at, u.full_name AS created_by_name, a.full_name AS approved_by_name,
                (SELECT COUNT(*) FROM stocktake_lines l WHERE l.tenant_id = s.tenant_id AND l.stocktake_id = s.id) AS products,
                (SELECT COUNT(*) FROM stocktake_lines l WHERE l.tenant_id = s.tenant_id AND l.stocktake_id = s.id AND l.counted_quantity IS NOT NULL) AS counted,
                (SELECT COUNT(*) FROM stocktake_lines l WHERE l.tenant_id = s.tenant_id AND l.stocktake_id = s.id AND l.variance_quantity <> 0) AS different""", """
                FROM stocktakes s JOIN warehouses w ON w.tenant_id = s.tenant_id AND w.id = s.warehouse_id
                  LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.created_by LEFT JOIN users a ON a.tenant_id = s.tenant_id AND a.id = s.approved_by
                 WHERE s.tenant_id = :tenantId AND (CAST(:w AS bigint) IS NULL OR s.warehouse_id = :w)""" + BranchScope.clause("s.branch_id") + Locations.visible("w"),
                "s.id DESC", BranchScope.params(map("w", warehouseId)), page, size);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row s = visible(id, false);
        List<Row> lines = db.list("""
                SELECT l.product_id, p.sku, p.barcode, p.name, c.name AS category_name, u.code AS unit_code, u.allows_fraction, l.system_quantity, l.counted_quantity, l.variance_quantity,
                       l.variance_value, l.notes, COALESCE(b.quantity, 0) AS quantity_now
                  FROM stocktake_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                  JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                  LEFT JOIN stock_balances b ON b.tenant_id = l.tenant_id AND b.product_id = l.product_id AND b.warehouse_id = :w
                 WHERE l.tenant_id = :tenantId AND l.stocktake_id = :id ORDER BY p.name""", map("id", id, "w", s.lng("warehouseId")));
        int counted = 0, matched = 0, shorter = 0, over = 0;
        BigDecimal missing = Money.ZERO, extra = Money.ZERO;
        for (Row l : lines) {
            if (l.get("countedQuantity") == null) continue;
            counted++;
            int sign = l.dec("varianceQuantity").signum();
            if (sign == 0) matched++;
            else if (sign < 0) {
                shorter++;
                missing = missing.add(l.dec("varianceValue").abs());
            } else {
                over++;
                extra = extra.add(l.dec("varianceValue"));
            }
        }
        Row summary = new Row().with("products", lines.size()).with("counted", counted).with("matched", matched).with("short", shorter).with("over", over)
                .with("missingValue", missing).with("extraValue", extra);
        if (!Principals.can("products.view_cost")) {
            lines.forEach(l -> l.remove("varianceValue"));
            summary.remove("missingValue");
            summary.remove("extraValue");
        }
        return s.with("lines", lines).with("summary", summary);
    }

    @Transactional
    public Row start(Start r) {
        Row w = settings.tradingWarehouse(r.warehouseId());
        if (db.count("SELECT COUNT(*) FROM stocktakes WHERE tenant_id = :tenantId AND warehouse_id = :w AND status IN ('COUNTING','SUBMITTED')", map("w", r.warehouseId())) > 0) {
            throw ApiException.conflict("COUNT_OPEN", w.str("name") + " is already being counted. Finish or cancel that count first.");
        }
        String no = numbers.next(DocType.STOCKTAKE);
        long id = db.insertDoc("stocktakes", map("stocktake_no", no, "warehouse_id", r.warehouseId(), "branch_id", w.lng("branchId"), "count_date", settings.today(),
                "status", "COUNTING", "notes", r.notes()));
        // Serial and batch products are counted one by one elsewhere; a plain quantity would not say which ones are missing.
        int n = db.update("""
                INSERT INTO stocktake_lines (tenant_id, stocktake_id, product_id, system_quantity)
                SELECT p.tenant_id, :id, p.id, COALESCE(b.quantity, 0) FROM products p
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked AND NOT p.track_serial AND NOT p.track_batch""",
                map("id", id, "w", r.warehouseId()));
        if (n == 0) throw ApiException.rule("NO_PRODUCTS", "There are no products to count yet.");
        audit.record("STOCK_COUNT_STARTED", "STOCKTAKE", id, "Started stock count " + no + " in " + w.str("name"), w.lng("branchId"), null);
        return get(id);
    }

    @Transactional
    public Row count(long id, Counts r) {
        Row s = visible(id, true);
        if (!"COUNTING".equals(s.str("status")) && !("SUBMITTED".equals(s.str("status")) && Principals.can("inventory.stocktake_approve"))) {
            throw ApiException.conflict("NOT_COUNTING", s.str("stocktakeNo") + " is no longer being counted.");
        }
        long w = s.lng("warehouseId");
        for (Counted c : r.lines()) {
            Row p = db.require("Product in this count", """
                    SELECT p.name, p.purchase_price, u.code AS unit_code, u.allows_fraction, COALESCE(b.quantity, 0) AS quantity, COALESCE(b.total_value, 0) AS value
                      FROM stocktake_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                      LEFT JOIN stock_balances b ON b.tenant_id = l.tenant_id AND b.product_id = l.product_id AND b.warehouse_id = :w
                     WHERE l.tenant_id = :tenantId AND l.stocktake_id = :id AND l.product_id = :p""", map("id", id, "p", c.productId(), "w", w));
            BigDecimal counted = c.quantity() == null ? null : InventoryService.quantity(p, c.quantity()), held = p.dec("quantity");
            BigDecimal variance = counted == null ? null : counted.subtract(held);
            BigDecimal cost = held.signum() > 0 ? Money.unitCost(p.dec("value"), held) : p.dec("purchasePrice");
            db.update("""
                    UPDATE stocktake_lines SET system_quantity = :s, counted_quantity = :c, variance_quantity = :v, variance_value = :val, notes = :n
                     WHERE tenant_id = :tenantId AND stocktake_id = :id AND product_id = :p""",
                    map("s", held, "c", counted, "v", variance, "val", variance == null ? null : Money.times(cost, variance), "n", c.notes(), "id", id, "p", c.productId()));
        }
        db.update("UPDATE stocktakes SET updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        return get(id);
    }

    /** The person who counted is done; somebody who may approve checks it and corrects the stock. */
    @Transactional
    public Row submit(long id) {
        Row s = visible(id, true);
        requireCounted(id);
        db.updateOne("UPDATE stocktakes SET status = 'SUBMITTED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'COUNTING'",
                map("now", Clock.now(), "id", id), "NOT_COUNTING", s.str("stocktakeNo") + " is no longer being counted.");
        audit.record("STOCK_COUNT_SUBMITTED", "STOCKTAKE", id, "Submitted stock count " + s.str("stocktakeNo") + " of " + s.str("warehouseName") + " for approval", s.lng("branchId"), null);
        return get(id);
    }

    /** Corrects the stock to the count. Products nobody counted stay as they are. */
    @Transactional
    public Row approve(long id) {
        Row s = visible(id, true);
        requireCounted(id);
        db.updateOne("UPDATE stocktakes SET status = 'APPROVED', approved_by = :u, approved_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('COUNTING','SUBMITTED')",
                map("u", Principals.userIdOrNull(), "now", Clock.now(), "id", id), "FINISHED", s.str("stocktakeNo") + " has already been finished.");
        Map<Long, BigDecimal> changes = new LinkedHashMap<>();
        db.list("SELECT product_id, variance_quantity FROM stocktake_lines WHERE tenant_id = :tenantId AND stocktake_id = :id AND variance_quantity <> 0 ORDER BY product_id", map("id", id))
                .forEach(l -> changes.put(l.lng("productId"), l.dec("varianceQuantity")));
        ledger.lock(changes.keySet().stream().map(p -> new StockLedger.Key(p, s.lng("warehouseId"))).toList());
        int n = corrections.apply(s.lng("warehouseId"), changes, "Stock count " + s.str("stocktakeNo"));
        Row done = get(id);
        Row sum = (Row) done.get("summary");
        audit.record("STOCK_COUNT_APPROVED", "STOCKTAKE", id, "Finished stock count " + s.str("stocktakeNo") + " of " + s.str("warehouseName") + ": " + sum.integer("counted") + " counted, "
                + sum.integer("matched") + " correct, " + sum.integer("short") + " short, " + sum.integer("over") + " over. Stock corrected for " + n, s.lng("branchId"), map("summary", sum));
        return done;
    }

    @Transactional
    public Row cancel(long id) {
        Row s = visible(id, true);
        db.updateOne("UPDATE stocktakes SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('COUNTING','SUBMITTED')",
                map("now", Clock.now(), "id", id), "FINISHED", s.str("stocktakeNo") + " has already been finished.");
        audit.record("STOCK_COUNT_CANCELLED", "STOCKTAKE", id, "Cancelled stock count " + s.str("stocktakeNo") + " of " + s.str("warehouseName"), s.lng("branchId"), null);
        return get(id);
    }

    private void requireCounted(long id) {
        if (db.count("SELECT COUNT(*) FROM stocktake_lines WHERE tenant_id = :tenantId AND stocktake_id = :id AND counted_quantity IS NOT NULL", map("id", id)) == 0) {
            throw ApiException.rule("NOTHING_COUNTED", "Enter the count of at least one product first.");
        }
    }

    /** Staff see counts of their own branches' shops; only the owner sees the warehouse's. */
    private Row visible(long id, boolean lock) {
        Row s = db.require("Stock count", """
                SELECT s.id, s.stocktake_no, s.warehouse_id, s.branch_id, s.count_date, s.status, s.notes, s.created_at, s.approved_at, w.name AS warehouse_name, w.kind AS warehouse_kind,
                       (SELECT full_name FROM users u WHERE u.tenant_id = s.tenant_id AND u.id = s.created_by) AS created_by_name,
                       (SELECT full_name FROM users u WHERE u.tenant_id = s.tenant_id AND u.id = s.approved_by) AS approved_by_name
                  FROM stocktakes s JOIN warehouses w ON w.tenant_id = s.tenant_id AND w.id = s.warehouse_id
                 WHERE s.tenant_id = :tenantId AND s.id = :id""" + Locations.visible("w") + (lock ? " FOR UPDATE OF s" : ""), map("id", id));
        Principals.requireBranch(s.lng("branchId"));
        return s;
    }
}
