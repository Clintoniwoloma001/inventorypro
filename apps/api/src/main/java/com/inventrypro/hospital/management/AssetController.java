package com.inventrypro.hospital.management;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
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

/** The asset register. */
@RestController
@RequestMapping("/api/hospital/assets")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_ASSETS)
public class AssetController {
    private final AssetService assets;
    private final Idempotency idempotency;

    record Month(@NotNull LocalDate month) {}

    @GetMapping
    @Can("assets.view")
    Map<String, Object> list(@RequestParam(required = false) String q, @RequestParam(required = false) String category, @RequestParam(required = false) String status, @RequestParam(required = false) Long departmentId, @RequestParam(defaultValue = "false") boolean serviceDue) {
        return assets.list(q, category, status, departmentId, serviceDue);
    }

    @GetMapping("/{id}")
    @Can("assets.view")
    Row get(@PathVariable long id) {
        return assets.get(id);
    }

    @PostMapping
    @Can("assets.manage")
    DocRef add(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody AssetService.AssetForm f) {
        return idempotency.run("H_ASSET", key, f, DocRef.class, () -> assets.add(f));
    }

    @PutMapping("/{id}")
    @Can("assets.manage")
    void edit(@PathVariable long id, @Valid @RequestBody AssetService.EditForm f) {
        assets.edit(id, f);
    }

    @PostMapping("/{id}/move")
    @Can("assets.manage")
    void move(@PathVariable long id, @Valid @RequestBody AssetService.MoveForm f) {
        assets.move(id, f);
    }

    @PostMapping("/{id}/service")
    @Can("assets.manage")
    void service(@PathVariable long id, @Valid @RequestBody AssetService.ServiceForm f) {
        assets.service(id, f);
    }

    @PostMapping("/{id}/status")
    @Can("assets.manage")
    void status(@PathVariable long id, @Valid @RequestBody AssetService.StatusForm f) {
        assets.status(id, f);
    }

    @PostMapping("/{id}/dispose")
    @Can("assets.manage")
    void dispose(@PathVariable long id, @Valid @RequestBody AssetService.DisposeForm f) {
        assets.dispose(id, f);
    }

    @PostMapping("/depreciate")
    @Can("assets.manage")
    Map<String, Object> depreciate(@Valid @RequestBody Month m) {
        return assets.depreciate(m.month());
    }
}
