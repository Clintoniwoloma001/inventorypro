package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.catalog.ProductService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.StockLedger;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Hospital stores: items (with or without batches), opening stock, adjustments, counts and transfers between stores. All
 * quantities move through {@link StockLedger}, which refuses to go below zero, and are posted to the accounts.
 */
@Service
@RequiredArgsConstructor
public class StoreService {
    private final TenantDb db;
    private final ReceiptService receipts;
    private final StockLedger ledger;
    private final PostingService posting;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final ProductService products;
    private final AuditService audit;
    private final LossPrevention flags;

    public record ItemForm(@Size(max = 50) String sku, @Size(max = 60) @Pattern(regexp = "[A-Za-z0-9\\-. $/+%]*") String barcode, @NotBlank @Size(max = 180) String name,
                           @Size(max = 2000) String description, @NotNull Long categoryId, @Size(max = 80) String brand, @NotNull Long unitId,
                           @NotNull @DecimalMin("0") BigDecimal unitCost, @DecimalMin("0") BigDecimal reorderLevel, @DecimalMin("0") BigDecimal reorderQuantity,
                           Long preferredSupplierId, boolean trackBatch, @DecimalMin("0") BigDecimal sellingPrice) {
        /** With no selling price of its own, an item is charged to patients at its cost. */
        public ItemForm(String sku, String barcode, String name, String description, Long categoryId, String brand, Long unitId, BigDecimal unitCost, BigDecimal reorderLevel, BigDecimal reorderQuantity, Long preferredSupplierId, boolean trackBatch) {
            this(sku, barcode, name, description, categoryId, brand, unitId, unitCost, reorderLevel, reorderQuantity, preferredSupplierId, trackBatch, null);
        }
    }

    /** Whatever the kind, quantities are positive; {@code reason} says which way they go. */
    public record Line(@NotNull Long productId, @NotNull @DecimalMin("0") BigDecimal quantity, @DecimalMin("0") BigDecimal unitCost, @Size(max = 60) String batchNo, LocalDate expiryDate) {}

    public record OpeningForm(@NotNull Long warehouseId, @NotEmpty @Size(max = 300) List<@Valid Line> lines, @Size(max = 500) String notes) {}

    public record AdjustForm(@NotNull Long warehouseId, @NotNull @Pattern(regexp = "DAMAGE|EXPIRED|LOSS|THEFT|FOUND|CORRECTION") String reason, boolean add,
                             @NotEmpty @Size(max = 200) List<@Valid Line> lines, @NotBlank @Size(min = 3, max = 500) String notes) {}

    public record TransferForm(@NotNull Long fromWarehouseId, @NotNull Long toWarehouseId, @NotEmpty @Size(max = 200) List<@Valid Line> lines, @Size(max = 500) String notes) {}

    /** What was found on the shelf. Items not listed are left alone. */
    public record CountForm(@NotNull Long warehouseId, @NotEmpty @Size(max = 300) List<@Valid Line> lines, @Size(max = 500) String notes) {}

    // ------------------------------------------------------------------ items

    @Transactional
    public Row saveItem(Long id, ItemForm f) {
        BigDecimal selling = f.sellingPrice();
        if (selling == null) {
            // Left out, the price follows the cost unless somebody has set one.
            Row was = id == null ? null : db.require("Item", "SELECT selling_price, purchase_price FROM products WHERE tenant_id = :tenantId AND id = :id", map("id", id));
            selling = was == null || was.dec("sellingPrice").compareTo(was.dec("purchasePrice")) == 0 ? f.unitCost() : was.dec("sellingPrice");
        }
        var form = new ProductService.ProductForm(f.sku(), f.barcode(), f.name(), f.description(), f.categoryId(), f.brand(), f.unitId(), f.unitCost(), selling, null,
                f.reorderLevel(), f.reorderQuantity(), null, f.preferredSupplierId(), true, null, null, null, null, null, null);
        Row p = id == null ? products.create(form) : products.update(id, form);
        Row now = db.require("Item", "SELECT track_batch FROM products WHERE tenant_id = :tenantId AND id = :id", map("id", p.lng("id")));
        if (now.bool("trackBatch") != f.trackBatch()) {
            if (db.count("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :tenantId AND product_id = :id", map("id", p.lng("id"))) > 0) {
                throw ApiException.rule("BATCH_LOCKED", "Batch tracking cannot change once " + f.name().trim() + " has stock history.");
            }
            db.update("UPDATE products SET track_batch = :b WHERE tenant_id = :tenantId AND id = :id", map("b", f.trackBatch(), "id", p.lng("id")));
        }
        return p.with("trackBatch", f.trackBatch());
    }

