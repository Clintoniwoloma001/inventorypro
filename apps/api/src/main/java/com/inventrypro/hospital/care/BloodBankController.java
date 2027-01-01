package com.inventrypro.hospital.care;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The blood bank. */
@RestController
@RequestMapping("/api/hospital/blood")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class BloodBankController {
    private final BloodBankService blood;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    record Out(@NotBlank @Size(max = 160) String receivedBy) {}

    record Back(boolean usable, @NotBlank @Size(min = 3, max = 500) String reason) {}

    @GetMapping("/units")
    @Can("blood.view")
    Map<String, Object> stock(@RequestParam(required = false) String status) {
        return blood.stock(status);
    }

    @GetMapping("/units/{id}")
    @Can("blood.view")
    Row unit(@PathVariable long id) {
        return blood.unitDetails(id);
    }

    @PostMapping("/units")
    @Can("blood.manage")
    long receive(@Valid @RequestBody BloodBankService.UnitForm f) {
        return blood.receive(f);
    }

    @PostMapping("/units/{id}/tests")
    @Can("blood.manage")
    void screen(@PathVariable long id, @Valid @RequestBody BloodBankService.ScreenForm f) {
        blood.screen(id, f);
    }

    @PostMapping("/units/{id}/discard")
    @Can("blood.manage")
    void discard(@PathVariable long id, @Valid @RequestBody Reason r) {
        blood.discard(id, r.reason());
    }

    @GetMapping("/requests")
    @Can("blood.view")
    List<Row> requests(@RequestParam(required = false) String status, @RequestParam(required = false) Long patientId) {
        return blood.requests(status, patientId);
    }

    @PostMapping("/requests")
    @Can("clinical.prescribe")
    DocRef ask(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody BloodBankService.RequestForm f) {
        return idempotency.run("H_BLOOD", key, f, DocRef.class, () -> blood.ask(f));
    }

    @PostMapping("/requests/{id}/match")
    @Can("blood.manage")
    long match(@PathVariable long id, @Valid @RequestBody BloodBankService.MatchForm f) {
        return blood.match(id, f);
    }

    @PostMapping("/requests/{id}/close")
    @Can("blood.view")
    void close(@PathVariable long id, @Valid @RequestBody Reason r) {
        blood.close(id, r.reason());
    }

    @PostMapping("/issues/{id}/hand-over")
    @Can("blood.manage")
    void handOver(@PathVariable long id, @Valid @RequestBody Out o) {
        blood.handOver(id, o.receivedBy());
    }

    @PostMapping("/issues/{id}/take-back")
    @Can("blood.manage")
    void takeBack(@PathVariable long id, @Valid @RequestBody Back b) {
        blood.takeBack(id, b.usable(), b.reason());
    }

    @PostMapping("/issues/{id}/start")
    @Can({"clinical.nursing", "clinical.consult"})
    void start(@PathVariable long id, @Valid @RequestBody BloodBankService.GiveForm f) {
        blood.start(id, f);
    }

    @PostMapping("/issues/{id}/end")
    @Can({"clinical.nursing", "clinical.consult"})
    void end(@PathVariable long id, @Valid @RequestBody BloodBankService.EndForm f) {
        blood.end(id, f);
    }
}
