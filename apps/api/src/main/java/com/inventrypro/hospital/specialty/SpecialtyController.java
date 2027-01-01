package com.inventrypro.hospital.specialty;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

/** Maternity and gynaecology, and fertility care. */
@RestController
@RequestMapping("/api/hospital")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class SpecialtyController {
    private static final String KEY = "Idempotency-Key";

    private final MaternityService maternity;
    private final FertilityService fertility;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    record Name(@NotBlank @Size(max = 160) String fullName) {}

    @GetMapping("/specialty/forms")
    @Can({"maternity.care", "fertility.care", "fertility.lab"})
    List<RecordForms.Form> forms() {
        return RecordForms.ALL;
    }

    // ------------------------------------------------------------------ maternity and gynaecology

    @GetMapping("/maternity")
    @Can("maternity.care")
    List<Row> pregnancies(@RequestParam(required = false) String show, @RequestParam(required = false) String q) {
        return maternity.pregnancies(show, q);
    }

    @GetMapping("/maternity/figures")
    @Can({"maternity.care", "clinical.analytics"})
    Map<String, Object> maternityFigures(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return maternity.figures(from, to);
    }

    @PostMapping("/maternity")
    @Can("maternity.care")
    DocRef book(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody MaternityService.PregnancyForm f) {
        return idempotency.run("H_PREGNANCY", key, f, DocRef.class, () -> maternity.book(f));
    }

    @GetMapping("/maternity/{id}")
    @Can("maternity.care")
    Row pregnancy(@PathVariable long id) {
        return maternity.open(id);
    }

    @PutMapping("/maternity/{id}")
    @Can("maternity.care")
    void change(@PathVariable long id, @Valid @RequestBody MaternityService.PregnancyForm f) {
        maternity.change(id, f);
    }

    @PostMapping("/maternity/{id}/entries")
    @Can("maternity.care")
    long maternityEntry(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody Entries.EntryForm f) {
        return idempotency.run("H_MATERNITY_" + id, key, f, Long.class, () -> maternity.add(id, f));
    }

    @PostMapping("/maternity/{id}/birth")
    @Can("maternity.care")
    long birth(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody MaternityService.BirthForm f) {
        return idempotency.run("H_BIRTH_" + id, key, f, Long.class, () -> maternity.birth(id, f));
    }

    @PostMapping("/maternity/{id}/end")
    @Can("maternity.care")
    void endPregnancy(@PathVariable long id, @Valid @RequestBody MaternityService.EndForm f) {
        maternity.end(id, f);
    }

    @PostMapping("/maternity/babies/{id}/register")
    @Can("maternity.care")
    Row registerBaby(@PathVariable long id, @Valid @RequestBody Name n) {
        return maternity.register(id, n.fullName());
    }

    @PostMapping("/maternity/entries/{id}/void")
    @Can("maternity.care")
    void strike(@PathVariable long id, @Valid @RequestBody Reason r) {
        maternity.strike(id, r.reason());
    }

    @GetMapping("/gynaecology/returning")
    @Can("maternity.care")
    List<Row> returning(@RequestParam(defaultValue = "30") int days) {
        return maternity.returning(days);
    }

    @GetMapping("/gynaecology/patients/{id}")
    @Can("maternity.care")
    Map<String, Object> gynaePatient(@PathVariable long id) {
        return maternity.patient(id);
    }

    @PostMapping("/gynaecology/patients/{id}/entries")
    @Can("maternity.care")
    long gynaeEntry(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody Entries.EntryForm f) {
        return idempotency.run("H_GYNAE_" + id, key, f, Long.class, () -> maternity.gynae(id, f));
    }

    // ------------------------------------------------------------------ fertility

    @GetMapping("/fertility")
    @Can({"fertility.care", "fertility.lab"})
    List<Row> files(@RequestParam(required = false) String show, @RequestParam(required = false) String q) {
        return fertility.files(show, q);
    }

    @GetMapping("/fertility/figures")
    @Can({"fertility.care", "fertility.lab", "clinical.analytics"})
    Map<String, Object> fertilityFigures(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return fertility.figures(from, to);
    }

    @GetMapping("/fertility/store")
    @Can({"fertility.care", "fertility.lab"})
    List<Row> store() {
        return fertility.store();
    }

    @GetMapping("/fertility/patients/{id}")
    @Can("fertility.care")
    List<Row> filesOf(@PathVariable long id) {
        return fertility.patient(id);
    }

    @PostMapping("/fertility")
    @Can("fertility.care")
    DocRef openFile(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody FertilityService.FileForm f) {
        return idempotency.run("H_FERTILITY", key, f, DocRef.class, () -> fertility.create(f));
    }

    @GetMapping("/fertility/{id}")
    @Can({"fertility.care", "fertility.lab"})
    Row file(@PathVariable long id) {
        return fertility.open(id);
    }

    @PutMapping("/fertility/{id}")
    @Can("fertility.care")
    void changeFile(@PathVariable long id, @Valid @RequestBody FertilityService.FileForm f) {
        fertility.change(id, f);
    }

    @PostMapping("/fertility/{id}/close")
    @Can("fertility.care")
    void closeFile(@PathVariable long id, @Valid @RequestBody Reason r) {
        fertility.close(id, r.reason());
    }

    @PostMapping("/fertility/{id}/cycles")
    @Can("fertility.care")
    long start(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody FertilityService.CycleForm f) {
        return idempotency.run("H_CYCLE_" + id, key, f, Long.class, () -> fertility.start(id, f));
    }

    @PostMapping("/fertility/{id}/tests")
    @Can({"fertility.care", "fertility.lab"})
    long test(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @RequestParam(defaultValue = "false") boolean partner, @Valid @RequestBody Entries.EntryForm f) {
        return idempotency.run("H_FTEST_" + id, key, f, Long.class, () -> fertility.test(id, f, partner));
    }

    @PostMapping("/fertility/{id}/frozen")
    @Can("fertility.lab")
    long freeze(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody FertilityService.FreezeForm f) {
        return idempotency.run("H_FREEZE_" + id, key, f, Long.class, () -> fertility.freeze(id, f));
    }

    @PostMapping("/fertility/cycles/{id}/consent")
    @Can("fertility.care")
    void consent(@PathVariable long id, @Valid @RequestBody FertilityService.ConsentForm f) {
        fertility.consent(id, f);
    }

    @PostMapping("/fertility/cycles/{id}/entries")
    @Can({"fertility.care", "fertility.lab"})
    long cycleEntry(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody Entries.EntryForm f) {
        return idempotency.run("H_CYCLE_ENTRY_" + id, key, f, Long.class, () -> fertility.add(id, f));
    }

    @PostMapping("/fertility/cycles/{id}/transfer")
    @Can({"fertility.care", "fertility.lab"})
    long transfer(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody FertilityService.TransferForm f) {
        return idempotency.run("H_TRANSFER_" + id, key, f, Long.class, () -> fertility.transfer(id, f));
    }

    @PostMapping("/fertility/cycles/{id}/embryos")
    @Can("fertility.lab")
    int embryos(@RequestHeader(value = KEY, required = false) String key, @PathVariable long id, @Valid @RequestBody FertilityService.EmbryosForm f) {
        return idempotency.run("H_EMBRYOS_" + id, key, f, Integer.class, () -> fertility.embryos(id, f));
    }

    @PostMapping("/fertility/cycles/{id}/close")
    @Can("fertility.care")
    void finish(@PathVariable long id, @Valid @RequestBody FertilityService.CloseForm f) {
        fertility.finish(id, f);
    }

    @PostMapping("/fertility/embryos/{id}")
    @Can("fertility.lab")
    void embryo(@PathVariable long id, @Valid @RequestBody FertilityService.EmbryoForm f) {
        fertility.embryo(id, f);
    }

    @PostMapping("/fertility/frozen/{id}/out")
    @Can("fertility.lab")
    void takeOut(@PathVariable long id, @Valid @RequestBody FertilityService.LeaveForm f) {
        fertility.takeOut(id, f);
    }

    @PostMapping("/fertility/entries/{id}/void")
    @Can({"fertility.care", "fertility.lab"})
    void strikeFertility(@PathVariable long id, @Valid @RequestBody Reason r) {
        fertility.strike(id, r.reason());
    }
}
