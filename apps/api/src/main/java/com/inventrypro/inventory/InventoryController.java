package com.inventrypro.inventory;

import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/inventory")
@RequiredArgsConstructor
public class InventoryController {
    private final InventoryService inventory;
    private final Idempotency idempotency;

    @GetMapping("/stock")
    @Can("inventory.view")
    PageResult stock(@RequestParam long warehouseId, @RequestParam(required = false) String q, @RequestParam(required = false) String filter,
                     @RequestParam(required = false) Long categoryId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return inventory.stock(warehouseId, q, filter, categoryId, page, size);
    }

    @GetMapping("/summary")
    @Can("inventory.view")
    Map<String, Object> summary(@RequestParam long warehouseId) {
        return inventory.summary(warehouseId);
    }

    @GetMapping("/movements")
    @Can("inventory.movements")
    PageResult movements(@RequestParam(required = false) Long productId, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) String type,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return inventory.movements(productId, warehouseId, type, from, to, page, size);
    }

    @GetMapping("/adjustments")
    @Can({"inventory.adjust", "inventory.movements"})
    PageResult adjustments(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return inventory.adjustments(page, size);
    }

    @PostMapping("/adjustments")
    @Can("inventory.adjust")
    DocRef adjust(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody InventoryService.AdjustmentRequest r) {
        return idempotency.run("STOCK_ADJUSTMENT", key, r, DocRef.class, () -> inventory.adjust(r));
    }

    @PostMapping("/opening")
    @Can({"inventory.adjust", "inventory.import"})
    DocRef opening(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody InventoryService.OpeningRequest r) {
        return idempotency.run("OPENING_STOCK", key, r, DocRef.class, () -> inventory.opening(r));
    }

    @GetMapping("/reorder")
    @Can({"inventory.view", "purchases.create"})
    List<Row> reorder(@RequestParam long warehouseId, @RequestParam(defaultValue = "false") boolean all) {
        return inventory.reorder(warehouseId, all);
    }
}
