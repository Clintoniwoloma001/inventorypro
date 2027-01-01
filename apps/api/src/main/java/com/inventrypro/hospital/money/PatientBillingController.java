package com.inventrypro.hospital.money;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Patient bills, receipts, prices and the money that has not been asked for. */
@RestController
@Validated
@RequestMapping("/api/hospital/bills")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_BILLING)
public class PatientBillingController {
    private final PatientBillingService billing;
    private final DocumentService documents;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    @GetMapping
    @Can("patient_billing.view")
    PageResult list(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) Long patientId, @RequestParam(required = false) String payer, @RequestParam(required = false) LocalDate from,
                    @RequestParam(required = false) LocalDate to, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return billing.list(q, status, patientId, payer, from, to, page, size);
    }

    @GetMapping("/{id:\\d+}")
    @Can("patient_billing.view")
    Row get(@PathVariable long id) {
        return billing.get(id);
    }

    @PostMapping
    @Can("patient_billing.create")
    DocRef bill(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PatientBillingService.BillForm f) {
        return idempotency.run("H_BILL", key, f, DocRef.class, () -> billing.bill(f));
    }

    /** Needs both: giving out the items and charging for them. */
    @PostMapping("/checkout")
    @Can("patient_billing.create")
    Map<String, Object> checkout(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PatientBillingService.CheckoutForm f) {
        com.inventrypro.security.Principals.requirePermission("hospital.dispensing.create", "Your role cannot dispense.");
        return idempotency.run("H_CHECKOUT", key, f, Map.class, () -> billing.checkout(f));
    }

    @PostMapping("/{id}/payments")
    @Can("patient_billing.payments")
    DocRef pay(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PatientBillingService.PayForm f) {
        return idempotency.run("H_BILL_PAY:" + id, key, f, DocRef.class, () -> billing.pay(id, f));
    }

    @PostMapping("/payments/{id}/reverse")
    @Can("patient_billing.adjust")
    void reverse(@PathVariable long id, @Valid @RequestBody Reason r) {
        billing.reverse(id, r.reason());
    }

    @PostMapping("/{id}/cancel")
    @Can("patient_billing.adjust")
    void cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        billing.cancel(id, r.reason());
    }

    @GetMapping("/{id}/{type}.pdf")
    @Can("patient_billing.view")
    ResponseEntity<byte[]> pdf(@PathVariable long id, @PathVariable @Pattern(regexp = "invoice|receipt") String type, @RequestParam(defaultValue = "false") boolean download) {
        return DocumentController.pdf(documents.patientBill(billing.get(id), type), download);
    }

    @GetMapping("/unbilled")
    @Can("patient_billing.view")
    List<Row> unbilled(@RequestParam(required = false) Long patientId, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return billing.unbilled(patientId, from, to);
    }

    @GetMapping("/summary")
    @Can("patient_billing.view")
    Map<String, Object> summary(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return billing.summary(from, to);
    }

    @GetMapping("/prices")
    @Can({"patient_billing.view", "patient_billing.create"})
    List<Row> prices(@RequestParam(defaultValue = "false") boolean all) {
        return billing.prices(all);
    }

    @PostMapping("/prices")
    @Can("patient_billing.prices")
    long addPrice(@Valid @RequestBody PatientBillingService.PriceForm f) {
        return billing.savePrice(null, f);
    }

    @PutMapping("/prices/{id}")
    @Can("patient_billing.prices")
    long savePrice(@PathVariable long id, @Valid @RequestBody PatientBillingService.PriceForm f) {
        return billing.savePrice(id, f);
    }
}