    @Transactional
    public void setSupplyType(long categoryId, String type) {
        if (type != null && !HospitalSetup.SUPPLY_TYPES.contains(type)) throw ApiException.badRequest("SUPPLY_TYPE", "Choose a kind of supply from the list.");
        db.updateOne("UPDATE product_categories SET supply_type = :t, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("t", type, "now", Clock.now(), "id", categoryId),
                "NOT_FOUND", "Category was not found.");
        audit.record("CATEGORY_SAVED", "PRODUCT", categoryId, "Set the kind of supply of a category to " + type);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> options() {
        return map("categories", db.list("SELECT id, name, supply_type, is_active AS active FROM product_categories WHERE tenant_id = :tenantId ORDER BY name"),
                "units", db.list("SELECT id, code, name, allows_fraction FROM units WHERE tenant_id = :tenantId AND is_active ORDER BY name"),
                "stores", stores(), "supplyTypes", HospitalSetup.SUPPLY_TYPES);
    }

    @Transactional(readOnly = true)
    public List<Row> stores() {
        return db.list("""
                SELECT w.id, w.code, w.name, w.branch_id, b.name AS branch_name, w.is_default AS default_store, w.status, w.department_id, d.name AS department_name FROM warehouses w
                  JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id WHERE w.tenant_id = :tenantId""" + BranchScope.clause("w.branch_id")
                + " ORDER BY w.status, w.is_default DESC, w.name", BranchScope.params(map()));
    }

    public record StoreForm(@NotBlank @Size(max = 120) String name, Long departmentId, Long branchId, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    /** A ward, laboratory, theatre or pharmacy store. Its department's staff record what they use from it and count it at the end of the day. */
    @Transactional
    public long saveStore(Long id, StoreForm f) {
        String name = f.name().trim();
        if (f.departmentId() != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", f.departmentId()));
        if (db.count("SELECT COUNT(*) FROM warehouses WHERE tenant_id = :tenantId AND lower(name) = lower(:n) AND id <> :id", map("n", name, "id", id == null ? 0L : id)) > 0) throw ApiException.conflict("NAME_IN_USE", "There is already a store with that name.");
        boolean close = "INACTIVE".equals(f.status());
        if (id == null) {
            long branch = f.branchId() == null ? settings.defaultBranchId() : f.branchId();
            db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", branch));
            Principals.requireBranch(branch);
            long n = db.count("SELECT COUNT(*) FROM warehouses WHERE tenant_id = :tenantId", map()) + 1;
            while (db.count("SELECT COUNT(*) FROM warehouses WHERE tenant_id = :tenantId AND code = :c", map("c", "STORE-" + n)) > 0) n++;
            id = db.insertDoc("warehouses", map("branch_id", branch, "code", "STORE-" + n, "name", name, "department_id", f.departmentId(), "status", "ACTIVE", "is_default", false));
        } else {
            Row w = db.require("Store", "SELECT branch_id, is_default FROM warehouses WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
            Principals.requireBranch(w.lng("branchId"));
            if (close && w.bool("isDefault")) throw ApiException.rule("MAIN_STORE", "The main store stays open.");
            if (close && db.count("SELECT COUNT(*) FROM stock_balances WHERE tenant_id = :tenantId AND warehouse_id = :id AND quantity > 0", map("id", id)) > 0) throw ApiException.rule("STORE_HAS_STOCK", "Move the stock to another store before closing this one.");
            db.update("UPDATE warehouses SET name = :n, department_id = :d, status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("n", name, "d", f.departmentId(), "s", close ? "INACTIVE" : "ACTIVE", "now", Clock.now(), "id", id));
        }
        audit.record("STORE_SAVED", "WAREHOUSE", id, "Saved the store " + name + (close ? " as closed" : ""));
        return id;
    }

    private static final String BATCHES = """
            SELECT m.product_id, m.warehouse_id, m.batch_no, SUM(m.quantity) AS quantity FROM stock_movements m
             WHERE m.tenant_id = :tenantId AND m.batch_no IS NOT NULL GROUP BY m.product_id, m.warehouse_id, m.batch_no HAVING SUM(m.quantity) > 0""";

    /** Items with what each store holds. Without a store, across every store the reader may see. */
    @Transactional(readOnly = true)
    public PageResult stock(String q, Long warehouseId, Long categoryId, String supplyType, String filter, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        String held = "FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id WHERE b.tenant_id = p.tenant_id AND b.product_id = p.id"
                + " AND (CAST(:w AS bigint) IS NULL OR b.warehouse_id = :w)" + BranchScope.clause("w.branch_id");
        String qty = "COALESCE((SELECT SUM(b.quantity) " + held + "), 0)";
        String where = """
                \nFROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.is_stocked AND p.status = 'ACTIVE'
                   AND (CAST(:like AS text) IS NULL OR p.name ILIKE :like OR p.sku ILIKE :like OR p.barcode = :q)
                   AND (CAST(:cat AS bigint) IS NULL OR p.category_id = :cat) AND (CAST(:st AS text) IS NULL OR c.supply_type = :st)"""
                + ("low".equals(filter) ? " AND p.reorder_level > 0 AND " + qty + " > 0 AND " + qty + " <= p.reorder_level" : "out".equals(filter) ? " AND " + qty + " <= 0"
                : "in".equals(filter) ? " AND " + qty + " > 0" : "");
        PageResult r = db.page("""
                p.id, p.sku, p.barcode, p.name, p.description, p.brand, p.category_id, c.name AS category_name, c.supply_type, p.base_unit_id AS unit_id, u.code AS unit_code, u.allows_fraction,
                p.purchase_price AS unit_cost, p.selling_price, p.reorder_level, p.reorder_quantity, p.preferred_supplier_id, p.track_batch, p.imported_from,\s""" + qty + " AS quantity, COALESCE((SELECT SUM(b.total_value) " + held + "), 0) AS value", where, "p.name, p.id",
                BranchScope.params(map("like", like, "q", q == null ? null : q.trim(), "cat", categoryId, "st", supplyType == null || supplyType.isBlank() ? null : supplyType, "w", warehouseId)), page, size);
        ledger.expiry(r.items(), "id", warehouseId == null ? null : List.of(warehouseId), settings.today());
        if (!Principals.can("products.view_cost")) r.items().forEach(i -> {
            i.remove("value");
            i.remove("unitCost");
        });
        return r;
    }

    /** Batches in stock, first to expire first. */
    @Transactional(readOnly = true)
    public List<Row> batches(Long productId, Long warehouseId, Integer withinDays) {
        return db.list("SELECT h.product_id, p.name AS product_name, p.sku, un.code AS unit_code, h.warehouse_id, w.name AS warehouse_name, h.batch_no, h.quantity, x.expiry_date, x.expiry_date - CAST(:today AS date) AS days_left, c.supply_type FROM (" + BATCHES + """
                ) h JOIN products p ON p.tenant_id = :tenantId AND p.id = h.product_id JOIN units un ON un.tenant_id = p.tenant_id AND un.id = p.base_unit_id
                  JOIN warehouses w ON w.tenant_id = p.tenant_id AND w.id = h.warehouse_id LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                  LEFT JOIN product_batches x ON x.tenant_id = p.tenant_id AND x.product_id = h.product_id AND x.batch_no = h.batch_no
                 WHERE (CAST(:p AS bigint) IS NULL OR h.product_id = :p) AND (CAST(:w AS bigint) IS NULL OR h.warehouse_id = :w) AND (CAST(:until AS date) IS NULL OR x.expiry_date <= :until)"""
                + BranchScope.clause("w.branch_id") + " ORDER BY x.expiry_date NULLS LAST, p.name, h.batch_no LIMIT 1000",
                BranchScope.params(map("p", productId, "w", warehouseId, "today", settings.today(), "until", withinDays == null ? null : settings.today().plusDays(withinDays))));
    }

    /** Adds the expiry of what these stores hold to each row. See {@link StockLedger#expiry}. */
    public void expiry(List<Row> rows, String productKey, List<Long> stores) {
        ledger.expiry(rows, productKey, stores, settings.today());
    }

    /** What a store holds of an item that may still be given out: expired batches are left out. */
    public BigDecimal usable(long product, long store) {
        Row r = new Row().with("productId", product);
        expiry(List.of(r), "productId", List.of(store));
        return db.decimal("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :s", map("p", product, "s", store)).subtract(r.dec("expiredQuantity")).max(BigDecimal.ZERO);
    }

    // ------------------------------------------------------------------ posting

    /** One item as every posting needs it. */
    public Row item(long id) {
        Row p = db.require("Item", """
                SELECT p.id, p.name, p.base_unit_id, p.purchase_price, p.is_stocked, p.status, p.track_batch, u.code AS unit_code, u.allows_fraction, c.supply_type
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                 WHERE p.tenant_id = :tenantId AND p.id = :id AND p.deleted_at IS NULL""", map("id", id));
        if (!p.bool("isStocked")) throw ApiException.rule("NOT_STOCKED", p.str("name") + " does not hold stock.");
        return p;
    }

    public static BigDecimal quantity(Row p, BigDecimal q, boolean zero) {
        BigDecimal v = Money.qty(q);
        if (v.signum() < 0 || (!zero && v.signum() == 0)) throw ApiException.badRequest("QUANTITY", "Enter a quantity for " + p.str("name") + ".");
        if (!p.bool("allowsFraction") && !Money.whole(v)) throw ApiException.rule("WHOLE_UNITS", p.str("name") + " is counted in whole " + p.str("unitCode") + ".");
        return v;
    }

    public static String batch(Row p, String batchNo) {
        String b = batchNo == null || batchNo.isBlank() ? null : batchNo.trim();
        if (p.bool("trackBatch") && b == null) throw ApiException.rule("BATCH_REQUIRED", "Enter the batch number of " + p.str("name") + ".");
        return p.bool("trackBatch") ? b : null;
    }

    /** Batches to take an item from: the one named, or the first to expire. Expired stock is never given out. An item without batches gives one entry with an empty key. */
    public Map<String, BigDecimal> allocate(Row item, BigDecimal quantity, String batchNo, long store, LocalDate today) {
        Map<String, BigDecimal> out = new java.util.LinkedHashMap<>();
        if (!item.bool("trackBatch")) {
            out.put("", quantity);
            return out;
        }
        long product = item.lng("id");
        String name = item.str("name");
        List<Row> batches = batches(product, store, null);
        if (batchNo != null && !batchNo.isBlank()) {
            Row b = batches.stream().filter(r -> r.str("batchNo").equalsIgnoreCase(batchNo.trim())).findFirst().orElseThrow(() -> ApiException.rule("INSUFFICIENT_STOCK", "Batch " + batchNo.trim() + " of " + name + " is not in this store."));
            if (b.get("expiryDate") != null && b.date("expiryDate").isBefore(today)) throw ApiException.rule("BATCH_EXPIRED", "Batch " + b.str("batchNo") + " of " + name + " expired on " + b.date("expiryDate") + " and cannot be given out.");
            out.put(b.str("batchNo"), quantity);
            return out;
        }
        BigDecimal left = quantity;
        for (Row b : batches) {
            if (b.get("expiryDate") != null && b.date("expiryDate").isBefore(today)) continue;
            BigDecimal take = left.min(b.dec("quantity"));
            out.put(b.str("batchNo"), take);
            left = left.subtract(take);
            if (left.signum() == 0) return out;
        }
        throw ApiException.rule("INSUFFICIENT_STOCK", "Only " + plain(quantity.subtract(left)) + " " + item.str("unitCode") + " of " + name + " in date in this store; " + plain(quantity) + " requested.", map("productId", product));
    }

    private void lock(long warehouse, List<Line> lines) {
        ledger.lock(lines.stream().map(l -> new StockLedger.Key(l.productId(), warehouse)).toList());
    }

    private long header(String no, Row wh, String reason, String notes) {
        return db.insertDoc("stock_adjustments", map("adjustment_no", no, "warehouse_id", wh.lng("id"), "branch_id", wh.lng("branchId"), "adjustment_date", settings.today(), "reason", reason,
                "notes", notes, "total_value", 0));
    }

    private long line(long doc, int n, Row p, BigDecimal qty, BigDecimal cost, BigDecimal value, String batch) {
        return db.insert("stock_adjustment_lines", map("adjustment_id", doc, "line_no", n, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"), "quantity", qty, "base_quantity", qty,
                "unit_cost", cost, "value", value, "batch_no", batch));
    }

    @Transactional
    public DocRef opening(OpeningForm f) {
        Row wh = settings.tradingWarehouse(f.warehouseId());
        long branch = wh.lng("branchId");
        LocalDate today = settings.today();
        lock(f.warehouseId(), f.lines());
        String no = numbers.next(DocType.ADJUSTMENT);
        long id = header(no, wh, "OPENING", f.notes());
        BigDecimal total = Money.ZERO;
        int n = 1;
        for (Line l : f.lines()) {
            Row p = item(l.productId());
            BigDecimal qty = quantity(p, l.quantity(), false), cost = l.unitCost() == null ? p.dec("purchasePrice") : l.unitCost(), value = Money.times(cost, qty);
            String b = batch(p, l.batchNo());
            long line = line(id, n++, p, qty, cost, value, b);
            ledger.receive("OPENING", p.lng("id"), f.warehouseId(), qty, value, today, new StockLedger.Source("ADJUSTMENT", id, line, no), null, b, "Opening stock");
            ledger.registerBatch(p.lng("id"), b, l.expiryDate());
            total = total.add(value);
        }
        db.update("UPDATE stock_adjustments SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", total, "id", id));
        if (total.signum() > 0) {
            posting.post(Journal.of(Journal.Type.OPENING, today, "ADJUSTMENT", id, "POSTED", no, "Opening stock " + no).dr(SystemAccount.INVENTORY, branch, total, "Opening stock")
                    .cr(SystemAccount.OPENING_EQUITY, branch, total, "Opening stock"));
        }
        audit.record("OPENING_STOCK", "ADJUSTMENT", id, "Entered opening stock " + no + " in " + wh.str("name") + " worth " + total, branch, null);
        return new DocRef(id, no);
    }

    public record ExpiryForm(@NotNull Long productId, @NotBlank @Size(max = 60) String batchNo, @NotNull LocalDate expiryDate) {}

    /** Fills in an expiry date nobody entered. One already written down is not changed here. */
    @Transactional
    public void setExpiry(ExpiryForm f) {
        Row p = item(f.productId());
        LocalDate today = settings.today();
        if (f.expiryDate().isBefore(today.minusYears(20)) || f.expiryDate().isAfter(today.plusYears(30))) throw ApiException.badRequest("EXPIRY", "Check the year of the expiry date.");
        if (db.count("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :tenantId AND product_id = :p AND batch_no = :b", map("p", f.productId(), "b", f.batchNo())) == 0) throw ApiException.notFound("Batch");
        if (db.count("SELECT COUNT(*) FROM product_batches WHERE tenant_id = :tenantId AND product_id = :p AND batch_no = :b AND expiry_date IS NOT NULL", map("p", f.productId(), "b", f.batchNo())) > 0) throw ApiException.rule("EXPIRY_SET", "This batch already has an expiry date.");
        ledger.registerBatch(f.productId(), f.batchNo(), f.expiryDate());
        audit.record("BATCH_EXPIRY_SET", "PRODUCT", f.productId(), "Set batch " + f.batchNo() + " of " + p.str("name") + " to expire on " + f.expiryDate());
    }

    public record CostForm(@NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal unitCost) {}

    /**
     * Gives stock that came in without a cost its value, as if it had been entered with one: the quantity of every batch stays as it is
     * and the value goes to opening stock. Stock that has a cost already is left alone.
     */
    @Transactional
    public void setCost(long productId, CostForm f) {
        Row p = item(productId);
        LocalDate today = settings.today();
        List<Row> held = db.list("SELECT b.warehouse_id FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id WHERE b.tenant_id = :tenantId AND b.product_id = :p" + BranchScope.clause("w.branch_id") + " ORDER BY b.warehouse_id", BranchScope.params(map("p", productId)));
        ledger.lock(held.stream().map(h -> new StockLedger.Key(productId, h.lng("warehouseId"))).toList());
        BigDecimal all = Money.ZERO;
        for (Row h : held) {
            long store = h.lng("warehouseId");
            Row now = db.require("Stock", "SELECT quantity, total_value FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w", map("p", productId, "w", store));
            if (now.dec("quantity").signum() <= 0 || now.dec("totalValue").signum() != 0) continue;
            Row wh = settings.tradingWarehouse(store);
            List<Row> parts = db.list("SELECT batch_no, SUM(quantity) AS quantity FROM stock_movements WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w GROUP BY batch_no HAVING SUM(quantity) > 0 ORDER BY batch_no", map("p", productId, "w", store));
            String no = numbers.next(DocType.ADJUSTMENT);
            long id = header(no, wh, "OPENING", "Cost entered for stock that had none");
            BigDecimal total = Money.ZERO;
            int n = 1;
            for (Row b : parts) {
                BigDecimal qty = b.dec("quantity"), value = Money.times(f.unitCost(), qty);
                long out = line(id, n++, p, qty.negate(), BigDecimal.ZERO, BigDecimal.ZERO, b.str("batchNo")), in = line(id, n++, p, qty, f.unitCost(), value, b.str("batchNo"));
                ledger.value(productId, store, qty, value, today, new StockLedger.Source("ADJUSTMENT", id, out, no), new StockLedger.Source("ADJUSTMENT", id, in, no), b.str("batchNo"), "Cost entered");
                total = total.add(value);
            }
            db.update("UPDATE stock_adjustments SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", total, "id", id));
            if (total.signum() > 0) posting.post(Journal.of(Journal.Type.OPENING, today, "ADJUSTMENT", id, "POSTED", no, "Cost entered for stock that had none " + no).dr(SystemAccount.INVENTORY, wh.lng("branchId"), total, "Opening stock")
                    .cr(SystemAccount.OPENING_EQUITY, wh.lng("branchId"), total, "Opening stock"));
            all = all.add(total);
        }
        if (all.signum() == 0) throw ApiException.rule("HAS_COST", "No stock of " + p.str("name") + " is without a cost.");
        db.update("UPDATE products SET purchase_price = :c, updated_at = :now WHERE tenant_id = :tenantId AND id = :p", map("c", f.unitCost(), "now", Clock.now(), "p", productId));
        audit.record("STOCK_COST_SET", "PRODUCT", productId, "Entered a cost of " + f.unitCost() + " for " + p.str("name") + "; its stock is now worth " + all);
    }

    @Transactional
    public DocRef adjust(AdjustForm f) {
        if (f.add() != List.of("FOUND").contains(f.reason()) && !"CORRECTION".equals(f.reason())) {
            throw ApiException.rule("ADJUSTMENT_DIRECTION", f.add() ? "Stock is added with the reason Found or Correction." : "Stock is taken out with the reason Damaged, Expired, Loss, Theft or Correction.");
        }
        return post(settings.tradingWarehouse(f.warehouseId()), f.reason(), f.notes(), f.lines().stream().map(l -> new Change(l, f.add())).toList());
    }

    private record Change(Line line, boolean add) {}

    private DocRef post(Row wh, String reason, String notes, List<Change> changes) {
        long branch = wh.lng("branchId"), store = wh.lng("id");
        LocalDate today = settings.today();
        lock(store, changes.stream().map(Change::line).toList());
        String no = numbers.next(DocType.ADJUSTMENT);
        long id = header(no, wh, reason, notes);
        BigDecimal added = Money.ZERO, removed = Money.ZERO;
        List<String> what = new ArrayList<>();
        int n = 1;
        for (Change c : changes) {
            Row p = item(c.line().productId());
            BigDecimal qty = quantity(p, c.line().quantity(), false);
            String b = batch(p, c.line().batchNo());
            if (c.add()) {
                BigDecimal cost = c.line().unitCost() != null ? c.line().unitCost() : averageCost(p, store), value = Money.times(cost, qty);
                long line = line(id, n++, p, qty, cost, value, b);
                ledger.receive("ADJUSTMENT_IN", p.lng("id"), store, qty, value, today, new StockLedger.Source("ADJUSTMENT", id, line, no), null, b, reason);
                ledger.registerBatch(p.lng("id"), b, c.line().expiryDate());
                added = added.add(value);
            } else {
                long line = line(id, n++, p, qty.negate(), BigDecimal.ZERO, BigDecimal.ZERO, b);
                BigDecimal value = ledger.issue(List.of("DAMAGE", "EXPIRED").contains(reason) ? "DAMAGE" : "ADJUSTMENT_OUT", p.lng("id"), store, qty, today,
                        new StockLedger.Source("ADJUSTMENT", id, line, no), null, b, reason);
                db.update("UPDATE stock_adjustment_lines SET unit_cost = :c, value = :v WHERE tenant_id = :tenantId AND id = :id", map("c", Money.unitCost(value, qty), "v", value.negate(), "id", line));
                removed = removed.add(value);
            }
            what.add((c.add() ? "+" : "-") + plain(qty) + " " + p.str("name"));
        }
        db.update("UPDATE stock_adjustments SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", added.subtract(removed), "id", id));
        Journal j = Journal.of(today, "ADJUSTMENT", id, "POSTED", no, "Stock adjustment " + no).dr(SystemAccount.INVENTORY, branch, added, "Stock added").cr(SystemAccount.STOCK_GAIN, branch, added, "Stock found or corrected")
                .dr(SystemAccount.STOCK_LOSS, branch, removed, "Stock removed").cr(SystemAccount.INVENTORY, branch, removed, "Stock removed");
        if (!j.isEmpty()) posting.post(j);
        String summary = String.join(", ", what);
        if (summary.length() > 300) summary = summary.substring(0, 300) + "…";
        audit.record("STOCK_ADJUSTED", "ADJUSTMENT", id, "Stock adjustment " + no + " in " + wh.str("name") + " (" + reason.toLowerCase() + "): " + summary, branch,
                map("reason", reason, "added", added, "removed", removed, "notes", notes));
        if (removed.signum() > 0) {
            flags.flag("STOCK_WRITE_OFF", List.of("THEFT", "LOSS").contains(reason) ? "CRITICAL" : "WARNING", "Stock taken off the books in " + wh.str("name") + " (" + reason.toLowerCase() + ")",
                    no + ": " + summary + (notes == null ? "" : ". " + notes), "/hospital/inventory?tab=movements", branch, "ADJUSTMENT", id, map("value", removed));
        }
        return new DocRef(id, no);
    }

    /** Sets items to what was counted and records the differences. Returns null when everything agreed. */
    @Transactional
    public Map<String, Object> count(CountForm f) {
        Row wh = settings.tradingWarehouse(f.warehouseId());
        lock(f.warehouseId(), f.lines());
        List<Change> changes = new ArrayList<>();
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Line l : f.lines()) {
            Row p = item(l.productId());
            BigDecimal counted = quantity(p, l.quantity(), true);
            String b = batch(p, l.batchNo());
            if (seen.contains(p.lng("id") + "/" + b)) throw ApiException.rule("DUPLICATE_LINE", p.str("name") + " is listed twice.");
            seen.add(p.lng("id") + "/" + b);
            BigDecimal book = b != null ? ledger.batchQuantity(p.lng("id"), f.warehouseId(), b)
                    : db.decimal("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w", map("p", p.lng("id"), "w", f.warehouseId()));
            BigDecimal diff = counted.subtract(book);
            out.add(map("productId", p.lng("id"), "name", p.str("name"), "batchNo", b, "book", book, "counted", counted, "difference", diff));
            if (diff.signum() != 0) changes.add(new Change(new Line(p.lng("id"), diff.abs(), null, b, l.expiryDate()), diff.signum() > 0));
        }
        DocRef doc = changes.isEmpty() ? null : post(wh, "CORRECTION", "Stock count" + (f.notes() == null || f.notes().isBlank() ? "" : ": " + f.notes()), changes);
        audit.record("STOCK_COUNTED", "ADJUSTMENT", doc == null ? null : doc.id(), "Counted " + f.lines().size() + " item(s) in " + wh.str("name") + "; " + changes.size() + " differed", wh.lng("branchId"), map("lines", out));
        return map("adjustment", doc, "lines", out);
    }

    /** Moves stock between two stores at once, with its value and batch. */
    @Transactional
    public DocRef transfer(TransferForm f) {
        if (Objects.equals(f.fromWarehouseId(), f.toWarehouseId())) throw ApiException.rule("SAME_STORE", "Choose two different stores.");
        Row from = settings.tradingWarehouse(f.fromWarehouseId());
        Row to = db.require("Store", "SELECT id, name, branch_id, status FROM warehouses WHERE tenant_id = :tenantId AND id = :id", map("id", f.toWarehouseId()));
        if (!"ACTIVE".equals(to.str("status"))) throw ApiException.rule("WAREHOUSE_INACTIVE", to.str("name") + " is not active.");
        LocalDate today = settings.today();
        ledger.lock(f.lines().stream().flatMap(l -> java.util.stream.Stream.of(new StockLedger.Key(l.productId(), from.lng("id")), new StockLedger.Key(l.productId(), to.lng("id")))).toList());
        String no = numbers.next(DocType.TRANSFER);
        Long me = Principals.userIdOrNull();
        long id = db.insertDoc("stock_transfers", map("transfer_no", no, "from_warehouse_id", from.lng("id"), "to_warehouse_id", to.lng("id"), "from_branch_id", from.lng("branchId"), "to_branch_id", to.lng("branchId"),
                "status", "RECEIVED", "dispatched_on", today, "received_on", today, "total_value", 0, "notes", f.notes(), "received_by", me, "dispatched_by", me, "dispatched_at", Clock.now(), "received_at", Clock.now()));
        BigDecimal total = Money.ZERO;
        int n = 1;
        List<String> what = new ArrayList<>();
        for (Line l : f.lines()) {
            Row p = item(l.productId());
            BigDecimal qty = quantity(p, l.quantity(), false);
            String b = batch(p, l.batchNo());
            long line = db.insert("stock_transfer_lines", map("transfer_id", id, "line_no", n++, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"), "quantity", qty, "base_quantity", qty, "batch_no", b,
                    "requested_quantity", qty, "received_quantity", qty));
            var src = new StockLedger.Source("TRANSFER", id, line, no);
            BigDecimal value = ledger.issue("TRANSFER_OUT", p.lng("id"), from.lng("id"), qty, today, src, null, b, "To " + to.str("name"));
            ledger.receive("TRANSFER_IN", p.lng("id"), to.lng("id"), qty, value, today, src, null, b, "From " + from.str("name"));
            db.update("UPDATE stock_transfer_lines SET value = :v, received_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", value, "id", line));
            total = total.add(value);
            what.add(plain(qty) + " " + p.str("name"));
        }
        db.update("UPDATE stock_transfers SET total_value = :v, received_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", total, "id", id));
        if (total.signum() > 0 && !from.lng("branchId").equals(to.lng("branchId"))) {
            // Each site's books stay in balance on their own.
            posting.post(Journal.of(today, "TRANSFER", id, "RECEIVED", no, "Stock transfer " + no)
                    .dr(SystemAccount.INTERBRANCH, from.lng("branchId"), total, "Sent to " + to.str("name")).cr(SystemAccount.INVENTORY, from.lng("branchId"), total, "Stock sent")
                    .dr(SystemAccount.INVENTORY, to.lng("branchId"), total, "Stock received").cr(SystemAccount.INTERBRANCH, to.lng("branchId"), total, "Received from " + from.str("name")));
        }
        audit.record("STOCK_TRANSFERRED", "TRANSFER", id, "Moved stock " + no + " from " + from.str("name") + " to " + to.str("name") + ": " + what.stream().limit(6).collect(Collectors.joining(", ")), from.lng("branchId"), null);
        receipts.ask("TRANSFER", id, null);
        return new DocRef(id, no);
    }

    private BigDecimal averageCost(Row p, long store) {
        return db.one("SELECT quantity, total_value FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w", map("p", p.lng("id"), "w", store))
                .filter(b -> b.dec("quantity").signum() > 0).map(b -> Money.unitCost(b.dec("totalValue"), b.dec("quantity"))).orElse(p.dec("purchasePrice"));
    }

    public static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
