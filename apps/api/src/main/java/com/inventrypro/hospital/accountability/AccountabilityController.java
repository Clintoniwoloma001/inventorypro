package com.inventrypro.hospital.accountability;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.ReportService;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

@RestController
@RequestMapping("/api/hospital/accountability")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_ACCOUNTABILITY)
public class AccountabilityController {
    private final AccountabilityService service;
    private final ManagementReport management;
    private final com.inventrypro.hospital.clinical.Clinic clinic;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 5, max = 500) String reason) {}

    record Note(@Size(max = 1000) String note) {}

    @GetMapping("/mine")
    @TenantUser
    Map<String, Object> mine() {
        return service.mine();
    }

    @GetMapping("/stores")
    @Can({"accountability.report", "hospital.stock.use"})
    List<Row> stores() {
        return clinic.stores();
    }

    @PostMapping("/emergency-exit")
    @TenantUser
    long emergency(@Valid @RequestBody Reason r) {
        return service.emergency(r.reason());
    }

    record Permit(@NotNull Long employeeId, @NotBlank @Size(min = 5, max = 500) String reason) {}

    @PostMapping("/permits")
    @Can("accountability.override")
    long permit(@Valid @RequestBody Permit p) {
        return service.permit(p.employeeId(), p.reason());
    }

    @PostMapping("/exceptions/{id}/review")
    @Can("accountability.override")
    void approveException(@PathVariable long id, @Valid @RequestBody Note n) {
        service.approveException(id, n.note());
    }

    @GetMapping("/rules")
    @Can("accountability.settings")
    List<Row> rules() {
        return service.rules();
    }

    @PostMapping("/rules")
    @Can("accountability.settings")
    long addRule(@Valid @RequestBody AccountabilityService.RuleForm f) {
        return service.rule(null, f);
    }

    @PutMapping("/rules/{id}")
    @Can("accountability.settings")
    void rule(@PathVariable long id, @Valid @RequestBody AccountabilityService.RuleForm f) {
        service.rule(id, f);
    }

    record Open(@NotNull Long warehouseId, LocalDate date, Long shiftId) {}

    @PostMapping("/reports")
    @Can("accountability.report")
    Row open(@Valid @RequestBody Open o) {
        return service.open(o.warehouseId(), o.date(), o.shiftId());
    }

    @GetMapping("/reports")
    @Can({"accountability.report", "accountability.review", "hospital.reports.view"})
    List<Row> reports(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) String status) {
        return service.reports(from, to, warehouseId, status);
    }

    @GetMapping("/reports/{id}")
    @Can({"accountability.report", "accountability.review", "hospital.reports.view"})
    Row report(@PathVariable long id) {
        return service.report(id);
    }

    @PostMapping("/reports/{id}/opening")
    @Can("accountability.report")
    void opening(@PathVariable long id, @Valid @RequestBody Note n) {
        service.confirmOpening(id, n.note());
    }

    @PostMapping("/reports/{id}/submit")
    @Can("accountability.report")
    Row submit(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody AccountabilityService.SubmitForm f) {
        return idempotency.run("H_DAY_REPORT_" + id, key, f, Row.class, () -> service.submit(id, f));
    }

    @PostMapping("/reports/{id}/approve")
    @Can("accountability.review")
    void approve(@PathVariable long id, @Valid @RequestBody Note n) {
        service.approve(id, n.note());
    }

    @GetMapping("/variances")
    @Can("accountability.review")
    List<Row> variances(@RequestParam(required = false) String status, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return service.variances(status, from, to);
    }

    @GetMapping("/variances/{id}")
    @Can("accountability.review")
    Row variance(@PathVariable long id) {
        return service.variance(id);
    }

    record Progress(@NotNull @Pattern(regexp = "UNDER_INVESTIGATION|ESCALATED") String status, @NotBlank @Size(min = 3, max = 1000) String note) {}

    @PostMapping("/variances/{id}/progress")
    @Can("accountability.review")
    void progress(@PathVariable long id, @Valid @RequestBody Progress p) {
        service.progress(id, p.status(), p.note());
    }

    @PostMapping("/variances/{id}/ask")
    @Can("accountability.review")
    long ask(@PathVariable long id, @Valid @RequestBody AccountabilityService.AskForm f) {
        return service.ask(id, f);
    }

    @PostMapping("/variances/{id}/settle")
    @Can("accountability.review")
    boolean settle(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody AccountabilityService.DetermineForm f) {
        return idempotency.run("H_VARIANCE_" + id, key, f, Boolean.class, () -> {
            DocRef d = service.determine(id, f);
            return d != null;
        });
    }

    @GetMapping("/explanations/{id}")
    @TenantUser
    Row explanation(@PathVariable long id) {
        return service.explanation(id);
    }

    @PostMapping("/explanations/{id}")
    @TenantUser
    void explain(@PathVariable long id, @Valid @RequestBody AccountabilityService.ExplainForm f) {
        service.explain(id, f);
    }

    record Decide(@NotNull @Pattern(regexp = "ACCEPTED|PARTIALLY_ACCEPTED|REJECTED|UNDER_INVESTIGATION|ESCALATED|CLOSED") String decision, @NotBlank @Size(min = 5, max = 1000) String note) {}

    @PostMapping("/explanations/{id}/review")
    @Can("accountability.review")
    void review(@PathVariable long id, @Valid @RequestBody Decide d) {
        service.review(id, d.decision(), d.note());
    }

    @GetMapping("/centre")
    @Can("accountability.review")
    Map<String, Object> centre(@RequestParam(required = false) LocalDate date) {
        return service.centre(date);
    }

    @GetMapping("/management")
    @Can("accountability.review")
    ManagementReport.Built management(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long warehouseId) {
        return management.build(from, to, departmentId, warehouseId);
    }

    @GetMapping("/management/file")
    @Can("accountability.review")
    ResponseEntity<byte[]> file(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long warehouseId, @RequestParam @Pattern(regexp = "pdf|xlsx") String format) {
        ReportService.File f = management.file(management.build(from, to, departmentId, warehouseId), format);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType())).header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.name()).build().toString()).body(f.bytes());
    }
}
