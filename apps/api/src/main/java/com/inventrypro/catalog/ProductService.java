package com.inventrypro.catalog;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.InventoryService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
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
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** The product catalogue: products, categories, units and barcodes. Stock itself only ever changes through the ledger. */
@Service
@RequiredArgsConstructor
public class ProductService {
    private final TenantDb db;
    private final Numbers numbers;
    private final AuditService audit;
    private final com.inventrypro.audit.LossPrevention flags;
    private final InventoryService inventory;

    public record ProductForm(
            @Size(max = 50) String sku, @Size(max = 60) @Pattern(regexp = "[A-Za-z0-9\\-. $/+%]*", message = "Use letters, digits and - . $ / + % only") String barcode,
            @NotBlank @Size(max = 180) String name, @Size(max = 2000) String description, Long categoryId, @Size(max = 80) String brand,
            @NotNull Long baseUnitId, @NotNull @DecimalMin("0") BigDecimal purchasePrice, @NotNull @DecimalMin("0") BigDecimal sellingPrice,
            @DecimalMin("0") BigDecimal wholesalePrice, @DecimalMin("0") BigDecimal reorderLevel, @DecimalMin("0") BigDecimal reorderQuantity,
            Long taxCodeId, Long preferredSupplierId, Boolean stocked,
            @DecimalMin("0") BigDecimal openingQuantity, @DecimalMin("0") BigDecimal openingUnitCost, Long openingWarehouseId,
            @DecimalMin("0") BigDecimal minPrice, @DecimalMin("0") BigDecimal warehouseReorderLevel, @DecimalMin("0") BigDecimal warehouseReorderQuantity) {}

    public record CategoryForm(@NotBlank @Size(max = 100) String name, @Size(max = 10) String skuPrefix) {}

