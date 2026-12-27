package com.inventrypro.imports;

import com.inventrypro.audit.AuditService;
import com.inventrypro.catalog.ProductService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.InventoryService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Adds products and stock from a checked list. A row matches an existing product by barcode, then SKU, then name;
 * otherwise it is a new product. Everything is saved together or not at all, and stock is only ever changed through
 * {@link InventoryService}, so quantities, the ledger and the activity log agree.
 */
@Service
@RequiredArgsConstructor
public class ProductImportService {
    private static final BigDecimal LIMIT = new BigDecimal("1000000000");
    private final TenantDb db;
    private final ProductService products;
    private final InventoryService inventory;
    private final OrgSettings settings;
    private final AuditService audit;

    /** ADD: the quantities come on top of what is there. SET: they are what was counted, and stock is corrected to match. */
    public enum Quantities { ADD, SET }

    public record Line(@Size(max = 300) String name, @Size(max = 300) String sku, @Size(max = 300) String barcode, @Size(max = 300) String category, @Size(max = 300) String unit,
                       @Size(max = 300) String quantity, @Size(max = 300) String sellingPrice, @Size(max = 300) String costPrice, @Size(max = 300) String reorderLevel) {}

    public record Request(@NotNull Long warehouseId, @NotNull Quantities quantities,
                          @NotEmpty @Size(max = ProductListReader.MAX_ROWS) List<@NotNull @Valid Line> rows) {}

    public record Checked(int row, String status, String message, Long productId, String productName, BigDecimal currentQuantity, BigDecimal newQuantity) {}

    public record Result(int created, int updated, int stocked, int skipped) {}

    /** One readable row: its figures, and the product it matches (null for a new one). */
    private record Item(int row, Line line, Row product, BigDecimal quantity, BigDecimal selling, BigDecimal cost, BigDecimal reorder) {}

    private record Plan(List<Item> items, List<Checked> checked) {}

    @Transactional(readOnly = true)
    public List<Checked> check(Request r) {
        return plan(r).checked();
    }

    /** Saves the rows that are fine and leaves out the ones the check marks as errors. */
    @Transactional
    public Result save(Request r) {
        Plan plan = plan(r);
        if (plan.items().isEmpty()) throw ApiException.rule("NOTHING_TO_IMPORT", "None of these rows can be imported. Fix the ones marked in red first.");
        if (plan.items().stream().anyMatch(i -> i.quantity() != null) && !Principals.can("inventory.adjust") && !Principals.can("inventory.import")) {
            throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot change stock quantities. Leave the quantity column out.");
        }
        Map<String, Long> categories = new HashMap<>(), units = new HashMap<>();
        products.categories().forEach(c -> categories.put(key(c.str("name")), c.lng("id")));
        List<Row> known = products.units();
        for (Row u : known) if (u.bool("active")) {
            units.put(key(u.str("code")), u.lng("id"));
            units.putIfAbsent(key(u.str("name")), u.lng("id"));
        }
        List<InventoryService.OpeningLine> opening = new ArrayList<>();
        List<InventoryService.AdjustmentLine> corrections = new ArrayList<>();
        int created = 0, updated = 0;
        for (Item i : plan.items()) {
            Long category = blank(i.line().category()) ? null
                    : categories.computeIfAbsent(key(i.line().category()), k -> products.saveCategory(null, new ProductService.CategoryForm(cut(i.line().category(), 100), null)).lng("id"));
            long id;
            BigDecimal cost = i.cost();
            if (i.product() == null) {
                Long unit = blank(i.line().unit()) ? defaultUnit(known) : unit(units, i.line().unit());
                cost = cost == null ? BigDecimal.ZERO : cost;
                id = products.create(new ProductService.ProductForm(trim(i.line().sku()), trim(i.line().barcode()), i.line().name().trim(), null, category, null, unit,
                        cost, i.selling() == null ? BigDecimal.ZERO : i.selling(), null, i.reorder(), null, null, null, true, null, null, null, null, null, null)).lng("id");
                created++;
            } else {
                Row p = i.product();
                id = p.lng("id");
                if (cost == null) cost = p.dec("purchasePrice");
                if (update(p, i, category)) updated++;
            }
            if (i.quantity() == null) continue;
            boolean fresh = i.product() == null || !i.product().bool("moved");
            BigDecimal change = r.quantities() == Quantities.ADD || fresh ? i.quantity() : i.quantity().subtract(i.product().dec("held"));
            if (change.signum() == 0) continue;
            if (r.quantities() == Quantities.ADD || fresh) opening.add(new InventoryService.OpeningLine(id, change, cost));
            else corrections.add(new InventoryService.AdjustmentLine(id, change, null));
        }
        String note = "Imported from a list";
        if (!opening.isEmpty()) inventory.opening(new InventoryService.OpeningRequest(r.warehouseId(), null, note, opening));
        if (!corrections.isEmpty()) inventory.adjust(new InventoryService.AdjustmentRequest(r.warehouseId(), null, "CORRECTION", note, corrections));
        Result out = new Result(created, updated, opening.size() + corrections.size(), r.rows().size() - plan.items().size());
        audit.record("PRODUCTS_IMPORTED", "PRODUCT", null, "Imported a product list: " + created + " new, " + updated + " updated, stock changed for " + out.stocked()
                + (out.skipped() > 0 ? ", " + out.skipped() + " row(s) left out" : ""));
        return out;
    }

