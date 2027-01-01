package com.inventrypro.hospital.clinical;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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

/** Ward handover, each role's first page, and management's figures. */
@RestController
@RequestMapping("/api/hospital/clinical")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class CareController {
    private final HandoverService handovers;
    private final InsightService insights;
    private final Idempotency idempotency;

    record Note(@Size(max = 1000) String note) {}

    @GetMapping("/rules")
    @Can("clinical.settings")
    Row rules() {
        return insights.rules();
    }

    @PutMapping("/rules")
    @Can("clinical.settings")
    Row saveRules(@Valid @RequestBody InsightService.RulesForm f) {
        return insights.rules(f);
    }

    /** Names only, for choosing a doctor, a nurse or a colleague. {@code can} keeps those whose role has that permission. */
    @GetMapping("/people")
    @Can({"clinical.queue", "clinical.theatre", "clinical.nursing", "hospital.dispensing.create", "clinical.settings", "accountability.review", "accountability.override", "accountability.settings"})
    List<Row> people(@RequestParam(required = false) @Pattern(regexp = "[a-z._]{3,40}") String can) {
        return insights.people(can);
    }

    @GetMapping("/home")
    @TenantUser
    Map<String, Object> home() {
        return insights.home();
    }

    @GetMapping("/analytics")
    @Can("clinical.analytics")
    Map<String, Object> analytics(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String step) {
        return insights.analytics(from, to, step);
    }

    @GetMapping("/quality")
    @Can("clinical.analytics")
    List<Map<String, Object>> quality() {
        return insights.quality();
    }

    @GetMapping("/handovers")
    @Can("clinical.nursing")
    List<Row> handovers(@RequestParam(required = false) Long wardId) {
        return handovers.list(wardId);
    }

    @GetMapping("/handovers/prepare")
    @Can("clinical.nursing")
    Map<String, Object> prepare(@RequestParam long wardId) {
        return handovers.prepare(wardId);
    }

    @PostMapping("/handovers")
    @Can("clinical.nursing")
    DocRef submit(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody HandoverService.HandoverForm f) {
        return idempotency.run("H_HANDOVER", key, f, DocRef.class, () -> handovers.submit(f));
    }

    @PostMapping("/handovers/{id}/acknowledge")
    @Can("clinical.nursing")
    void acknowledge(@PathVariable long id, @Valid @RequestBody Note n) {
        handovers.acknowledge(id, n.note());
    }
}
