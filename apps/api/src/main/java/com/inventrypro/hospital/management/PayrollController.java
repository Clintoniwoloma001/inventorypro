package com.inventrypro.hospital.management;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Salaries, payslips and staff loans. */
@RestController
@RequestMapping("/api/hospital")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_PAYROLL)
public class PayrollController {
    private final PayrollService payroll;
    private final DocumentService documents;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    @GetMapping("/payroll/settings")
    @Can({"payroll.manage", "payroll.approve"})
    Row settings() {
        return payroll.settings();
    }

    @PutMapping("/payroll/settings")
    @Can("payroll.approve")
    void settings(@Valid @RequestBody PayrollService.SettingsForm f) {
        payroll.settings(f);
    }

    @GetMapping("/payroll/people")
    @Can({"payroll.manage", "payroll.approve"})
    List<Row> people(@RequestParam(required = false) Long branchId, @RequestParam(required = false) String q) {
        return payroll.people(branchId, q);
    }

    @PutMapping("/payroll/people/{id}")
    @Can("payroll.manage")
    void profile(@PathVariable long id, @Valid @RequestBody PayrollService.ProfileForm f) {
        payroll.profile(id, f);
    }

    @GetMapping("/payroll/runs")
    @Can({"payroll.manage", "payroll.approve"})
    List<Row> runs() {
        return payroll.runs();
    }

    @GetMapping("/payroll/runs/{id}")
    @Can({"payroll.manage", "payroll.approve"})
    Row run(@PathVariable long id) {
        return payroll.run(id);
    }

    @PostMapping("/payroll/runs")
    @Can("payroll.manage")
    DocRef prepare(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PayrollService.RunForm f) {
        return idempotency.run("H_PAYROLL", key, f, DocRef.class, () -> payroll.prepare(f));
    }

    @PostMapping("/payroll/runs/{id}/approve")
    @Can("payroll.approve")
    void approve(@PathVariable long id) {
        payroll.approve(id);
    }

    @PostMapping("/payroll/runs/{id}/paid")
    @Can({"payroll.manage", "payroll.approve"})
    void paid(@PathVariable long id, @Valid @RequestBody PayrollService.PayForm f) {
        payroll.paid(id, f);
    }

    @PostMapping("/payroll/runs/{id}/cancel")
    @Can("payroll.manage")
    void cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        payroll.cancel(id, r.reason());
    }

    @GetMapping("/payroll/owed")
    @Can({"payroll.manage", "payroll.approve"})
    Map<String, Object> owed() {
        return payroll.owed();
    }

    @PostMapping("/payroll/remit")
    @Can("payroll.approve")
    long remit(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PayrollService.RemitForm f) {
        return idempotency.run("H_REMIT", key, f, Long.class, () -> payroll.remit(f));
    }

    /** One's own payslips and loans. */
    @GetMapping("/my-pay")
    @TenantUser
    Map<String, Object> mine() {
        return payroll.mine();
    }

    @GetMapping("/payslips/{id}.pdf")
    @TenantUser
    ResponseEntity<byte[]> slip(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        return DocumentController.pdf(documents.payslip(payroll.slip(id)), download);
    }

    @GetMapping("/loans")
    @Can("loans.manage")
    List<Row> loans(@RequestParam(required = false) String status) {
        return payroll.loans(status);
    }

    @PostMapping("/loans")
    @TenantUser
    DocRef ask(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PayrollService.LoanForm f) {
        return idempotency.run("H_LOAN", key, f, DocRef.class, () -> payroll.ask(f));
    }

    @PostMapping("/loans/{id}/decide")
    @Can("loans.manage")
    void decide(@PathVariable long id, @Valid @RequestBody PayrollService.DecideForm f) {
        payroll.decide(id, f);
    }

    @PostMapping("/loans/{id}/pay-out")
    @Can("loans.manage")
    void payOut(@PathVariable long id, @Valid @RequestBody PayrollService.MoveForm f) {
        payroll.payOut(id, f);
    }

    @PostMapping("/loans/{id}/repay")
    @Can("loans.manage")
    boolean repay(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody PayrollService.MoveForm f) {
        return idempotency.run("H_LOAN_REPAY:" + id, key, f, Boolean.class, () -> {
            payroll.repay(id, f);
            return true;
        });
    }
}
