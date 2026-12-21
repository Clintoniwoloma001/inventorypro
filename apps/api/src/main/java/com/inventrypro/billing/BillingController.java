package com.inventrypro.billing;

import com.inventrypro.common.Row;
import com.inventrypro.security.AllowInactiveSubscription;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/billing")
@RequiredArgsConstructor
@Can("billing.manage")
@AllowInactiveSubscription
public class BillingController {
    private final SubscriptionService service;

    record PlanChoice(@NotNull Long planId, @NotNull BillingCycle cycle) {}
    record Reason(@Size(max = 400) String reason) {}
    record Toggle(boolean enabled) {}

    @GetMapping
    Map<String, Object> overview() {
        return service.overview();
    }

    @PostMapping("/checkout")
    SubscriptionService.CheckoutResult checkout(@Valid @RequestBody PlanChoice c) {
        return service.checkout(c.planId(), c.cycle());
    }

    @PostMapping("/invoices/{id}/pay")
    SubscriptionService.CheckoutResult pay(@PathVariable long id) {
        return service.pay(id);
    }

    @PostMapping("/payments/{reference}/confirm")
    Row confirm(@PathVariable String reference) {
        return service.confirm(reference);
    }

    @PostMapping("/downgrade")
    void downgrade(@Valid @RequestBody PlanChoice c) {
        service.scheduleDowngrade(c.planId(), c.cycle());
    }

    @PostMapping("/cancel")
    void cancel(@Valid @RequestBody Reason r) {
        service.setCancelAtPeriodEnd(true, r.reason());
    }

    @PostMapping("/resume")
    void resume() {
        service.setCancelAtPeriodEnd(false, null);
    }

    @PutMapping("/auto-renew")
    void autoRenew(@RequestBody Toggle t) {
        service.setAutoRenew(t.enabled());
    }

    @DeleteMapping("/card")
    void forgetCard() {
        service.forgetCard();
    }
}
