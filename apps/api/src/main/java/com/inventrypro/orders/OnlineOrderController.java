package com.inventrypro.orders;

import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Orders customers placed from WhatsApp messages, for the owner and the shop's staff. */
@RestController
@RequestMapping("/api/online-orders")
@RequiredArgsConstructor
public class OnlineOrderController {
    private final OnlineOrderService orders;

    record Reason(@NotBlank @Size(max = 500) String reason) {}

    @GetMapping("/account")
    @Can({"org.manage", "sales.create", "whatsapp.send", "whatsapp.bulk"})
    Row account() {
        return orders.account();
    }

    @PutMapping("/account")
    @Can("org.manage")
    Row saveAccount(@Valid @RequestBody OnlineOrderService.AccountForm f) {
        return orders.saveAccount(f);
    }

    @GetMapping
    @Can({"sales.create", "sales.view_all"})
    PageResult list(@RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return orders.list(status, q, page, size);
    }

    @GetMapping("/{id}")
    @Can({"sales.create", "sales.view_all"})
    Row get(@PathVariable long id) {
        return orders.get(id);
    }

    @GetMapping("/{id}/proof")
    @Can({"sales.create", "sales.view_all"})
    ResponseEntity<byte[]> proof(@PathVariable long id) {
        return DocumentController.image(orders.proofImage(id));
    }

    @GetMapping("/{id}/receipt")
    @Can({"sales.create", "sales.view_all"})
    ResponseEntity<byte[]> receipt(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        return DocumentController.pdf(orders.receiptFor(id), download);
    }

    @PostMapping("/{id}/confirm")
    @Can("sales.create")
    Row confirm(@PathVariable long id) {
        return orders.confirm(id);
    }

    @PostMapping("/{id}/reject-payment")
    @Can("sales.create")
    Row reject(@PathVariable long id, @Valid @RequestBody Reason r) {
        return orders.rejectPayment(id, r.reason());
    }

    @PostMapping("/{id}/cancel")
    @Can("sales.create")
    Row cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        return orders.cancel(id, r.reason());
    }

    @PostMapping("/{id}/delivered")
    @Can("sales.create")
    Row delivered(@PathVariable long id) {
        return orders.delivered(id);
    }
}
