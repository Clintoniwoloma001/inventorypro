package com.inventrypro.purchasing;

import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/purchases")
@RequiredArgsConstructor
public class PurchaseController {
    private final PurchaseService purchases;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(max = 300) String reason) {}

    @GetMapping("/orders")
    @Can("purchases.view")
    PageResult list(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) Long supplierId,
                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return purchases.list(q, status, supplierId, page, size);
    }

    @GetMapping("/orders/{id}")
    @Can("purchases.view")
    Row get(@PathVariable long id) {
        return purchases.get(id);
    }

    @PostMapping("/orders")
    @Can("purchases.create")
    DocRef create(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PurchaseService.OrderRequest r) {
        return idempotency.run("PURCHASE_ORDER", key, r, DocRef.class, () -> purchases.create(r));
    }

    @PostMapping("/orders/reorder")
    @Can("purchases.create")
    PurchaseService.Created reorder(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PurchaseService.ReorderRequest r) {
        return idempotency.run("REORDER", key, r, PurchaseService.Created.class, () -> purchases.fromReorder(r));
    }

    @PostMapping("/orders/{id}/approve")
    @Can("purchases.approve")
    DocRef approve(@PathVariable long id) {
        return purchases.approve(id);
    }

    @PostMapping("/orders/{id}/cancel")
    @Can({"purchases.create", "purchases.approve"})
    DocRef cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        return purchases.cancel(id, r.reason());
    }

    @PostMapping("/orders/{id}/close")
    @Can({"purchases.create", "purchases.approve"})
    DocRef close(@PathVariable long id) {
        return purchases.close(id);
    }

    @PostMapping("/orders/{id}/receipts")
    @Can("purchases.receive")
    DocRef receive(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PurchaseService.ReceiveRequest r) {
        return idempotency.run("GOODS_RECEIPT", key, Map.of("order", id, "request", r), DocRef.class, () -> purchases.receive(id, r));
    }

    @PostMapping("/orders/{id}/bills")
    @Can("purchases.invoice")
    DocRef bill(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PurchaseService.BillRequest r) {
        return idempotency.run("SUPPLIER_BILL", key, Map.of("order", id, "request", r), DocRef.class, () -> purchases.bill(id, r));
    }
}
