package com.inventrypro.jobs;

import com.inventrypro.alerts.AlertService;
import com.inventrypro.notification.PushService;
import com.inventrypro.billing.SubscriptionService;
import com.inventrypro.common.Clock;
import com.inventrypro.common.JobLock;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.whatsapp.WhatsAppService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Background work. Each job holds a PostgreSQL advisory lock, so running several API instances is safe. */
@Component
@ConditionalOnProperty(name = "app.jobs-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class ScheduledJobs {
    private final JobLock lock;
    private final SubscriptionService subscriptions;
    private final EmailOutbox outbox;
    private final NamedParameterJdbcTemplate jdbc;
    private final AlertService alerts;
    private final PushService pushes;
    private final WhatsAppService whatsapp;

    /** Trials ending, renewals, grace periods and expiry. Lifetime subscriptions are skipped. */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${app.jobs.subscription-interval:PT15M}")
    public void subscriptions() {
        lock.run("subscriptions", () -> {
            Instant now = Clock.now();
            List<Long> tenants = jdbc.queryForList("""
                    SELECT s.tenant_id FROM subscriptions s JOIN tenants t ON t.id = s.tenant_id
                     WHERE t.status = 'ACTIVE' AND s.billing_cycle <> 'LIFETIME' AND s.status IN ('TRIALING','ACTIVE','PAST_DUE')""", Map.of(), Long.class);
            for (Long t : tenants) {
                try {
                    TenantContext.runAs(t, () -> subscriptions.advance(now));
                } catch (RuntimeException e) {
                    log.error("Subscription job failed for tenant {}", t, e);
                }
            }
        });
    }

    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT30M")
    public void stalePayments() {
        lock.run("stale-payments", subscriptions::reconcileStalePayments);
    }

    /** Rings devices for new notifications, and again for alarms nobody has acknowledged yet. */
    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "${app.jobs.push-interval:PT3S}")
    public void push() {
        lock.run("web-push", pushes::sendDue);
    }

    /** Low and out-of-stock digests, overdue invoices, bills falling due, late deliveries and expiring batches. Each is sent once. */
    @Scheduled(initialDelayString = "PT3M", fixedDelayString = "${app.jobs.alert-interval:PT1H}")
    public void alerts() {
        lock.run("business-alerts", () -> {
            List<Long> tenants = jdbc.queryForList("""
                    SELECT s.tenant_id FROM subscriptions s JOIN tenants t ON t.id = s.tenant_id
                     WHERE t.status = 'ACTIVE' AND s.status IN ('TRIALING','ACTIVE','PAST_DUE')""", Map.of(), Long.class);
            for (Long t : tenants) {
                try {
                    TenantContext.runAs(t, alerts::scan);
                } catch (RuntimeException e) {
                    log.error("Alert scan failed for tenant {}", t, e);
                }
            }
            log.info("Business alert scan finished for {} tenant(s)", tenants.size());
        });
    }

    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "${app.jobs.email-interval:PT30S}")
    public void email() {
        lock.run("email-outbox", outbox::sendDue);
    }

    /** Bulk WhatsApp messages keep going while nobody has the screen open, each spaced by the business's delay. */
    @Scheduled(initialDelayString = "PT30S", fixedDelayString = "${app.jobs.whatsapp-interval:PT5S}")
    public void whatsapp() {
        lock.run("whatsapp-bulk", () -> {
            List<Map<String, Object>> due = jdbc.queryForList(WhatsAppService.DUE_CAMPAIGNS, Map.of("now", java.time.LocalDateTime.ofInstant(Clock.now(), java.time.ZoneOffset.UTC)));
            for (Map<String, Object> c : due) {
                long tenant = ((Number) c.get("tenant_id")).longValue(), id = ((Number) c.get("id")).longValue();
                try {
                    TenantContext.runAs(tenant, () -> whatsapp.sendNext(id));
                } catch (RuntimeException e) {
                    log.error("WhatsApp bulk send failed for campaign {} of tenant {}", id, tenant, e);
                }
            }
        });
    }
}
