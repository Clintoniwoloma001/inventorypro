package com.inventrypro.notification;

import com.inventrypro.common.Row;
import com.inventrypro.security.AllowInactiveSubscription;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Devices that ring for notifications (Web Push), and acknowledging an alarm from the notification on the device. */
@RestController
@RequiredArgsConstructor
@AllowInactiveSubscription
public class PushController {
    private final PushService push;

    record Keys(@NotBlank @Size(max = 128) String p256dh, @NotBlank @Size(max = 64) String auth) {}

    record Subscription(@NotBlank @Size(max = 1024) String endpoint, @NotNull @Valid Keys keys, @Size(max = 120) String deviceLabel) {}

    record Endpoint(@NotBlank @Size(max = 1024) String endpoint) {}

    record Ack(@NotBlank @Size(max = 300) String token) {}

    record Renewal(@NotBlank @Size(max = 1024) String oldEndpoint, @NotBlank @Size(max = 1024) String endpoint, @NotNull @Valid Keys keys) {}

    @GetMapping("/api/notifications/push/key")
    @TenantUser
    Map<String, Object> key() {
        return push.config();
    }

    @PostMapping("/api/notifications/push/subscriptions")
    @TenantUser
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void subscribe(@Valid @RequestBody Subscription s) {
        push.subscribe(s.endpoint(), s.keys().p256dh(), s.keys().auth(), s.deviceLabel());
    }

    @PostMapping("/api/notifications/push/unsubscribe")
    @TenantUser
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unsubscribe(@Valid @RequestBody Endpoint e) {
        push.unsubscribe(e.endpoint());
    }

    @GetMapping("/api/notifications/push/devices")
    @TenantUser
    List<Row> devices() {
        return push.devices();
    }

    @DeleteMapping("/api/notifications/push/devices/{id}")
    @TenantUser
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable long id) {
        push.removeDevice(id);
    }

    @PostMapping("/api/notifications/push/test")
    @TenantUser
    Map<String, Object> test() {
        return push.test();
    }

    /** Called by the service worker when someone taps an alarm or its Acknowledge button. The signed token is the credential. */
    @PostMapping("/api/public/push/ack")
    @PublicEndpoint
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void ack(@Valid @RequestBody Ack a) {
        push.acknowledge(a.token());
    }

    @PostMapping("/api/public/push/renew")
    @PublicEndpoint
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void renew(@Valid @RequestBody Renewal r) {
        push.renew(r.oldEndpoint(), r.endpoint(), r.keys().p256dh(), r.keys().auth());
    }
}
