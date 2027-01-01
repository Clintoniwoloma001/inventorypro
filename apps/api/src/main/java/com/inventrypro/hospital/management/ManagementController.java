package com.inventrypro.hospital.management;

import com.inventrypro.billing.Feature;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The owner's and administrators' dashboard. */
@RestController
@RequestMapping("/api/hospital/management")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_REPORTS)
public class ManagementController {
    private final ManagementService management;

    @GetMapping("/overview")
    @Can("management.view")
    Map<String, Object> overview(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long doctorId, @RequestParam(required = false) Long patientId, @RequestParam(required = false) String caseType) {
        return management.overview(new ManagementService.Filter(from, to, branchId, departmentId, doctorId, patientId, caseType));
    }

    @GetMapping("/options")
    @Can("management.view")
    Map<String, Object> options() {
        return management.options();
    }

    @GetMapping("/measures/{key}")
    @Can("management.view")
    Map<String, Object> detail(@PathVariable String key, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long doctorId, @RequestParam(required = false) Long patientId, @RequestParam(required = false) String caseType, @RequestParam(required = false) String by, @RequestParam(required = false) String only, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return management.detail(key, new ManagementService.Filter(from, to, branchId, departmentId, doctorId, patientId, caseType), by, only, page, size);
    }
}
