package com.inventrypro.hospital;

import com.inventrypro.billing.Feature;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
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

/** Lateness penalties. Supervisors can read them; only the owner and the administrator change anything, which the service checks. */
@RestController
@RequestMapping("/api/hospital/attendance/lateness")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_ATTENDANCE)
public class LatenessController {
    private final LatenessService lateness;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    @GetMapping("/rules")
    @Can("hospital.attendance.view")
    Map<String, Object> rules() {
        return lateness.rules();
    }

    @PostMapping("/rules")
    @Can("hospital.attendance.view")
    long set(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LatenessService.RuleForm f) {
        return idempotency.run("H_LATENESS_RULE", key, f, Long.class, () -> lateness.set(f));
    }

    @PostMapping("/rules/{id}/end")
    @Can("hospital.attendance.view")
    void end(@PathVariable long id) {
        lateness.end(id);
    }

    @GetMapping("/penalties")
    @Can("hospital.attendance.view")
    Map<String, Object> penalties(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) Long employeeId, @RequestParam(required = false) Long departmentId) {
        return lateness.penalties(from, to, employeeId, departmentId);
    }

    @PostMapping("/penalties/{id}/waive")
    @Can("hospital.attendance.view")
    void waive(@PathVariable long id, @Valid @RequestBody Reason r) {
        lateness.waive(id, r.reason());
    }

    @GetMapping("/mine")
    @Can("hospital.attendance.self")
    Map<String, Object> mine() {
        return lateness.mine();
    }
}
