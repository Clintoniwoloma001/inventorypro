package com.inventrypro.notification;

import com.inventrypro.common.Row;
import com.inventrypro.security.AllowInactiveSubscription;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
@TenantUser
@AllowInactiveSubscription
public class NotificationController {
    private final NotificationService service;

    /** {@code push}: ring on the person's devices. Omitted means "same as in app". */
    record Preference(@NotNull NotificationEvent eventType, boolean inApp, boolean email, Boolean push) {}

    @GetMapping
    Map<String, Object> inbox(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.inbox(page, size);
    }

    @PostMapping("/{id}/read")
    void read(@PathVariable Long id) {
        service.markRead(id);
    }

    @PostMapping("/read-all")
    void readAll() {
        service.markRead(null);
    }

    @GetMapping("/preferences")
    List<Row> preferences() {
        return service.preferences();
    }

    @PutMapping("/preferences")
    void save(@Valid @RequestBody Preference p) {
        service.savePreference(p.eventType(), p.inApp(), p.email(), p.push());
    }
}