    private Plan plan(Request r) {
        settings.tradingWarehouse(r.warehouseId());
        Map<String, Row> byBarcode = new HashMap<>(), bySku = new HashMap<>(), byName = new HashMap<>();
        Map<String, Boolean> fractions = new HashMap<>();
        for (Row u : products.units()) {
            fractions.put(key(u.str("code")), u.bool("allowsFraction"));
            fractions.putIfAbsent(key(u.str("name")), u.bool("allowsFraction"));
        }
        for (Row p : db.list("""
                SELECT p.id, p.sku, p.barcode, p.name, p.description, p.category_id, p.brand, p.base_unit_id, p.purchase_price, p.selling_price, p.wholesale_price, p.min_price,
                       p.reorder_level, p.reorder_quantity, p.warehouse_reorder_level, p.warehouse_reorder_quantity, p.tax_code_id, p.preferred_supplier_id, p.is_stocked,
                       p.status, p.track_serial, p.track_batch, u.allows_fraction, COALESCE(b.quantity, 0) AS held, b.last_movement_id IS NOT NULL AS moved
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL ORDER BY p.status = 'ACTIVE', p.id DESC""", map("w", r.warehouseId()))) {
            if (!blank(p.str("barcode"))) byBarcode.put(key(p.str("barcode")), p);
            bySku.put(key(p.str("sku")), p);
            byName.put(key(p.str("name")), p);   // the oldest active product wins when names repeat
        }
        List<Item> items = new ArrayList<>();
        List<Checked> checked = new ArrayList<>();
        Map<Object, Integer> seen = new HashMap<>();
        for (int n = 0; n < r.rows().size(); n++) {
            Line l = r.rows().get(n);
            Row p = !blank(l.barcode()) ? byBarcode.get(key(l.barcode())) : null;
            if (p == null && !blank(l.sku())) p = bySku.get(key(l.sku()));
            if (p == null && !blank(l.name())) p = byName.get(key(l.name()));
            BigDecimal quantity = ProductListReader.number(l.quantity()), selling = ProductListReader.number(l.sellingPrice()),
                    cost = ProductListReader.number(l.costPrice()), reorder = ProductListReader.number(l.reorderLevel());
            boolean fraction = p != null ? p.bool("allowsFraction") : fractions.getOrDefault(key(l.unit()), false);
            String error = null;
            if (p == null && blank(l.name())) error = "No product name";
            else if (p == null && l.name().trim().length() > 180) error = "The name is too long (180 characters at most)";
            else if (bad(l.quantity(), quantity)) error = "\"" + l.quantity().trim() + "\" is not a quantity";
            else if (bad(l.sellingPrice(), selling)) error = "\"" + l.sellingPrice().trim() + "\" is not a price";
            else if (bad(l.costPrice(), cost)) error = "\"" + l.costPrice().trim() + "\" is not a cost price";
            else if (bad(l.reorderLevel(), reorder)) error = "\"" + l.reorderLevel().trim() + "\" is not a re-order level";
            else if (p == null && !blank(l.barcode()) && !l.barcode().trim().matches("[A-Za-z0-9\\-. $/+%]{1,60}")) error = "The barcode has characters that cannot be used";
            else if (p == null && !blank(l.sku()) && l.sku().trim().length() > 50) error = "The SKU is too long (50 characters at most)";
            else if (quantity != null && quantity.stripTrailingZeros().scale() > (fraction ? 4 : 0)) error = "This product is counted in whole units";
            else if (p != null && quantity != null && !p.bool("isStocked")) error = "This is a service and does not hold stock";
            else if (p != null && quantity != null && !"ACTIVE".equals(p.str("status"))) error = "This product is not active";
            else if (p != null && quantity != null && (p.bool("trackSerial") || p.bool("trackBatch"))) error = "This product is tracked by serial or batch number; receive it through Purchasing";
            else if (p != null && selling != null && selling.signum() > 0 && p.get("wholesalePrice") != null && p.dec("wholesalePrice").compareTo(selling) > 0) error = "The selling price would be below the wholesale price";
            else if (p != null && selling != null && selling.signum() > 0 && p.get("minPrice") != null && p.dec("minPrice").compareTo(selling) > 0) error = "The selling price would be below the lowest price allowed";
            Integer earlier = error != null ? null : seen.putIfAbsent(p != null ? p.lng("id") : key(l.name()), n);
            if (earlier == null && error == null && p == null) {
                if (!blank(l.barcode())) earlier = seen.putIfAbsent("barcode " + key(l.barcode()), n);
                if (earlier == null && !blank(l.sku())) earlier = seen.putIfAbsent("sku " + key(l.sku()), n);
            }
            if (earlier != null) error = "Same product as row " + (earlier + 1);
            BigDecimal held = p == null ? BigDecimal.ZERO : p.dec("held");
            if (error != null) {
                checked.add(new Checked(n, "ERROR", error, p == null ? null : p.lng("id"), p == null ? null : p.str("name"), null, null));
                continue;
            }
            items.add(new Item(n, l, p, quantity, selling, cost, reorder));
            String note = p == null && cost == null && quantity != null && quantity.signum() > 0 ? "No cost price: enter it later, or at the sale, so profit is right"
                    : p == null && selling == null ? "No selling price: staff enter the price at each sale" : null;
            checked.add(new Checked(n, p == null ? "NEW" : "EXISTING", note, p == null ? null : p.lng("id"), p == null ? null : p.str("name"), held,
                    quantity == null ? held : r.quantities() == Quantities.ADD ? held.add(quantity) : quantity));
        }
        return new Plan(items, checked);
    }

