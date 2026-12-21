package com.inventrypro.parties;

import com.inventrypro.banking.PaymentService;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.Idempotency;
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

import java.util.List;

/** Customers and suppliers, their statements, and money received from or paid to them. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PartyController {
    private final PartyService parties;
    private final PaymentService payments;
    private final Idempotency idempotency;

    @GetMapping("/customers")
    @Can({"customers.view", "sales.create"})
    PageResult customers(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean owing,
                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return parties.customers(q, status, owing, page, size);
    }

    @GetMapping("/customers/{id}")
    @Can("customers.view")
    Row customer(@PathVariable long id) {
        return parties.customer(id);
    }

    @PostMapping("/customers")
    @Can({"customers.manage", "sales.create"})
    Row createCustomer(@Valid @RequestBody PartyService.CustomerForm f) {
        return parties.saveCustomer(null, f);
    }

    @PutMapping("/customers/{id}")
    @Can("customers.manage")
    Row updateCustomer(@PathVariable long id, @Valid @RequestBody PartyService.CustomerForm f) {
        return parties.saveCustomer(id, f);
    }

    @GetMapping("/customer-categories")
    @Can({"customers.view", "sales.create"})
    List<Row> customerCategories() {
        return parties.customerCategories();
    }

    @PostMapping("/customers/{id}/payments")
    @Can("receipts.create")
    DocRef receive(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PaymentService.PaymentRequest r) {
        PaymentService.PaymentRequest req = withParty(id, r);
        return idempotency.run("CUSTOMER_PAYMENT", key, req, DocRef.class, () -> payments.receiveFromCustomer(req));
    }

    @GetMapping("/suppliers")
    @Can({"suppliers.view", "purchases.view"})
    PageResult suppliers(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return parties.suppliers(q, status, page, size);
    }

    @GetMapping("/suppliers/{id}")
    @Can("suppliers.view")
    Row supplier(@PathVariable long id) {
        return parties.supplier(id);
    }

    @PostMapping("/suppliers")
    @Can("suppliers.manage")
    Row createSupplier(@Valid @RequestBody PartyService.SupplierForm f) {
        return parties.saveSupplier(null, f);
    }

    @PutMapping("/suppliers/{id}")
    @Can("suppliers.manage")
    Row updateSupplier(@PathVariable long id, @Valid @RequestBody PartyService.SupplierForm f) {
        return parties.saveSupplier(id, f);
    }

    @PostMapping("/suppliers/{id}/payments")
    @Can("supplier_payments.create")
    DocRef pay(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PaymentService.PaymentRequest r) {
        PaymentService.PaymentRequest req = withParty(id, r);
        return idempotency.run("SUPPLIER_PAYMENT", key, req, DocRef.class, () -> payments.payToSupplier(req));
    }

    @GetMapping("/payments")
    @Can({"customers.balances", "suppliers.view", "banking.view"})
    PageResult payments(@RequestParam(required = false) String kind, @RequestParam(required = false) Long customerId, @RequestParam(required = false) Long supplierId,
                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return payments.list(kind, customerId, supplierId, page, size);
    }

    private static PaymentService.PaymentRequest withParty(long id, PaymentService.PaymentRequest r) {
        return new PaymentService.PaymentRequest(id, r.amount(), r.method(), r.moneyAccountId(), r.date(), r.reference(), r.notes(), r.documentId(), r.allocations());
    }
}
