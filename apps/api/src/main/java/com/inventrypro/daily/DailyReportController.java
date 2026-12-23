package com.inventrypro.daily;

import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/daily-report")
@RequiredArgsConstructor
public class DailyReportController {
    private final DailyReportService reports;

    record Send(LocalDate date, boolean onlyMe) {}

    @GetMapping
    @Can("audit.view")
    Map<String, Object> view(@RequestParam(required = false) LocalDate date) {
        return reports.view(date);
    }

    @PostMapping("/send")
    @Can("audit.view")
    Map<String, Object> send(@Valid @RequestBody Send s) {
        return reports.send(s.date(), s.onlyMe());
    }

    @PutMapping("/schedule")
    @Can("org.manage")
    DailyReportService.Schedule save(@RequestBody DailyReportService.Schedule s) {
        return reports.save(s.enabled(), s.sendHour());
    }
}
