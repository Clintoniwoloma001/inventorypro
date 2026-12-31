package com.inventrypro.hospital.clinical;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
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

@RestController
@RequestMapping("/api/hospital/lab")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class LabController {
    private final LabService lab;
    private final Idempotency idempotency;

    @GetMapping("/tests")
    @Can({"clinical.consult", "lab.work", "lab.verify", "clinical.settings"})
    List<Row> tests(@RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean all) {
        return lab.tests(q, all);
    }

    @PostMapping("/tests")
    @Can({"lab.verify", "clinical.settings"})
    long addTest(@Valid @RequestBody LabService.TestForm f) {
        return lab.test(null, f);
    }

    @PutMapping("/tests/{id}")
    @Can({"lab.verify", "clinical.settings"})
    void test(@PathVariable long id, @Valid @RequestBody LabService.TestForm f) {
        lab.test(id, f);
    }

    @PostMapping("/patients/{id}/orders")
    @Can("clinical.consult")
    DocRef order(@PathVariable long id, @RequestParam(required = false) Long visitId, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LabService.LabOrderForm f) {
        return idempotency.run("H_LAB_" + id, key, f, DocRef.class, () -> lab.order(id, visitId, f));
    }

    @GetMapping("/worklist")
    @Can({"lab.work", "lab.verify"})
    List<Row> worklist(@RequestParam(defaultValue = "OPEN") String view, @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return lab.worklist(view, q, from, to);
    }

    @GetMapping("/counts")
    @Can({"lab.work", "lab.verify"})
    Row counts() {
        return lab.counts();
    }

    @GetMapping("/items/{id}")
    @Can({"lab.work", "lab.verify", "clinical.chart"})
    Row item(@PathVariable long id) {
        return lab.item(id);
    }

    record Collect(@NotEmpty @Size(max = 30) List<Long> itemIds, @NotBlank @Size(max = 80) String specimen) {}

    @PostMapping("/collect")
    @Can({"lab.work", "clinical.nursing"})
    Row collect(@Valid @RequestBody Collect c) {
        return lab.collect(c.itemIds(), c.specimen());
    }

    record Receive(boolean accept, @Size(max = 500) String reason) {}

    @PostMapping("/specimens/{id}/receive")
    @Can("lab.work")
    void receive(@PathVariable long id, @Valid @RequestBody Receive r) {
        lab.receive(id, r.accept(), r.reason());
    }

    @PostMapping("/items/{id}/start")
    @Can("lab.work")
    void start(@PathVariable long id) {
        lab.start(id);
    }

    @PostMapping("/items/{id}/result")
    @Can("lab.work")
    boolean enter(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LabService.ResultForm f) {
        return idempotency.run("H_RESULT_" + id, key, f, Boolean.class, () -> {
            lab.enter(id, f);
            return true;
        });
    }

    record Repeat(boolean failed, @NotBlank @Size(min = 3, max = 500) String reason, Long warehouseId, @Size(max = 40) List<UsageService.@Valid UseLine> used) {}

    @PostMapping("/items/{id}/repeat")
    @Can({"lab.work", "lab.verify"})
    boolean repeat(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody Repeat r) {
        return idempotency.run("H_REPEAT_" + id, key, r, Boolean.class, () -> {
            lab.repeat(id, r.failed(), r.reason(), r.warehouseId(), r.used());
            return true;
        });
    }

    record Verify(@Size(max = 2000) String interpretation) {}

    @PostMapping("/items/{id}/verify")
    @Can("lab.verify")
    void verify(@PathVariable long id, @Valid @RequestBody Verify v) {
        lab.verify(id, v.interpretation());
    }

    record Cancel(@NotBlank @Size(min = 3, max = 500) String reason) {}

    @PostMapping("/items/{id}/cancel")
    @Can({"lab.work", "clinical.consult"})
    void cancel(@PathVariable long id, @Valid @RequestBody Cancel c) {
        lab.cancel(id, c.reason());
    }

    @GetMapping("/controls")
    @Can({"lab.work", "lab.verify"})
    List<Row> controls() {
        return lab.controls();
    }

    @PostMapping("/controls")
    @Can("lab.work")
    long control(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LabService.ControlForm f) {
        return idempotency.run("H_CONTROL", key, f, Long.class, () -> lab.control(f));
    }
}
