package com.inventrypro.inventory;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/** One sheet for every product: how many the shop and the warehouse hold, and when each should be re-ordered. */
@Service
@RequiredArgsConstructor
public class StockSetupService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final StockLedger ledger;
    private final StockCorrections corrections;
    private final AuditService audit;

    /** Blank (null) leaves a figure as it is. The "before" figures are what the person saw, so a sale made meanwhile is not undone. */
    public record Line(@NotNull Long productId,
                       @DecimalMin("0") @DecimalMax("999999999") BigDecimal shopQuantity, BigDecimal shopBefore,
                       @DecimalMin("0") @DecimalMax("999999999") BigDecimal shopLevel,
                       @DecimalMin("0") @DecimalMax("999999999") BigDecimal warehouseQuantity, BigDecimal warehouseBefore,
                       @DecimalMin("0") @DecimalMax("999999999") BigDecimal warehouseLevel) {}

    public record Request(Long shopId, Long warehouseId, @NotEmpty @Size(max = 1000) List<@Valid Line> lines) {}

    public record Result(int stock, int levels) {}

    @Transactional(readOnly = true)
    public Map<String, Object> sheet(Long shopId, Long warehouseId) {
        if (shopId != null) settings.shop(shopId);
        if (warehouseId != null) warehouse(warehouseId);
        List<Row> rows = db.list("""
                SELECT p.id AS product_id, p.sku, p.name, c.name AS category_name, u.code AS unit_code, u.allows_fraction, p.track_serial OR p.track_batch AS tracked,
                       COALESCE(s.quantity, 0) AS shop_quantity, p.reorder_level AS shop_level,
                       COALESCE(b.quantity, 0) AS warehouse_quantity, COALESCE(p.warehouse_reorder_level, 0) AS warehouse_level
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                  LEFT JOIN stock_balances s ON s.tenant_id = p.tenant_id AND s.product_id = p.id AND s.warehouse_id = :s
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked
                 ORDER BY p.name LIMIT 5000""", map("s", shopId == null ? 0L : shopId, "w", warehouseId == null ? 0L : warehouseId));
        if (warehouseId == null) rows.forEach(r -> {
            r.remove("warehouseQuantity");
            r.remove("warehouseLevel");
        });
        return map("items", rows);
    }

    @Transactional
    public Result save(Request r) {
        boolean quantities = r.lines().stream().anyMatch(l -> l.shopQuantity() != null || l.warehouseQuantity() != null);
        boolean shopLevels = r.lines().stream().anyMatch(l -> l.shopLevel() != null);
        boolean warehouseSide = r.lines().stream().anyMatch(l -> l.warehouseQuantity() != null || l.warehouseLevel() != null);
        if (quantities && !Principals.can("inventory.adjust")) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot change stock quantities.");
        if (shopLevels && !Principals.can("products.manage")) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot change re-order levels.");
        if (warehouseSide) {
            if (r.warehouseId() == null) throw ApiException.badRequest("WAREHOUSE", "Choose the warehouse.");
            warehouse(r.warehouseId());
        }
        if (r.lines().stream().anyMatch(l -> l.shopQuantity() != null)) {
            if (r.shopId() == null) throw ApiException.badRequest("SHOP", "Choose the store.");
            settings.shop(r.shopId());
        }
        List<Long> ids = r.lines().stream().map(Line::productId).toList();
        if (ids.stream().distinct().count() != ids.size()) throw ApiException.badRequest("REPEATED", "A product is listed twice.");
        Map<Long, Row> products = db.list("SELECT id, name, reorder_level, warehouse_reorder_level FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL AND is_stocked AND id IN (:ids)", map("ids", ids))
                .stream().collect(Collectors.toMap(p -> p.lng("id"), Function.identity()));
        if (products.size() != ids.size()) throw ApiException.notFound("Product");

        // Every stock row first, in one order, so a sale at the same moment waits or is seen.
        List<StockLedger.Key> keys = new ArrayList<>();
        for (Line l : r.lines()) {
            if (l.shopQuantity() != null) keys.add(new StockLedger.Key(l.productId(), r.shopId()));
            if (l.warehouseQuantity() != null) keys.add(new StockLedger.Key(l.productId(), r.warehouseId()));
        }
        ledger.lock(keys);
        int stock = set(r.shopId(), r.lines(), products, Line::shopQuantity, Line::shopBefore);
        stock += set(r.warehouseId(), r.lines(), products, Line::warehouseQuantity, Line::warehouseBefore);

        int levels = 0;
        List<Map<String, Object>> changed = new ArrayList<>();
        for (Line l : r.lines()) {
            Row p = products.get(l.productId());
            boolean shop = l.shopLevel() != null && l.shopLevel().compareTo(p.dec("reorderLevel")) != 0;
            BigDecimal old = p.get("warehouseReorderLevel") == null ? BigDecimal.ZERO : p.dec("warehouseReorderLevel");
            boolean wh = l.warehouseLevel() != null && l.warehouseLevel().compareTo(old) != 0;
            if (!shop && !wh) continue;
            db.update("""
                    UPDATE products SET reorder_level = COALESCE(CAST(:s AS numeric), reorder_level), updated_at = :now,
                           warehouse_reorder_level = CASE WHEN :wh THEN NULLIF(CAST(:w AS numeric), 0) ELSE warehouse_reorder_level END
                     WHERE tenant_id = :tenantId AND id = :id""", map("s", shop ? l.shopLevel() : null, "wh", wh, "w", l.warehouseLevel(), "now", Clock.now(), "id", l.productId()));
            levels++;
            Map<String, Object> m = new LinkedHashMap<>(map("product", p.str("name")));
            if (shop) m.putAll(map("storeBefore", p.dec("reorderLevel"), "store", l.shopLevel()));
            if (wh) m.putAll(map("warehouseBefore", old, "warehouse", l.warehouseLevel()));
            changed.add(m);
        }
        if (levels > 0) audit.record("REORDER_LEVELS_SET", "PRODUCT", null, "Set re-order levels for " + levels + (levels == 1 ? " product" : " products"), null, map("changes", changed));
        return new Result(stock, levels);
    }

    private int set(Long store, List<Line> lines, Map<Long, Row> products, Function<Line, BigDecimal> wanted, Function<Line, BigDecimal> before) {
        List<Line> mine = lines.stream().filter(l -> wanted.apply(l) != null).toList();
        if (mine.isEmpty()) return 0;
        Map<Long, BigDecimal> held = corrections.held(store, mine.stream().map(Line::productId).toList());
        List<String> moved = mine.stream().filter(l -> before.apply(l) == null || before.apply(l).compareTo(held.get(l.productId())) != 0)
                .map(l -> products.get(l.productId()).str("name")).toList();
        if (!moved.isEmpty()) {
            throw ApiException.conflict("STOCK_CHANGED", "The stock of " + String.join(", ", moved.subList(0, Math.min(3, moved.size())))
                    + (moved.size() > 3 ? " and " + (moved.size() - 3) + " more" : "") + " changed while this sheet was open. Nothing was saved. Reload the sheet and check those quantities.");
        }
        Map<Long, BigDecimal> changes = new LinkedHashMap<>();
        mine.forEach(l -> changes.put(l.productId(), Money.qty(wanted.apply(l)).subtract(held.get(l.productId()))));
        return corrections.apply(store, changes, "Set on the stock sheet");
    }

    private void warehouse(long id) {
        if (!Principals.can("warehouse.manage")) throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner works with the warehouse.");
        Row w = settings.tradingWarehouse(id);
        if (!Locations.WAREHOUSE.equals(w.str("kind"))) throw ApiException.rule("NOT_A_WAREHOUSE", w.str("name") + " is a shop, not a warehouse.");
    }
}