    /** Changes only what the row gives. Goes through the normal product update, so price changes are logged and flagged as usual. */
    private boolean update(Row p, Item i, Long category) {
        boolean same = (i.selling() == null || i.selling().compareTo(p.dec("sellingPrice")) == 0) && (i.cost() == null || i.cost().compareTo(p.dec("purchasePrice")) == 0)
                && (i.reorder() == null || i.reorder().compareTo(p.dec("reorderLevel")) == 0) && (category == null || category.equals(p.lng("categoryId")));
        if (same) return false;
        products.update(p.lng("id"), new ProductService.ProductForm(p.str("sku"), p.str("barcode"), p.str("name"), p.str("description"), category == null ? p.lng("categoryId") : category,
                p.str("brand"), p.lng("baseUnitId"), i.cost() == null ? p.dec("purchasePrice") : i.cost(), i.selling() == null ? p.dec("sellingPrice") : i.selling(),
                p.dec("wholesalePrice"), i.reorder() == null ? p.dec("reorderLevel") : i.reorder(), p.dec("reorderQuantity"), p.lng("taxCodeId"), p.lng("preferredSupplierId"),
                p.bool("isStocked"), null, null, null, p.dec("minPrice"), p.dec("warehouseReorderLevel"), p.dec("warehouseReorderQuantity")));
        return true;
    }

    private Long unit(Map<String, Long> units, String name) {
        String k = key(name);
        Long found = units.get(k);
        if (found == null && k.endsWith("s")) found = units.get(k.substring(0, k.length() - 1));
        if (found != null) return found;
        long id = products.createUnit(new ProductService.UnitForm(cut(name, 20), cut(name, 60), false)).lng("id");
        units.put(k, id);
        return id;
    }

    private static Long defaultUnit(List<Row> units) {
        List<Row> active = units.stream().filter(u -> u.bool("active")).toList();
        return active.stream().filter(u -> List.of("PCS", "PC", "PIECE", "UNIT", "EA").contains(u.str("code").toUpperCase(Locale.ROOT))).findFirst()
                .or(() -> active.stream().findFirst()).orElseThrow(() -> ApiException.rule("NO_UNIT", "Add a unit of measure, such as pieces, first.")).lng("id");
    }

    private static boolean bad(String typed, BigDecimal n) {
        return !blank(typed) && (n == null || n.compareTo(LIMIT) > 0);
    }

    private static String key(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String cut(String s, int max) {
        String t = s.trim();
        return t.length() > max ? t.substring(0, max).trim() : t;
    }

    private static String trim(String s) {
        return blank(s) ? null : s.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
