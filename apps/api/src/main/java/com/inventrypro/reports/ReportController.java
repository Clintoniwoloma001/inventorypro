package com.inventrypro.reports;

import com.inventrypro.security.Can;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/** The owner's reports across branches, staff, products, payments, stock and activity. */
@RestController
@RequestMapping("/api/reports")
@RequiredArgsConstructor
public class ReportController {
    private final ReportService reports;

    @GetMapping("/overview")
    @Can({"reports.sales", "reports.inventory", "reports.procurement", "reports.accounting"})
    Map<String, Object> overview(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                 @RequestParam(required = false) Long branchId) {
        return reports.overview(from, to, branchId);
    }
}
