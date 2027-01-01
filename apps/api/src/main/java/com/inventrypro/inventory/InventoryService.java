package com.inventrypro.inventory;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/** Stock levels, movement history, adjustments, opening stock and re-order suggestions. */
@Service
@RequiredArgsConstructor
public class InventoryService {
    private final TenantDb db;
    private final StockLedger ledger;
    private final PostingService posting;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;
    private final com.inventrypro.audit.LossPrevention flags;

    public record OpeningLine(@NotNull Long productId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity, @NotNull @DecimalMin("0") BigDecimal unitCost) {}

    public record OpeningRequest(@NotNull Long warehouseId, LocalDate date, @Size(max = 500) String notes, @NotEmpty @Size(max = 500) List<@Valid OpeningLine> lines) {}

    /** quantity is signed: positive adds stock, negative removes it. unitCost applies to additions only. */
    public record AdjustmentLine(@NotNull Long productId, @NotNull BigDecimal quantity, @DecimalMin("0") BigDecimal unitCost) {}

    public record AdjustmentRequest(@NotNull Long warehouseId, LocalDate date,
                                    @NotNull @Pattern(regexp = "DAMAGE|LOSS|THEFT|FOUND|CORRECTION|INTERNAL_USE|EXPIRED") String reason,
                                    @Size(max = 500) String notes, @NotEmpty @Size(max = 200) List<@Valid AdjustmentLine> lines) {}

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public PageResult stock(long warehouseId, String q, String filter, Long categoryId, int page, int size) {
        requireVisible(warehouseId);
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        String level = "COALESCE(b.quantity, 0)";
        String where = """
                FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  JOIN warehouses w ON w.tenant_id = p.tenant_id AND w.id = :w
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = w.id
                  LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked
                   AND (CAST(:like AS text) IS NULL OR p.name ILIKE :like OR p.sku ILIKE :like OR p.barcode = :q) AND (CAST(:cat AS bigint) IS NULL OR p.category_id = :cat)""";
        if ("low".equals(filter)) where += " AND p.reorder_level > 0 AND " + level + " > 0 AND " + level + " <= p.reorder_level";
        else if ("out".equals(filter)) where += " AND " + level + " <= 0";
        else if ("attention".equals(filter)) where += " AND (" + level + " <= 0 OR (p.reorder_level > 0 AND " + level + " <= p.reorder_level))";
        PageResult r = db.page("""
                p.id AS product_id, p.sku, p.barcode, p.name, c.name AS category_name, u.code AS unit_code, p.reorder_level, p.reorder_quantity,
                p.selling_price, p.purchase_price, w.id AS warehouse_id, w.name AS warehouse_name,
                COALESCE(b.quantity, 0) AS quantity, COALESCE(b.reserved_quantity, 0) AS reserved, COALESCE(b.quantity - b.reserved_quantity, 0) AS available,
                COALESCE(b.total_value, 0) AS value, CASE WHEN COALESCE(b.quantity, 0) > 0 THEN b.total_value / b.quantity ELSE p.purchase_price END AS average_cost,
                CASE WHEN COALESCE(b.quantity, 0) <= 0 THEN 'OUT' WHEN p.reorder_level > 0 AND b.quantity <= p.reorder_level THEN 'LOW' ELSE 'OK' END AS stock_status,
                (SELECT COALESCE(SUM(l.base_quantity - l.received_quantity), 0) FROM purchase_order_lines l JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id
                  WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND o.warehouse_id = w.id AND o.status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED')) AS on_order""",
                where, "CASE WHEN COALESCE(b.quantity, 0) <= 0 THEN 0 WHEN p.reorder_level > 0 AND b.quantity <= p.reorder_level THEN 1 ELSE 2 END, p.name",
                map("w", warehouseId, "like", like, "q", q == null ? null : q.trim(), "cat", categoryId), page, size);
        ledger.expiry(r.items(), "productId", List.of(warehouseId), settings.today());
        if (!com.inventrypro.security.Principals.can("products.view_cost")) {
            r.items().forEach(i -> {
                i.remove("value");
                i.remove("averageCost");
                i.remove("purchasePrice");
            });
        }
        return r;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> summary(long warehouseId) {
        requireVisible(warehouseId);
        Row s = db.require("Stock", """
                SELECT COUNT(*) AS products,
                       COALESCE(COUNT(*) FILTER (WHERE COALESCE(b.quantity, 0) <= 0), 0) AS out_of_stock,
                       COALESCE(COUNT(*) FILTER (WHERE p.reorder_level > 0 AND COALESCE(b.quantity, 0) > 0 AND b.quantity <= p.reorder_level), 0) AS low_stock,
                       COALESCE(SUM(b.total_value), 0) AS value
                  FROM products p LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked""", map("w", warehouseId));
        if (!com.inventrypro.security.Principals.can("products.view_cost")) s.remove("value");
        return s;
    }

    /** Staff limited to some branches only see the stock of those branches. */
    private Row requireVisible(long warehouseId) {
        Row w = db.require("Warehouse", "SELECT id, name, kind, branch_id FROM warehouses WHERE tenant_id = :tenantId AND id = :id", map("id", warehouseId));
        if (Locations.WAREHOUSE.equals(w.str("kind")) && !Locations.seesWarehouses()) {
            throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner sees the warehouse.");
        }
        com.inventrypro.security.Principals.requireBranch(w.lng("branchId"));
        return w;
    }

    @Transactional(readOnly = true)
    public PageResult movements(Long productId, Long warehouseId, String type, LocalDate from, LocalDate to, int page, int size) {
        PageResult r = db.page("""
                m.id, m.movement_type, m.movement_date, m.product_id, p.name AS product_name, p.sku, u.code AS unit_code, m.warehouse_id, w.name AS warehouse_name,
                m.quantity, m.value, m.unit_cost, m.balance_quantity, m.balance_value, m.source_type, m.source_id, m.source_number, m.batch_no, m.notes,
                m.created_at, us.full_name AS created_by_name""", """
                FROM stock_movements m JOIN products p ON p.tenant_id = m.tenant_id AND p.id = m.product_id
                  JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id
                  LEFT JOIN users us ON us.tenant_id = m.tenant_id AND us.id = m.created_by
                 WHERE m.tenant_id = :tenantId AND (CAST(:p AS bigint) IS NULL OR m.product_id = :p) AND (CAST(:w AS bigint) IS NULL OR m.warehouse_id = :w)
                   AND (CAST(:t AS text) IS NULL OR m.movement_type = :t) AND (CAST(:from AS date) IS NULL OR m.movement_date >= :from) AND (CAST(:to AS date) IS NULL OR m.movement_date <= :to)"""
                        + com.inventrypro.common.BranchScope.clause("m.branch_id") + Locations.visible("w"),
                "m.id DESC", com.inventrypro.common.BranchScope.params(map("p", productId, "w", warehouseId, "t", type == null || type.isBlank() ? null : type, "from", from, "to", to)), page, size);
        if (!com.inventrypro.security.Principals.can("products.view_cost")) {
            r.items().forEach(i -> {
                i.remove("value");
                i.remove("unitCost");
                i.remove("balanceValue");
            });
        }
        return r;
    }

    @Transactional(readOnly = true)
    public PageResult adjustments(int page, int size) {
        return db.page("""
                a.id, a.adjustment_no, a.adjustment_date, a.reason, a.notes, a.total_value, w.name AS warehouse_name, u.full_name AS created_by_name,
                (SELECT COUNT(*) FROM stock_adjustment_lines l WHERE l.tenant_id = a.tenant_id AND l.adjustment_id = a.id) AS line_count""", """
                FROM stock_adjustments a JOIN warehouses w ON w.tenant_id = a.tenant_id AND w.id = a.warehouse_id
                  LEFT JOIN users u ON u.tenant_id = a.tenant_id AND u.id = a.created_by
                 WHERE a.tenant_id = :tenantId""" + com.inventrypro.common.BranchScope.clause("a.branch_id") + Locations.visible("w"),
                "a.id DESC", com.inventrypro.common.BranchScope.params(map()), page, size);
    }

    /**
     * Products at or below their re-order level, with what is already on order, a suggested quantity and the supplier to
     * buy from: the product's preferred supplier, otherwise whoever supplied it last.
     */
    @Transactional(readOnly = true)
    public List<Row> reorder(long warehouseId, boolean includeAll) {
        // A warehouse is re-ordered against its own levels; a shop against the product's shop levels. Only the owner sees the warehouse.
        Row loc = requireVisible(warehouseId);
        boolean warehouse = Locations.WAREHOUSE.equals(loc.str("kind"));
        String levelCol = warehouse ? "COALESCE(p.warehouse_reorder_level, 0)" : "p.reorder_level";
        String targetCol = warehouse ? "COALESCE(p.warehouse_reorder_quantity, 0)" : "p.reorder_quantity";
        String due = warehouse
                ? "(" + levelCol + " > 0 AND COALESCE(b.quantity, 0) <= " + levelCol + ") OR (COALESCE(b.quantity, 0) <= 0 AND b.id IS NOT NULL)"
                : "COALESCE(b.quantity, 0) <= 0 OR (p.reorder_level > 0 AND COALESCE(b.quantity, 0) <= p.reorder_level)";
        String inWarehouse = !warehouse && Locations.seesWarehouses()
                ? "(SELECT COALESCE(SUM(x.quantity), 0) FROM stock_balances x JOIN warehouses xw ON xw.tenant_id = x.tenant_id AND xw.id = x.warehouse_id"
                  + " WHERE x.tenant_id = p.tenant_id AND x.product_id = p.id AND xw.kind = 'WAREHOUSE' AND xw.status = 'ACTIVE')"
                : "NULL";
        List<Row> rows = db.list("""
                SELECT p.id AS product_id, p.sku, p.name, u.code AS unit_code,\s""" + levelCol + " AS reorder_level, " + targetCol + " AS reorder_quantity, " + inWarehouse + " AS in_warehouse, " + """
                p.purchase_price, p.tax_code_id,
                       COALESCE(b.quantity, 0) AS quantity, (""" + due + """
                       ) AS due,
                       (SELECT COALESCE(SUM(l.quantity), 0) FROM stock_transfer_lines l JOIN stock_transfers t ON t.tenant_id = l.tenant_id AND t.id = l.transfer_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND t.to_warehouse_id = :w AND t.status IN ('REQUESTED','IN_TRANSIT')) AS incoming,
                       (SELECT COALESCE(SUM(l.base_quantity - l.received_quantity), 0) FROM purchase_order_lines l JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND o.warehouse_id = :w AND o.status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED')) AS on_order,
                       COALESCE(p.preferred_supplier_id, (SELECT o.supplier_id FROM purchase_order_lines l JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND o.status <> 'CANCELLED' ORDER BY o.order_date DESC, o.id DESC LIMIT 1)) AS supplier_id,
                       (SELECT l.unit_price FROM purchase_order_lines l JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND o.status <> 'CANCELLED' ORDER BY o.order_date DESC, o.id DESC LIMIT 1) AS last_price
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked
                   AND (:all OR\s""" + due + """
                   )
                 ORDER BY COALESCE(b.quantity, 0) > 0, p.name LIMIT 5000""", map("w", warehouseId, "all", includeAll));
        Map<Long, Row> suppliers = db.list("SELECT id, name FROM suppliers WHERE tenant_id = :tenantId").stream().collect(Collectors.toMap(r -> r.lng("id"), Function.identity()));
        for (Row r : rows) {
            BigDecimal qty = r.dec("quantity");
            BigDecimal level = r.dec("reorderLevel");
            BigDecimal target = r.dec("reorderQuantity").signum() > 0 ? r.dec("reorderQuantity") : level.multiply(BigDecimal.TWO).subtract(qty).max(level).max(BigDecimal.ONE);
            BigDecimal suggested = target.subtract(r.dec("onOrder")).subtract(r.dec("incoming")).max(BigDecimal.ZERO);
            r.with("suggestedQuantity", suggested.setScale(0, java.math.RoundingMode.CEILING));
            r.with("unitPrice", r.get("lastPrice") != null ? r.dec("lastPrice") : r.dec("purchasePrice"));
            Row s = r.lng("supplierId") == null ? null : suppliers.get(r.lng("supplierId"));
            r.with("supplierName", s == null ? null : s.str("name"));
        }
        return rows;
    }

    // ------------------------------------------------------------------ posting

    /** Stock the business already held before it started using InventryPro. Balanced against Opening Balance Equity. */
    @Transactional
    public DocRef opening(OpeningRequest r) {
        Row wh = settings.tradingWarehouse(r.warehouseId());
        LocalDate date = settings.postingDate(r.date());
        long branch = wh.lng("branchId");
        Map<Long, Row> products = products(r.lines().stream().map(OpeningLine::productId).toList());
        ledger.lock(r.lines().stream().map(l -> new StockLedger.Key(l.productId(), r.warehouseId())).toList());
        String no = numbers.next(DocType.ADJUSTMENT);
        long id = db.insertDoc("stock_adjustments", map("adjustment_no", no, "warehouse_id", r.warehouseId(), "branch_id", branch, "adjustment_date", date,
                "reason", "OPENING", "notes", r.notes(), "total_value", 0));
        BigDecimal total = Money.ZERO;
        int n = 1;
        for (OpeningLine l : r.lines()) {
            Row p = products.get(l.productId());
            BigDecimal qty = quantity(p, l.quantity());
            BigDecimal value = Money.times(l.unitCost(), qty);
            long lineId = db.insert("stock_adjustment_lines", map("adjustment_id", id, "line_no", n++, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"),
                    "quantity", qty, "base_quantity", qty, "unit_cost", l.unitCost(), "value", value));
            ledger.receive("OPENING", p.lng("id"), r.warehouseId(), qty, value, date, new StockLedger.Source("ADJUSTMENT", id, lineId, no), null, null, "Opening stock");
            total = total.add(value);
        }
        db.update("UPDATE stock_adjustments SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", total, "id", id));
        if (total.signum() > 0) {
            posting.post(Journal.of(Journal.Type.OPENING, date, "ADJUSTMENT", id, "POSTED", no, "Opening stock " + no)
                    .dr(SystemAccount.INVENTORY, branch, total, "Opening stock").cr(SystemAccount.OPENING_EQUITY, branch, total, "Opening stock"));
        }
        audit.record("OPENING_STOCK", "ADJUSTMENT", id, "Entered opening stock " + no + " worth " + total, branch, null);
        return new DocRef(id, no);
    }

