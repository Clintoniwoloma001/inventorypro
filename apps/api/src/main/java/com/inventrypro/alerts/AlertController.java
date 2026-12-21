package com.inventrypro.alerts;

import com.inventrypro.common.Row;
import com.inventrypro.security.TenantUser;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Live alerts for the bell and the dashboard. What each user sees depends on their permissions. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AlertController {
    private final AlertService alerts;

    @GetMapping("/alerts")
    @TenantUser
    List<Row> alerts() {
        return alerts.live();
    }

    @GetMapping("/dashboard")
    @TenantUser
    Map<String, Object> dashboard() {
        return alerts.dashboard();
    }
}
