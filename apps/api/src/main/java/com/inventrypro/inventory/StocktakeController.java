package com.inventrypro.inventory;

import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Stock counts, and the sheet that sets quantities and re-order levels for every product at once. */
@RestController
@RequestMapping("/api/inventory")
@RequiredArgsConstructor
public class StocktakeController {
    private final StocktakeService counts;
    private final StockSetupService setup;
    private final Idempotency idempotency;

    @GetMapping("/setup")
    @Can({"inventory.adjust", "products.manage"})
    Map<String, Object> sheet(@RequestParam(required = false) Long shopId, @RequestParam(required = false) Long warehouseId) {
        return setup.sheet(shopId, warehouseId);
    }

    @PostMapping("/setup")
    @Can({"inventory.adjust", "products.manage"})
    StockSetupService.Result save(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody StockSetupService.Request r) {
        return idempotency.run("STOCK_SETUP", key, r, StockSetupService.Result.class, () -> setup.save(r));
    }

    @GetMapping("/counts")
    @Can({"inventory.stocktake", "inventory.stocktake_approve"})
    PageResult list(@RequestParam(required = false) Long warehouseId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return counts.list(warehouseId, page, size);
    }

    @PostMapping("/counts")
    @Can("inventory.stocktake")
    Row start(@Valid @RequestBody StocktakeService.Start r) {
        return counts.start(r);
    }

    @GetMapping("/counts/{id}")
    @Can({"inventory.stocktake", "inventory.stocktake_approve"})
    Row get(@PathVariable long id) {
        return counts.get(id);
    }

    @PutMapping("/counts/{id}/lines")
    @Can("inventory.stocktake")
    Row count(@PathVariable long id, @Valid @RequestBody StocktakeService.Counts r) {
        return counts.count(id, r);
    }

    @PostMapping("/counts/{id}/submit")
    @Can("inventory.stocktake")
    Row submit(@PathVariable long id) {
        return counts.submit(id);
    }

    @PostMapping("/counts/{id}/approve")
    @Can("inventory.stocktake_approve")
    Row approve(@PathVariable long id) {
        return counts.approve(id);
    }

    @PostMapping("/counts/{id}/cancel")
    @Can("inventory.stocktake")
    Row cancel(@PathVariable long id) {
        return counts.cancel(id);
    }
}