    /** Counts, damage, theft and finds. Removals leave at average cost; additions come in at the cost given. */
    @Transactional
    public DocRef adjust(AdjustmentRequest r) {
        Row wh = settings.tradingWarehouse(r.warehouseId());
        LocalDate date = settings.postingDate(r.date());
        long branch = wh.lng("branchId");
        if (r.lines().stream().anyMatch(l -> l.quantity().signum() == 0)) throw ApiException.badRequest("ZERO_QUANTITY", "Every line needs a quantity to add or remove.");
        Map<Long, Row> products = products(r.lines().stream().map(AdjustmentLine::productId).toList());
        ledger.lock(r.lines().stream().map(l -> new StockLedger.Key(l.productId(), r.warehouseId())).toList());
        String no = numbers.next(DocType.ADJUSTMENT);
        long id = db.insertDoc("stock_adjustments", map("adjustment_no", no, "warehouse_id", r.warehouseId(), "branch_id", branch, "adjustment_date", date,
                "reason", r.reason(), "notes", r.notes(), "total_value", 0));
        BigDecimal added = Money.ZERO;
        BigDecimal removed = Money.ZERO;
        int n = 1;
        StringBuilder summary = new StringBuilder();
        for (AdjustmentLine l : r.lines()) {
            Row p = products.get(l.productId());
            BigDecimal qty = quantity(p, l.quantity().abs());
            StockLedger.Source src;
            if (l.quantity().signum() > 0) {
                BigDecimal cost = l.unitCost() != null ? l.unitCost() : averageCost(p.lng("id"), r.warehouseId(), p.dec("purchasePrice"));
                BigDecimal value = Money.times(cost, qty);
                long lineId = db.insert("stock_adjustment_lines", map("adjustment_id", id, "line_no", n++, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"),
                        "quantity", qty, "base_quantity", qty, "unit_cost", cost, "value", value));
                src = new StockLedger.Source("ADJUSTMENT", id, lineId, no);
                ledger.receive("ADJUSTMENT_IN", p.lng("id"), r.warehouseId(), qty, value, date, src, null, null, r.reason());
                added = added.add(value);
            } else {
                long lineId = db.insert("stock_adjustment_lines", map("adjustment_id", id, "line_no", n++, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"),
                        "quantity", qty.negate(), "base_quantity", qty.negate(), "unit_cost", BigDecimal.ZERO, "value", BigDecimal.ZERO));
                src = new StockLedger.Source("ADJUSTMENT", id, lineId, no);
                String type = List.of("DAMAGE", "EXPIRED").contains(r.reason()) ? "DAMAGE" : "ADJUSTMENT_OUT";
                BigDecimal value = ledger.issue(type, p.lng("id"), r.warehouseId(), qty, date, src, null, null, r.reason());
                db.update("UPDATE stock_adjustment_lines SET unit_cost = :c, value = :v WHERE tenant_id = :tenantId AND id = :id",
                        map("c", Money.unitCost(value, qty), "v", value.negate(), "id", lineId));
                removed = removed.add(value);
            }
            if (summary.length() < 200) summary.append(summary.isEmpty() ? "" : ", ").append(l.quantity().stripTrailingZeros().toPlainString()).append(" ").append(p.str("name"));
        }
        db.update("UPDATE stock_adjustments SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", added.subtract(removed), "id", id));
        SystemAccount lossAccount = "INTERNAL_USE".equals(r.reason()) ? SystemAccount.INTERNAL_USE : SystemAccount.STOCK_LOSS;
        Journal j = Journal.of(date, "ADJUSTMENT", id, "POSTED", no, "Stock adjustment " + no + " (" + r.reason().toLowerCase().replace('_', ' ') + ")")
                .dr(SystemAccount.INVENTORY, branch, added, "Stock added").cr(SystemAccount.STOCK_GAIN, branch, added, "Stock found or corrected")
                .dr(lossAccount, branch, removed, "Stock removed").cr(SystemAccount.INVENTORY, branch, removed, "Stock removed");
        if (!j.isEmpty()) posting.post(j);
        // The warehouse is the owner's alone, so staff are not told what it holds.
        if (!Locations.WAREHOUSE.equals(wh.str("kind"))) notifications.sendToOthers(NotificationEvent.STOCK_ADJUSTED, removed.signum() > 0 ? "WARNING" : "INFO", "Stock adjusted: " + no,
                r.reason().toLowerCase().replace('_', ' ') + " in " + wh.str("name") + ": " + summary, "/app/stock?tab=adjustments", branch);
        audit.record("STOCK_ADJUSTED", "ADJUSTMENT", id, "Posted stock adjustment " + no + " (" + r.reason().toLowerCase().replace('_', ' ') + "): " + summary, branch,
                map("reason", r.reason(), "removedValue", removed, "addedValue", added, "warehouse", wh.str("name")));
        // Stock written off is the commonest way stock walks out of a shop; the owner hears about large or theft/loss write-offs.
        boolean suspicious = List.of("THEFT", "LOSS").contains(r.reason());
        if (removed.signum() > 0 && (suspicious || removed.compareTo(new BigDecimal("50000")) >= 0)) {
            flags.flag("STOCK_WRITE_OFF", removed.compareTo(new BigDecimal("100000")) >= 0 ? "CRITICAL" : "WARNING",
                    com.inventrypro.security.Principals.current().map(p -> p.name()).orElse("Someone") + " wrote off "
                            + com.inventrypro.audit.LossPrevention.naira(removed) + " of stock (" + r.reason().toLowerCase().replace('_', ' ') + ")",
                    no + " in " + wh.str("name") + ": " + summary, "/app/stock?tab=adjustments", branch, "ADJUSTMENT", id, map("reason", r.reason(), "value", removed));
        }
        return new DocRef(id, no);
    }

    private BigDecimal averageCost(long productId, long warehouseId, BigDecimal fallback) {
        return db.one("SELECT quantity, total_value FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w", map("p", productId, "w", warehouseId))
                .filter(b -> b.dec("quantity").signum() > 0).map(b -> Money.unitCost(b.dec("totalValue"), b.dec("quantity"))).orElse(fallback);
    }

    private Map<Long, Row> products(List<Long> ids) {
        Map<Long, Row> found = db.list("""
                SELECT p.id, p.name, p.base_unit_id, p.purchase_price, p.is_stocked, p.status, p.track_serial, p.track_batch, u.allows_fraction, u.code AS unit_code
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE p.tenant_id = :tenantId AND p.id IN (:ids) AND p.deleted_at IS NULL""", map("ids", ids.isEmpty() ? List.of(0L) : ids))
                .stream().collect(Collectors.toMap(r -> r.lng("id"), Function.identity()));
        for (Long id : ids) {
            Row p = found.get(id);
            if (p == null) throw ApiException.notFound("Product");
            if (!p.bool("isStocked")) throw ApiException.rule("NOT_STOCKED", p.str("name") + " is a service and does not hold stock.");
            if (p.bool("trackSerial") || p.bool("trackBatch")) throw ApiException.rule("TRACKED_PRODUCT", p.str("name") + " is tracked by serial or batch; use goods receipts for it.");
        }
        return found;
    }

    static BigDecimal quantity(Row p, BigDecimal q) {
        BigDecimal qty = Money.qty(q);
        if (!p.bool("allowsFraction") && !Money.whole(qty)) {
            throw ApiException.rule("WHOLE_UNITS", p.str("name") + " is counted in whole " + p.str("unitCode") + "; enter a whole number.");
        }
        return qty;
    }
}
