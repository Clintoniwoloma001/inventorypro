package com.inventrypro.inventory;

import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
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

import java.util.List;
import java.util.Map;

/** The owner's warehouse, and transfers from it to the shops. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TransferController {
    private final TransferService transfers;
    private final Idempotency idempotency;

    public record Cancel(@Size(max = 500) String reason) {}

    // ------------------------------------------------------------------ owner only

    @GetMapping("/warehouse/{id}/stock")
    @Can("warehouse.manage")
    Map<String, Object> stock(@PathVariable long id, @RequestParam(required = false) String q) {
        return transfers.stock(id, q);
    }

    @GetMapping("/warehouse/{id}/refill")
    @Can("warehouse.manage")
    List<Row> refill(@PathVariable long id, @RequestParam(defaultValue = "false") boolean all) {
        return transfers.refill(id, all);
    }

    @PutMapping("/warehouse/levels/{productId}")
    @Can("warehouse.manage")
    void levels(@PathVariable long productId, @Valid @RequestBody TransferService.Levels l) {
        transfers.setLevels(productId, l);
    }

    @PostMapping("/transfers/dispatch")
    @Can("warehouse.manage")
    TransferService.Dispatched dispatch(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody TransferService.Dispatch r) {
        return idempotency.run("TRANSFER_DISPATCH", key, r, TransferService.Dispatched.class, () -> transfers.dispatch(r));
    }

    @PostMapping("/transfers/{id}/send")
    @Can("warehouse.manage")
    DocRef send(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody TransferService.SendRequested r) {
        return idempotency.run("TRANSFER_SEND", key, Map.of("id", id, "request", r), DocRef.class, () -> transfers.sendRequested(id, r));
    }

    // ------------------------------------------------------------------ shops

    @PostMapping("/transfers/requests")
    @Can("inventory.transfer")
    DocRef request(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody TransferService.Request r) {
        return idempotency.run("TRANSFER_REQUEST", key, r, DocRef.class, () -> transfers.request(r));
    }

    @PostMapping("/transfers/{id}/receive")
    @Can("inventory.transfer")
    DocRef receive(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody TransferService.Receipt r) {
        return idempotency.run("TRANSFER_RECEIVE", key, Map.of("id", id, "receipt", r), DocRef.class, () -> transfers.receive(id, r));
    }

    @PostMapping("/transfers/{id}/cancel")
    @Can({"inventory.transfer", "warehouse.manage"})
    DocRef cancel(@PathVariable long id, @Valid @RequestBody Cancel c) {
        return transfers.cancel(id, c.reason());
    }

    @GetMapping("/transfers")
    @Can({"inventory.transfer", "inventory.view", "warehouse.manage"})
    PageResult list(@RequestParam(required = false) String status, @RequestParam(required = false) Long shopId,
                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return transfers.list(status, shopId, page, size);
    }

    @GetMapping("/transfers/{id}")
    @Can({"inventory.transfer", "inventory.view", "warehouse.manage"})
    Row get(@PathVariable long id) {
        return transfers.get(id);
    }
}
