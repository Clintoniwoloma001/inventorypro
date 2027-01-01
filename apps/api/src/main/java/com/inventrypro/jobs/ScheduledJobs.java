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
    private final com.inventrypro.whatsapp.GreetingService greetings;
    private final KeepAwake keepAwake;
    private final com.inventrypro.hospital.AttendanceService attendance;
    private final com.inventrypro.hospital.ApprovalService approvals;
    private final com.inventrypro.hospital.RefillReminder refills;
    private final com.inventrypro.hospital.ReceiptService receipts;
    private final com.inventrypro.hospital.booking.BookingService bookings;
    private final com.inventrypro.hospital.accountability.AccountabilityService accountability;
    private final com.inventrypro.daily.DailyReportService daily;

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

    /** Closes attendance nobody clocked out of and escalates approvals that have waited too long. */
    @Scheduled(initialDelayString = "PT4M", fixedDelayString = "${app.jobs.hospital-interval:PT15M}")
    public void hospitals() {
        lock.run("hospitals", () -> {
            for (Long t : jdbc.queryForList("SELECT id FROM tenants WHERE status = 'ACTIVE' AND product = 'HOSPITAL'", Map.of(), Long.class)) {
                try {
                    TenantContext.runAs(t, () -> {
                        attendance.closeMissing();
                        approvals.escalateDue();
                        refills.send();
                        receipts.remind();
                        bookings.remind();
                        accountability.remind();
                    });
                } catch (RuntimeException e) {
                    log.error("Hospital job failed for tenant {}", t, e);
                }
            }
        });
    }

    /** The daily report, once a day at each organisation's own hour. */
    @Scheduled(initialDelayString = "PT40S", fixedDelayString = "${app.jobs.daily-report-interval:PT5M}")
    public void dailyReports() {
        lock.run("daily-reports", () -> {
            for (Long t : jdbc.queryForList("""
                    SELECT t.id FROM tenants t JOIN subscriptions s ON s.tenant_id = t.id LEFT JOIN daily_report_settings d ON d.tenant_id = t.id
                     WHERE t.status = 'ACTIVE' AND s.status IN ('TRIALING','ACTIVE','PAST_DUE') AND COALESCE(d.enabled, t.product = 'HOSPITAL')""", Map.of(), Long.class)) {
                try {
                    TenantContext.runAs(t, daily::sendIfDue);
                } catch (RuntimeException e) {
                    log.error("Daily report failed for tenant {}", t, e);
                }
            }
        });
    }

    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "${app.jobs.email-interval:PT30S}")
    public void email() {
        lock.run("email-outbox", outbox::sendDue);
    }

    /** Birthday wishes and seasonal greetings, once on their day. */
    @Scheduled(initialDelayString = "PT50S", fixedDelayString = "${app.jobs.greetings-interval:PT5M}")
    public void greetings() {
        lock.run("whatsapp-greetings", () -> {
            for (Long t : jdbc.queryForList(com.inventrypro.whatsapp.GreetingService.BUSINESSES, Map.of(), Long.class)) {
                try {
                    TenantContext.runAs(t, () -> greetings.sendDue(Clock.now()));
                } catch (RuntimeException e) {
                    log.error("WhatsApp greetings failed for tenant {}", t, e);
                }
            }
        });
    }

    /** Bulk WhatsApp messages keep going while nobody has the screen open, each spaced by the business's delay. */
    @Scheduled(initialDelayString = "PT30S", fixedDelayString = "${app.jobs.whatsapp-interval:PT5S}")
    public void whatsapp() {
        lock.run("whatsapp-bulk", () -> {
            List<Map<String, Object>> due = jdbc.queryForList(WhatsAppService.DUE_CAMPAIGNS, Map.of("now", java.time.LocalDateTime.ofInstant(Clock.now(), java.time.ZoneOffset.UTC)));
            if (!due.isEmpty()) keepAwake.ping();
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
