package com.inventrypro.hospital;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.parties.PartyService;
import com.inventrypro.purchasing.PurchaseService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

/**
 * What needs buying, and putting in what has been bought. New stock always arrives as its own batch through the ordinary purchase
 * records, so that the supplier, the cost and what is owed are right. What has expired is written off and never turned back into good stock.
 */
@Service
@RequiredArgsConstructor
public class RestockService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final StoreService stores;
    private final PurchaseService purchases;
    private final PartyService parties;
    private final AuditService audit;

    public record Line(@NotNull Long productId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity, @NotNull @DecimalMin("0") BigDecimal unitCost, @DecimalMin("0") BigDecimal sellingPrice,
                       @Size(max = 60) String batchNo, LocalDate expiryDate) {}

    public record Form(@NotNull Long warehouseId, Long supplierId, @Size(max = 160) String supplierName, @Size(max = 60) String invoiceNo, boolean removeExpired, @Size(max = 500) String notes,
                       @NotEmpty @Size(max = 200) List<@Valid Line> lines) {}

    /** Items that are expired, running low or out, the most pressing first, with how many would put them right. */
    @Transactional(readOnly = true)
    public List<Row> needed(Long warehouseId) {
        return needed(warehouseId, null);
    }

    @Transactional(readOnly = true)
    public List<Row> needed(Long warehouseId, Long branchId) {
        String mine = " AND (CAST(:w AS bigint) IS NULL OR w.id = :w) AND (CAST(:b AS bigint) IS NULL OR w.branch_id = :b)" + BranchScope.clause("w.branch_id");
        List<Row> rows = db.list("""
                SELECT * FROM (SELECT p.id, p.sku, p.name, u.code AS unit_code, p.track_batch, p.purchase_price AS unit_cost, p.selling_price, p.reorder_level, p.reorder_quantity, p.preferred_supplier_id, c.supply_type,
                       COALESCE(s.quantity, 0) AS quantity, COALESCE(e.quantity, 0) AS expired_quantity, e.expired_on, GREATEST(COALESCE(s.quantity, 0) - COALESCE(e.quantity, 0), 0) AS usable
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                  LEFT JOIN (SELECT b.product_id, SUM(b.quantity) AS quantity FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                              WHERE b.tenant_id = :tenantId""" + mine + """
                 \nGROUP BY b.product_id) s ON s.product_id = p.id
                  LEFT JOIN (SELECT h.product_id, SUM(h.quantity) AS quantity, MIN(x.expiry_date) AS expired_on FROM (SELECT m.product_id, m.batch_no, SUM(m.quantity) AS quantity FROM stock_movements m
                               JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id WHERE m.tenant_id = :tenantId AND m.batch_no IS NOT NULL""" + mine + """
                 \nGROUP BY m.product_id, m.warehouse_id, m.batch_no HAVING SUM(m.quantity) > 0) h
                               JOIN product_batches x ON x.tenant_id = :tenantId AND x.product_id = h.product_id AND x.batch_no = h.batch_no WHERE x.expiry_date < :today GROUP BY h.product_id) e ON e.product_id = p.id
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.is_stocked AND p.status = 'ACTIVE') z
                 WHERE z.expired_quantity > 0 OR z.usable <= COALESCE(z.reorder_level, 0)
                 ORDER BY (z.expired_quantity > 0) DESC, (z.usable > 0) DESC, z.name LIMIT 1000""", BranchScope.params(map("w", warehouseId, "b", branchId, "today", settings.today())));
        boolean cost = Principals.can("products.view_cost");
        for (Row r : rows) {
            BigDecimal usual = r.dec("reorderQuantity"), level = r.dec("reorderLevel"), gone = r.dec("expiredQuantity");
            r.put("suggested", usual != null && usual.signum() > 0 ? usual : level != null && level.signum() > 0 ? level.add(level).subtract(r.dec("usable")) : gone.signum() > 0 ? gone : null);
            if (!cost) r.remove("unitCost");
        }
        return rows;
    }

    /**
     * Goods that have already been bought and are here. Everybody else buys through a requisition and receives against its order; only
     * somebody who runs the hospital may record a delivery nobody was asked to approve, and the audit trail says that it was so.
     */
    @Transactional
    public Map<String, Object> receive(Form f) {
        if (!Principals.can("purchases.approve") && !Principals.can("org.manage")) {
            throw ApiException.forbidden("REQUISITION_REQUIRED", "Only the owner or an administrator can add bought stock without an approved requisition. Raise a requisition, then receive the goods on its order.");
        }
        LocalDate today = settings.today();
        Map<Long, Row> items = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (Line l : f.lines()) {
            Row p = items.computeIfAbsent(l.productId(), stores::item);
            StoreService.quantity(p, l.quantity(), false);
            String name = p.str("name"), batch = StoreService.batch(p, l.batchNo());
            if (!seen.add(p.lng("id") + "/" + (batch == null ? "" : batch.toLowerCase()))) throw ApiException.rule("DUPLICATE_LINE", name + " is listed twice" + (batch == null ? "." : " with batch " + batch + "."));
            if (batch == null) continue;
            if (l.expiryDate() == null) throw ApiException.rule("EXPIRY_REQUIRED", "Enter the expiry date on the pack of " + name + ".");
            if (!l.expiryDate().isAfter(today)) throw ApiException.rule("ALREADY_EXPIRED", "The expiry date of " + name + " has passed. Expired goods cannot be added to stock.");
            db.one("SELECT expiry_date FROM product_batches WHERE tenant_id = :tenantId AND product_id = :p AND batch_no = :b AND expiry_date IS NOT NULL", map("p", p.lng("id"), "b", batch)).ifPresent(was -> {
                if (!l.expiryDate().equals(was.date("expiryDate"))) throw ApiException.rule("BATCH_DIFFERS", "Batch " + batch + " of " + name + " is already recorded with the expiry date " + was.date("expiryDate") + ". Check the pack.");
            });
        }

        // Taken off first, so that the same press never leaves old and new packs looking alike on the shelf count.
        DocRef off = f.removeExpired() ? writeOff(f.warehouseId(), items.keySet(), today) : null;
        long supplier = supplier(f);
        DocRef order = purchases.receivedWithoutRequisition(new PurchaseService.OrderRequest(supplier, f.warehouseId(), null, null,
                f.lines().stream().map(l -> new PurchaseService.OrderLine(l.productId(), l.quantity(), l.unitCost(), null)).toList(), f.notes(), true));
        List<Row> lines = db.list("SELECT id FROM purchase_order_lines WHERE tenant_id = :tenantId AND order_id = :o ORDER BY line_no", map("o", order.id()));
        List<PurchaseService.ReceiveLine> in = new ArrayList<>();
        List<PurchaseService.BillLine> billed = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line l = f.lines().get(i);
            in.add(new PurchaseService.ReceiveLine(lines.get(i).lng("id"), l.quantity(), l.batchNo(), l.expiryDate()));
            billed.add(new PurchaseService.BillLine(lines.get(i).lng("id"), l.quantity(), null));
        }
        DocRef grn = purchases.receive(order.id(), new PurchaseService.ReceiveRequest(null, null, f.notes(), in));
        boolean invoiced = f.invoiceNo() != null && !f.invoiceNo().isBlank();
        DocRef bill = invoiced ? purchases.bill(order.id(), new PurchaseService.BillRequest(f.invoiceNo().trim(), null, null, null, billed)) : null;
        for (Line l : f.lines()) {
            if (l.unitCost().signum() > 0) db.update("UPDATE products SET purchase_price = :c WHERE tenant_id = :tenantId AND id = :id", map("c", l.unitCost(), "id", l.productId()));
            if (l.sellingPrice() != null && l.sellingPrice().signum() > 0) {
                Principals.requirePermission("products.manage", "Only staff who manage items can change a price.");
                db.update("UPDATE products SET selling_price = :c WHERE tenant_id = :tenantId AND id = :id", map("c", l.sellingPrice(), "id", l.productId()));
            }
        }
        audit.record("RESTOCKED", "GOODS_RECEIPT", grn.id(), "Restocked " + f.lines().size() + (f.lines().size() == 1 ? " item" : " items") + " on " + grn.number() + " without a requisition" + (off == null ? "" : "; expired stock written off on " + off.number()),
                settings.tradingWarehouse(f.warehouseId()).lng("branchId"), null);
        return map("number", grn.number(), "orderId", order.id(), "billNo", bill == null ? null : bill.number(), "writtenOff", off == null ? null : off.number());
    }

    /** Takes every expired batch of these items off this store's books. Returns null when there is none. */
    private DocRef writeOff(long store, Set<Long> items, LocalDate today) {
        List<StoreService.Line> gone = stores.batches(null, store, 0).stream()
                .filter(b -> items.contains(b.lng("productId")) && b.get("expiryDate") != null && b.date("expiryDate").isBefore(today))
                .map(b -> new StoreService.Line(b.lng("productId"), b.dec("quantity"), null, b.str("batchNo"), null)).toList();
        return gone.isEmpty() ? null : stores.adjust(new StoreService.AdjustForm(store, "EXPIRED", false, gone, "Expired, replaced by new stock"));
    }

    private long supplier(Form f) {
        if (f.supplierId() != null) return f.supplierId();
        String name = f.supplierName() == null ? "" : f.supplierName().trim();
        if (name.isEmpty()) throw ApiException.badRequest("SUPPLIER", "Say who supplied the goods.");
        Principals.requirePermission("suppliers.manage", "Only staff who manage suppliers can add one.");
        return db.one("SELECT id FROM suppliers WHERE tenant_id = :tenantId AND lower(name) = lower(:n) AND status = 'ACTIVE' ORDER BY id LIMIT 1", map("n", name)).map(r -> r.lng("id"))
                .orElseGet(() -> parties.saveSupplier(null, new PartyService.SupplierForm(name, null, null, null, null, null, null, null, false, 0, null, null, null, "ACTIVE", null)).lng("id"));
    }
}
