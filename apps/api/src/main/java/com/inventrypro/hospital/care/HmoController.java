package com.inventrypro.hospital.care;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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

/** HMOs, agreed prices, cover and claims. */
@RestController
@RequestMapping("/api/hospital/hmo")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_BILLING)
public class HmoController {
    private final HmoService hmo;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    record Sent(@NotNull LocalDate on) {}

    @GetMapping("")
    @Can("hmo.view")
    List<Row> list() {
        return hmo.list();
    }

    @PostMapping("")
    @Can("hmo.manage")
    long add(@Valid @RequestBody HmoService.HmoForm f) {
        return hmo.save(null, f);
    }

    @PutMapping("/{id}")
    @Can("hmo.manage")
    long save(@PathVariable long id, @Valid @RequestBody HmoService.HmoForm f) {
        return hmo.save(id, f);
    }

    @GetMapping("/{id}/prices")
    @Can("hmo.view")
    Map<String, Object> prices(@PathVariable long id, @RequestParam(required = false) String q) {
        return hmo.tariffs(id, q);
    }

    @PutMapping("/{id}/prices")
    @Can("hmo.manage")
    void savePrices(@PathVariable long id, @Valid @RequestBody HmoService.TariffForm f) {
        hmo.tariffs(id, f);
    }

    @GetMapping("/covers")
    @Can("hmo.view")
    List<Row> covers(@RequestParam(required = false) Long patientId, @RequestParam(required = false) Long hmoId) {
        return hmo.covers(patientId, hmoId);
    }

    @PutMapping("/covers/{patientId}")
    @Can({"hmo.manage", "hospital.patients.manage"})
    void cover(@PathVariable long patientId, @Valid @RequestBody HmoService.CoverForm f) {
        hmo.cover(patientId, f);
    }

    @GetMapping("/claims")
    @Can("hmo.view")
    List<Row> claims(@RequestParam(required = false) Long hmoId, @RequestParam(required = false) String status) {
        return hmo.claims(hmoId, status);
    }

    @GetMapping("/claims/{id}")
    @Can("hmo.view")
    Row claim(@PathVariable long id) {
        return hmo.claim(id);
    }

    @PostMapping("/claims")
    @Can("hmo.manage")
    DocRef make(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody HmoService.ClaimForm f) {
        return idempotency.run("H_CLAIM", key, f, DocRef.class, () -> hmo.make(f));
    }

    @PostMapping("/claims/{id}/sent")
    @Can("hmo.manage")
    void sent(@PathVariable long id, @Valid @RequestBody Sent s) {
        hmo.sent(id, s.on());
    }

    @PostMapping("/claims/{id}/settle")
    @Can("hmo.manage")
    void settle(@PathVariable long id, @Valid @RequestBody HmoService.SettleForm f) {
        hmo.settle(id, f);
    }

    @PostMapping("/claims/{id}/cancel")
    @Can("hmo.manage")
    void cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        hmo.cancel(id, r.reason());
    }
}
