package com.inventrypro.sales;

import com.inventrypro.banking.PaymentService;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Point-of-sale checkout, invoices, receipts and cancellations. */
@RestController
@RequestMapping("/api/sales")
@RequiredArgsConstructor
public class SalesController {
    private final SaleService sales;
    private final PaymentService payments;
    private final Idempotency idempotency;

    @PostMapping
    @Can("sales.create")
    DocRef create(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody SaleService.SaleRequest r) {
        return idempotency.run("SALE", key, r, DocRef.class, () -> sales.create(r));
    }

    @GetMapping
    @Can({"sales.view_all", "sales.view_own"})
    PageResult list(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) Long customerId,
                    @RequestParam(required = false) String channel,
                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return sales.list(q, status, customerId, channel, from, to, page, size);
    }

    @GetMapping("/{id}")
    @Can({"sales.view_all", "sales.view_own", "sales.create"})
    Row get(@PathVariable long id) {
        return sales.get(id);
    }

    @PostMapping("/{id}/payments")
    @Can("receipts.create")
    DocRef pay(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PaymentService.PaymentRequest r) {
        Long customer = sales.customerOf(id);
        if (customer == null) throw com.inventrypro.common.ApiException.rule("WALK_IN", "This sale has no customer account; it was paid at the counter.");
        PaymentService.PaymentRequest forSale = new PaymentService.PaymentRequest(customer, r.amount(), r.method(), r.moneyAccountId(), r.date(),
                r.reference(), r.notes(), id, null);
        return idempotency.run("CUSTOMER_PAYMENT", key, forSale, DocRef.class, () -> payments.receiveFromCustomer(forSale));
    }

    @PostMapping("/{id}/cancel")
    @Can("sales.cancel")
    DocRef cancel(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody SaleService.CancelRequest r) {
        return idempotency.run("SALE_CANCEL", key, java.util.Map.of("id", id, "reason", r.reason()), DocRef.class, () -> sales.cancel(id, r.reason()));
    }
}