    public record UnitForm(@NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 60) String name, boolean allowsFraction) {}

    /** On hand and stock value count the shops, plus the warehouse for the owner (no one else sees warehouse stock). */
    private static String select() {
        String held = "FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id WHERE b.tenant_id = p.tenant_id AND b.product_id = p.id"
                + com.inventrypro.inventory.Locations.visible("w");
        return """
            p.id, p.sku, p.barcode, p.name, p.description, p.brand, p.category_id, c.name AS category_name, p.base_unit_id, u.code AS unit_code,
            u.allows_fraction, p.purchase_price, p.selling_price, p.wholesale_price, p.min_price, p.reorder_level, p.reorder_quantity,
            p.warehouse_reorder_level, p.warehouse_reorder_quantity, p.tax_code_id,
            t.name AS tax_code_name, p.preferred_supplier_id, s.name AS preferred_supplier_name, p.is_stocked AS stocked, p.status, p.created_at, p.updated_at,
            COALESCE((SELECT SUM(b.quantity)\s""" + held + """
            ), 0) AS on_hand,
            COALESCE((SELECT SUM(b.total_value)\s""" + held + """
            ), 0) AS stock_value,
            COALESCE((SELECT b.quantity - b.reserved_quantity FROM stock_balances b WHERE b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w), 0) AS available""";
    }

    private static final String FROM = """
            FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
              LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
              LEFT JOIN tax_codes t ON t.tenant_id = p.tenant_id AND t.id = p.tax_code_id
              LEFT JOIN suppliers s ON s.tenant_id = p.tenant_id AND s.id = p.preferred_supplier_id
             WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL""";

    @Transactional(readOnly = true)
    public PageResult list(String q, Long categoryId, String status, Long warehouseId, String stock, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        String where = FROM + "\n" + """
                 AND (CAST(:like AS text) IS NULL OR p.name ILIKE :like OR p.sku ILIKE :like OR p.barcode = :q OR p.brand ILIKE :like)
                   AND (CAST(:cat AS bigint) IS NULL OR p.category_id = :cat) AND (CAST(:status AS text) IS NULL OR p.status = :status)""";
        if ("low".equals(stock)) where += " AND p.reorder_level > 0 AND (SELECT COALESCE(SUM(b.quantity), 0) FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id"
                + " AND w.id = b.warehouse_id WHERE b.tenant_id = p.tenant_id AND b.product_id = p.id AND w.kind = 'SHOP') <= p.reorder_level";
        PageResult r = db.page(select(), where, "p.name", map("like", like, "q", q == null ? null : q.trim(), "cat", categoryId,
                "status", status == null || status.isBlank() ? null : status, "w", warehouseId), page, size);
        r.items().forEach(ProductService::hideCost);
        return r;
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        return hideCost(db.require("Product", "SELECT " + select() + " " + FROM + " AND p.id = :id", map("id", id, "w", null)));
    }

    /** What a scanner or a typed code refers to: a barcode first, then a SKU. Only active products can be sold. */
    @Transactional(readOnly = true)
    public Row lookup(String code, Long warehouseId) {
        String c = code == null ? "" : code.trim();
        if (c.isEmpty()) throw ApiException.badRequest("CODE_REQUIRED", "Scan or type a barcode or SKU.");
        Row p = db.one("SELECT " + select() + " " + FROM + " AND (p.barcode = :c OR p.sku = :c) ORDER BY p.barcode = :c DESC LIMIT 1", map("c", c, "w", warehouseId))
                .orElseThrow(() -> new ApiException(org.springframework.http.HttpStatus.NOT_FOUND, "NO_SUCH_CODE", "No product has the code " + c + ".", Map.of("code", c)));
        if (!"ACTIVE".equals(p.str("status"))) throw ApiException.rule("PRODUCT_INACTIVE", p.str("name") + " is not active, so it cannot be sold.");
        return hideCost(p);
    }

    private static Row hideCost(Row r) {
        // Tells the till to ask for a cost, without telling staff what anything costs.
        r.put("needsCost", r.bool("stocked") && r.dec("purchasePrice").signum() == 0 && r.dec("stockValue").signum() == 0);
        if (!Principals.isSystem() && !Principals.can("products.view_cost")) {
            r.remove("purchasePrice");
            r.remove("stockValue");
        }
        if (!com.inventrypro.inventory.Locations.seesWarehouses()) {
            r.remove("warehouseReorderLevel");
            r.remove("warehouseReorderQuantity");
        }
        return r;
    }

    @Transactional
    public Row create(ProductForm f) {
        check(f, null);
        String sku = blank(f.sku()) ? numbers.next(DocType.PRODUCT) : f.sku().trim();
        long id;
        try {
            id = db.insertDoc("products", columns(f, sku));
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        if (blank(f.barcode())) assignBarcode(id);
        if (f.openingQuantity() != null && f.openingQuantity().signum() > 0) {
            Long wh = f.openingWarehouseId() != null ? f.openingWarehouseId()
                    : db.require("Warehouse", "SELECT id FROM warehouses WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY is_default DESC, id LIMIT 1", map()).lng("id");
            BigDecimal cost = f.openingUnitCost() != null ? f.openingUnitCost() : f.purchasePrice();
            inventory.opening(new InventoryService.OpeningRequest(wh, null, "Opening stock entered with the product",
                    List.of(new InventoryService.OpeningLine(id, f.openingQuantity(), cost))));
        }
        audit.record("PRODUCT_CREATED", "PRODUCT", id, "Created product " + f.name().trim() + " (" + sku + ")");
        return get(id);
    }

    private static void priceChange(List<String> out, String what, BigDecimal before, BigDecimal after) {
        if (after == null || before == null || before.compareTo(after) == 0) return;
        out.add(what + " " + com.inventrypro.audit.LossPrevention.naira(before) + " → " + com.inventrypro.audit.LossPrevention.naira(after));
    }

    private static boolean lower(BigDecimal after, BigDecimal before) {
        return after != null && before != null && after.compareTo(before) < 0;
    }

    @Transactional
    public Row update(long id, ProductForm f) {
        Row before = db.require("Product", """
                SELECT id, sku, barcode, name, selling_price, wholesale_price, purchase_price FROM products
                 WHERE tenant_id = :tenantId AND id = :id AND deleted_at IS NULL FOR UPDATE""", map("id", id));
        check(f, id);
        String sku = blank(f.sku()) ? before.str("sku") : f.sku().trim();
        Map<String, Object> cols = columns(f, sku);
        StringBuilder set = new StringBuilder();
        cols.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        cols.put("id", id);
        cols.put("now", Clock.now());
        try {
            db.update("UPDATE products SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", cols);
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        if (blank(f.barcode())) assignBarcode(id);
        // Price changes are kept with the old and new prices; a lowered selling price is a classic way to sell cheap to friends.
        List<String> changes = new java.util.ArrayList<>();
        priceChange(changes, "selling price", before.dec("sellingPrice"), f.sellingPrice());
        priceChange(changes, "wholesale price", before.dec("wholesalePrice"), f.wholesalePrice());
        priceChange(changes, "cost price", before.dec("purchasePrice"), f.purchasePrice());
        audit.record("PRODUCT_UPDATED", "PRODUCT", id, "Updated product " + f.name().trim() + (changes.isEmpty() ? "" : ": " + String.join("; ", changes)), null,
                changes.isEmpty() ? null : map("before", map("sellingPrice", before.dec("sellingPrice"), "wholesalePrice", before.dec("wholesalePrice"), "purchasePrice", before.dec("purchasePrice")),
                        "after", map("sellingPrice", f.sellingPrice(), "wholesalePrice", f.wholesalePrice(), "purchasePrice", f.purchasePrice())));
        boolean lowered = lower(f.sellingPrice(), before.dec("sellingPrice")) || lower(f.wholesalePrice(), before.dec("wholesalePrice"));
        if (lowered) {
            flags.flag("PRICE_LOWERED", "WARNING", com.inventrypro.security.Principals.current().map(p -> p.name()).orElse("Someone") + " lowered the price of " + f.name().trim(),
                    String.join("; ", changes) + ".", "/app/inventory", null, "PRODUCT", id, null);
        }
        return get(id);
    }

    @Transactional
    public Row setStatus(long id, String status) {
        if (!List.of("ACTIVE", "INACTIVE", "ARCHIVED").contains(status)) throw ApiException.badRequest("INVALID_STATUS", "Unknown status.");
        db.updateOne("UPDATE products SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND deleted_at IS NULL",
                map("s", status, "now", Clock.now(), "id", id), "NOT_FOUND", "Product was not found.");
        audit.record("PRODUCT_STATUS", "PRODUCT", id, "Set product status to " + status);
        return get(id);
    }

    /** Gives a product without a barcode an in-store EAN-13 number (prefix 20-29 is reserved for internal use). */
    @Transactional
    public Row generateBarcode(long id) {
        Row p = db.require("Product", "SELECT id, barcode FROM products WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!blank(p.str("barcode"))) return get(id);
        assignBarcode(id);
        return get(id);
    }

    /** Gives every product that lacks one a barcode. Returns how many were assigned. */
    @Transactional
    public int generateMissingBarcodes() {
        List<Row> missing = db.list("SELECT id FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL AND (barcode IS NULL OR barcode = '') FOR UPDATE");
        missing.forEach(r -> assignBarcode(r.lng("id")));
        return missing.size();
    }

    private void assignBarcode(long id) {
        for (int prefix = 20; prefix <= 29; prefix++) {
            String code = ean13(prefix + String.format("%010d", id));
            if (db.count("SELECT COUNT(*) FROM products WHERE tenant_id = :tenantId AND barcode = :b", map("b", code)) == 0) {
                db.update("UPDATE products SET barcode = :b, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("b", code, "now", Clock.now(), "id", id));
                return;
            }
        }
        throw ApiException.conflict("BARCODE_UNAVAILABLE", "Could not find a free barcode for this product. Enter one by hand.");
    }

    /** Appends the EAN-13 check digit to 12 digits. */
    static String ean13(String twelve) {
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (twelve.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return twelve + (10 - sum % 10) % 10;
    }

    private void check(ProductForm f, Long id) {
        // A selling price of 0 means it is not set yet; the price is then typed at each sale.
        boolean priced = f.sellingPrice().signum() > 0;
        if (priced && f.wholesalePrice() != null && f.wholesalePrice().compareTo(f.sellingPrice()) > 0) {
            throw ApiException.rule("WHOLESALE_ABOVE_RETAIL", "The wholesale price should not be above the selling price.");
        }
        if (priced && f.minPrice() != null && f.minPrice().compareTo(f.sellingPrice()) > 0) {
            throw ApiException.rule("LOWEST_ABOVE_RETAIL", "The lowest price cannot be above the selling price.", map("field", "minPrice"));
        }
        db.require("Unit", "SELECT id FROM units WHERE tenant_id = :tenantId AND id = :id AND is_active", map("id", f.baseUnitId()));
        if (f.categoryId() != null) db.require("Category", "SELECT id FROM product_categories WHERE tenant_id = :tenantId AND id = :id", map("id", f.categoryId()));
        if (f.taxCodeId() != null) db.require("Tax code", "SELECT id FROM tax_codes WHERE tenant_id = :tenantId AND id = :id AND kind = 'VAT'", map("id", f.taxCodeId()));
        if (f.preferredSupplierId() != null) db.require("Supplier", "SELECT id FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", f.preferredSupplierId()));
        if (id != null && db.count("SELECT COUNT(*) FROM stock_movements WHERE tenant_id = :tenantId AND product_id = :id", map("id", id)) > 0
                && db.count("SELECT COUNT(*) FROM products WHERE tenant_id = :tenantId AND id = :id AND base_unit_id <> :u", map("id", id, "u", f.baseUnitId())) > 0) {
            throw ApiException.rule("UNIT_LOCKED", "The unit cannot change once the product has stock history.");
        }
    }

    private static Map<String, Object> columns(ProductForm f, String sku) {
        Map<String, Object> m = map("sku", sku, "barcode", blank(f.barcode()) ? null : f.barcode().trim(), "name", f.name().trim(), "description", f.description(),
                "category_id", f.categoryId(), "brand", f.brand(), "base_unit_id", f.baseUnitId(), "purchase_price", f.purchasePrice(),
                "selling_price", f.sellingPrice(), "wholesale_price", f.wholesalePrice(), "reorder_level", nz(f.reorderLevel()),
                "reorder_quantity", nz(f.reorderQuantity()), "tax_code_id", f.taxCodeId(), "preferred_supplier_id", f.preferredSupplierId(),
                "is_stocked", f.stocked() == null || f.stocked(), "min_price", f.minPrice());
        // Warehouse levels are the owner's to set; anyone else editing the product leaves them as they are.
        if (com.inventrypro.inventory.Locations.seesWarehouses()) {
            m.put("warehouse_reorder_level", f.warehouseReorderLevel());
            m.put("warehouse_reorder_quantity", f.warehouseReorderQuantity());
        }
        return m;
    }

    private static ApiException duplicate(DuplicateKeyException e) {
        String m = String.valueOf(e.getMessage());
        if (m.contains("uk_products_barcode")) return ApiException.conflict("BARCODE_IN_USE", "Another product already has that barcode.");
        if (m.contains("uk_products_sku")) return ApiException.conflict("SKU_IN_USE", "Another product already has that SKU.");
        return ApiException.conflict("DUPLICATE", "That product already exists.");
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    // ------------------------------------------------------------------ categories, units, tax codes

    @Transactional(readOnly = true)
    public List<Row> categories() {
        return db.list("""
                SELECT c.id, c.name, c.sku_prefix, c.is_active AS active,
                       (SELECT COUNT(*) FROM products p WHERE p.tenant_id = c.tenant_id AND p.category_id = c.id AND p.deleted_at IS NULL) AS products
                  FROM product_categories c WHERE c.tenant_id = :tenantId ORDER BY c.name""");
    }

    @Transactional
    public Row saveCategory(Long id, CategoryForm f) {
        try {
            if (id == null) {
                id = db.insertDoc("product_categories", map("name", f.name().trim(), "sku_prefix", f.skuPrefix()));
            } else {
                db.updateOne("UPDATE product_categories SET name = :n, sku_prefix = :p, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                        map("n", f.name().trim(), "p", f.skuPrefix(), "now", Clock.now(), "id", id), "NOT_FOUND", "Category was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("NAME_IN_USE", "There is already a category called " + f.name().trim() + ".");
        }
        return new Row().with("id", id).with("name", f.name().trim());
    }

    @Transactional(readOnly = true)
    public List<Row> units() {
        return db.list("SELECT id, code, name, allows_fraction, is_active AS active FROM units WHERE tenant_id = :tenantId ORDER BY name");
    }

    @Transactional
    public Row createUnit(UnitForm f) {
        try {
            long id = db.insertDoc("units", map("code", f.code().trim().toUpperCase(), "name", f.name().trim(), "allows_fraction", f.allowsFraction()));
            return new Row().with("id", id).with("code", f.code().trim().toUpperCase());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CODE_IN_USE", "There is already a unit with the code " + f.code() + ".");
        }
    }

    /** VAT codes with the rate in force today, for product and line forms. */
    @Transactional(readOnly = true)
    public List<Row> taxCodes(LocalDate today) {
        List<Row> out = new ArrayList<>();
        for (Row c : db.list("SELECT id, code, name, kind, treatment, is_default AS default_code FROM tax_codes WHERE tenant_id = :tenantId AND is_active ORDER BY kind DESC, is_default DESC, name")) {
            BigDecimal rate = db.one("""
                    SELECT rate_percent FROM tax_rates WHERE tenant_id = :tenantId AND tax_code_id = :id AND effective_from <= :d
                       AND (effective_to IS NULL OR effective_to >= :d) ORDER BY effective_from DESC LIMIT 1""", map("id", c.lng("id"), "d", today))
                    .map(r -> r.dec("ratePercent")).orElse(BigDecimal.ZERO);
            out.add(c.with("rate", rate));
        }
        return out;
    }
}
