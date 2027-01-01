package com.inventrypro.inventory;

import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Brings stock in one store to what is really there. The first stock a store ever holds of a product is opening stock, at
 * the product's cost price; any later difference is a count correction, which shows in the accounts as a gain or a loss.
 */
@Service
@RequiredArgsConstructor
public class StockCorrections {
    private final TenantDb db;
    private final InventoryService inventory;

    /** What each product holds now, and whether it has ever moved here. Products without a record count as 0. */
    Map<Long, BigDecimal> held(long warehouseId, List<Long> products) {
        Map<Long, BigDecimal> out = new HashMap<>();
        products.forEach(p -> out.put(p, BigDecimal.ZERO));
        if (!products.isEmpty()) db.list("SELECT product_id, quantity FROM stock_balances WHERE tenant_id = :tenantId AND warehouse_id = :w AND product_id IN (:ids)",
                map("w", warehouseId, "ids", products)).forEach(r -> out.put(r.lng("productId"), r.dec("quantity")));
        return out;
    }

    /** Applies signed changes; zero changes are left out. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int apply(long warehouseId, Map<Long, BigDecimal> changes, String note) {
        Map<Long, BigDecimal> real = new HashMap<>(changes);
        real.values().removeIf(v -> v.signum() == 0);
        if (real.isEmpty()) return 0;
        Map<String, Object> key = map("w", warehouseId, "ids", List.copyOf(real.keySet()));
        var moved = db.list("SELECT DISTINCT product_id FROM stock_movements WHERE tenant_id = :tenantId AND warehouse_id = :w AND product_id IN (:ids)", key)
                .stream().map(r -> r.lng("productId")).collect(Collectors.toSet());
        Map<Long, BigDecimal> costs = db.list("SELECT id, purchase_price FROM products WHERE tenant_id = :tenantId AND id IN (:ids)", map("ids", List.copyOf(real.keySet())))
                .stream().collect(Collectors.toMap(r -> r.lng("id"), r -> r.dec("purchasePrice")));
        List<InventoryService.OpeningLine> opening = new ArrayList<>();
        List<InventoryService.AdjustmentLine> corrections = new ArrayList<>();
        real.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            if (!moved.contains(e.getKey()) && e.getValue().signum() > 0) {
                opening.add(new InventoryService.OpeningLine(e.getKey(), e.getValue(), costs.getOrDefault(e.getKey(), BigDecimal.ZERO)));
            } else corrections.add(new InventoryService.AdjustmentLine(e.getKey(), e.getValue(), null));
        });
        if (!opening.isEmpty()) inventory.opening(new InventoryService.OpeningRequest(warehouseId, null, note, opening));
        if (!corrections.isEmpty()) inventory.adjust(new InventoryService.AdjustmentRequest(warehouseId, null, "CORRECTION", note, corrections));
        return real.size();
    }
}
