package com.inventrypro.hospital.care;

import com.inventrypro.billing.Feature;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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

/** Vaccines given and due. */
@RestController
@RequestMapping("/api/hospital/immunisation")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class ImmunisationController {
    private final ImmunisationService immunisation;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    @GetMapping("/schedule")
    @Can({"immunisation.give", "immunisation.manage"})
    List<Row> schedule(@RequestParam(defaultValue = "false") boolean all) {
        return immunisation.schedule(all);
    }

    @PostMapping("/schedule")
    @Can("immunisation.manage")
    long add(@Valid @RequestBody ImmunisationService.DoseForm f) {
        return immunisation.saveDose(null, f);
    }

    @PutMapping("/schedule/{id}")
    @Can("immunisation.manage")
    long save(@PathVariable long id, @Valid @RequestBody ImmunisationService.DoseForm f) {
        return immunisation.saveDose(id, f);
    }

    @GetMapping("/patients/{id}")
    @Can("immunisation.give")
    Map<String, Object> card(@PathVariable long id) {
        return immunisation.card(id);
    }

    @GetMapping("/due")
    @Can("immunisation.give")
    List<Row> due(@RequestParam(defaultValue = "14") int days) {
        return immunisation.due(days);
    }

    @PostMapping("")
    @Can("immunisation.give")
    long give(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ImmunisationService.GivenForm f) {
        return idempotency.run("H_IMMUNISE", key, f, Long.class, () -> immunisation.give(f));
    }

    @PostMapping("/{id}/void")
    @Can("immunisation.give")
    void strike(@PathVariable long id, @Valid @RequestBody Reason r) {
        immunisation.strike(id, r.reason());
    }
}
