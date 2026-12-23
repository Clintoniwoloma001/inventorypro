package com.inventrypro.billing;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.PaymentGateway.Verification;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.platform.PlatformSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SecretBox;
import com.inventrypro.security.Tokens;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

/**
 * Subscription lifecycle. Access is granted only by {@link #settle}, which requires a successful, matching verification
 * obtained from the payment provider by the server. Browser redirects and webhook bodies only trigger that check.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy").withZone(ZoneOffset.UTC);
    private static final Set<String> PAID_STATES = Set.of("ACTIVE", "PAST_DUE");

    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PlanService plans;
    private final EntitlementService entitlements;
    private final PaymentGateways gateways;
    private final AppProperties props;
    private final PlatformSettings settings;
    private final AuditService audit;
    private final NotificationService notifications;
    private final SecretBox secrets;

    public record CheckoutResult(String reference, String authorizationUrl, boolean testMode) {}

    // ------------------------------------------------------------------ registration

    /** Called inside the provisioning transaction. */
    public void start(Row plan, BillingCycle cycle) {
        Instant now = Clock.now();
        if (PlanService.isLifetime(plan)) {
            long id = db.insert("subscriptions", map("plan_id", plan.lng("id"), "billing_cycle", BillingCycle.LIFETIME, "status", "ACTIVE",
                    "price_amount", Money.ZERO, "currency", plan.str("currency"), "current_period_start", now, "activated_at", now,
                    "auto_renew", false, "created_at", now, "updated_at", now));
            event(id, "LIFETIME_GRANTED", null, "ACTIVE", Money.ZERO, plan.str("name"));
            return;
        }
        if (!cycle.purchasable()) throw ApiException.badRequest("INVALID_CYCLE", "Choose monthly or annual billing.");
        int trial = plan.integer("trialDays");
        Instant trialEnd = trial > 0 ? now.plus(Duration.ofDays(trial)) : null;
        long id = db.insert("subscriptions", map("plan_id", plan.lng("id"), "billing_cycle", cycle,
                "status", trial > 0 ? "TRIALING" : "PENDING_PAYMENT", "price_amount", PlanService.price(plan, cycle), "currency", plan.str("currency"),
                "trial_ends_at", trialEnd, "current_period_start", trial > 0 ? now : null, "current_period_end", trialEnd,
                "created_at", now, "updated_at", now));
        event(id, trial > 0 ? "TRIAL_STARTED" : "REGISTERED", null, trial > 0 ? "TRIALING" : "PENDING_PAYMENT", Money.ZERO, plan.str("name"));
    }

    // ------------------------------------------------------------------ reads

    public Row current() {
        return db.require("Subscription", """
                SELECT s.*, p.code AS plan_code, p.name AS plan_name, pp.name AS pending_plan_name
                  FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id
                  LEFT JOIN subscription_plans pp ON pp.id = s.pending_plan_id WHERE s.tenant_id = :tenantId""", Map.of());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview() {
        Row s = current();
        s.put("hasSavedCard", s.get("cardAuthorization") != null);
        s.put("lifetime", isLifetime(s));
        s.remove("cardAuthorization");
        PaymentGateway gateway = gateways.active();
        return Map.of("subscription", s, "entitlements", entitlements.summary(),
                "gateway", Map.of("name", gateway.name(), "configured", gateway.configured(), "testMode", gateway.testMode()),
                "invoices", db.list("""
                        SELECT i.id, i.invoice_no, i.purpose, i.billing_cycle, i.subtotal, i.credit_amount, i.total, i.currency, i.status,
                               i.period_start, i.period_end, i.issued_at, i.due_at, i.paid_at, p.name AS plan_name
                          FROM subscription_invoices i JOIN subscription_plans p ON p.id = i.plan_id
                         WHERE i.tenant_id = :tenantId ORDER BY i.id DESC LIMIT 50"""),
                "payments", db.list("""
                        SELECT t.reference, t.provider, t.amount, t.currency, t.status, t.channel, t.failure_reason, t.created_at, t.verified_at, i.invoice_no
                          FROM payment_transactions t JOIN subscription_invoices i ON i.tenant_id = t.tenant_id AND i.id = t.invoice_id
                         WHERE t.tenant_id = :tenantId ORDER BY t.id DESC LIMIT 50"""));
    }

    // ------------------------------------------------------------------ checkout

    /** Buys the plan now: first payment, reactivation, renewal or prorated upgrade, depending on the current state. */
    public CheckoutResult checkout(long planId, BillingCycle cycle) {
        long invoiceId = tx.execute(s -> issueForPurchase(planId, cycle));
        return pay(invoiceId);
    }

    private static boolean isLifetime(Row sub) {
        return BillingCycle.LIFETIME.name().equals(sub.str("billingCycle"));
    }

    private static void requireNotLifetime(Row sub) {
        if (isLifetime(sub)) {
            throw ApiException.rule("LIFETIME_PLAN", "Your business is on a lifetime plan. There is nothing to pay or renew.");
        }
    }

    private static void requirePurchasable(BillingCycle cycle) {
        if (!cycle.purchasable()) throw ApiException.badRequest("INVALID_CYCLE", "Choose monthly or annual billing.");
    }

    private long issueForPurchase(long planId, BillingCycle cycle) {
        requirePurchasable(cycle);
        Row plan = plans.requireSellable(planId, product());
        Row sub = lock();
        requireNotLifetime(sub);
        requireFits(plan);
        BigDecimal price = PlanService.price(plan, cycle);
        String status = sub.str("status");
        Instant now = Clock.now();
        boolean sameDeal = sub.lng("planId") == planId && cycle.name().equals(sub.str("billingCycle"));

        if (!PAID_STATES.contains(status)) {
            boolean first = sub.get("activatedAt") == null;
            return issue(sub, first ? "NEW" : "REACTIVATION", plan, cycle, price, first ? PlanService.introCredit(plan, price) : Money.ZERO, now, cycle.advance(now), now);
        }
        if ("PAST_DUE".equals(status) || sameDeal) {
            Instant from = sub.instant("currentPeriodEnd");
            return issue(sub, "RENEWAL", plan, cycle, price, Money.ZERO, from, cycle.advance(from), from);
        }
        BigDecimal currentMonthly = BillingCycle.valueOf(sub.str("billingCycle")).monthlyEquivalent(sub.dec("priceAmount"));
        if (cycle.monthlyEquivalent(price).compareTo(currentMonthly) <= 0 && cycle != BillingCycle.ANNUAL) {
            throw ApiException.rule("USE_DOWNGRADE", "This plan costs less than your current one. Schedule the change for the end of your paid period.");
        }
        return issue(sub, "UPGRADE", plan, cycle, price, unusedCredit(sub, now).min(price), now, cycle.advance(now), now);
    }

    /** The unused part of the period already paid for, to the second. */
    private BigDecimal unusedCredit(Row sub, Instant now) {
        Instant start = sub.instant("currentPeriodStart");
        Instant end = sub.instant("currentPeriodEnd");
        long total = Duration.between(start, end).toSeconds();
        long left = Math.max(0, Duration.between(now, end).toSeconds());
        return total <= 0 ? Money.ZERO : sub.dec("priceAmount").multiply(BigDecimal.valueOf(Math.min(left, total)))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.DOWN);
    }

    private long issue(Row sub, String purpose, Row plan, BillingCycle cycle, BigDecimal price, BigDecimal credit, Instant from, Instant to, Instant due) {
        db.update("UPDATE subscription_invoices SET status = 'VOID' WHERE tenant_id = :tenantId AND status = 'OPEN'", Map.of());
        long n = jdbc.queryForObject("UPDATE platform_sequences SET next_value = next_value + 1 WHERE name = 'SUBSCRIPTION_INVOICE' RETURNING next_value - 1",
                Map.of(), Long.class);
        String no = "IP-%d-%06d".formatted(Clock.now().atZone(ZoneOffset.UTC).getYear(), n);
        return db.insert("subscription_invoices", map("subscription_id", sub.lng("id"), "invoice_no", no, "purpose", purpose, "plan_id", plan.lng("id"),
                "billing_cycle", cycle, "subtotal", price, "credit_amount", credit, "total", price.subtract(credit), "currency", plan.str("currency"),
                "status", "OPEN", "period_start", from, "period_end", to, "issued_at", Clock.now(), "due_at", due));
    }

    /** Starts a payment for an open invoice. The provider call happens outside any database transaction. */
    public CheckoutResult pay(long invoiceId) {
        Row inv = db.require("Invoice", "SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND id = :id", map("id", invoiceId));
        if (!"OPEN".equals(inv.str("status"))) throw ApiException.conflict("INVOICE_NOT_OPEN", "That invoice is no longer payable.");
        PaymentGateway gateway = gateways.active();
        boolean test = gateway.testMode();
        if (inv.dec("total").signum() == 0) {
            tx.executeWithoutResult(s -> applyPaidInvoice(lock(), inv, null, null));
            return new CheckoutResult(null, null, test);
        }
        if (!gateway.configured()) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "PAYMENTS_NOT_CONFIGURED",
                    "Online payment is not set up yet. Contact InventryPro support.", Map.of());
        }
        String reference = newTransaction(inv, "CUSTOMER", gateway, test);
        try {
            var checkout = gateway.initialize(reference, billingEmail(), inv.dec("total"), inv.str("currency"), props.webUrl() + "/app/billing/return", test);
            db.update("UPDATE payment_transactions SET authorization_url = :u, updated_at = :now WHERE tenant_id = :tenantId AND reference = :r",
                    map("u", checkout.authorizationUrl(), "now", Clock.now(), "r", reference));
            return new CheckoutResult(reference, checkout.authorizationUrl(), test);
        } catch (ApiException e) {
            close(reference, "FAILED", e.getMessage());
            throw e;
        }
    }

    private String newTransaction(Row invoice, String initiatedBy, PaymentGateway gateway, boolean test) {
        String reference = "IPRO-" + TenantContext.require() + "-" + Tokens.random().replaceAll("[^A-Za-z0-9]", "").substring(0, 20);
        tx.executeWithoutResult(s -> db.insert("payment_transactions", map("invoice_id", invoice.lng("id"), "provider", gateway.name(), "test_mode", test,
                "reference", reference, "amount", invoice.dec("total"), "currency", invoice.str("currency"), "status", "INITIATED",
                "initiated_by", initiatedBy, "created_at", Clock.now(), "updated_at", Clock.now())));
        return reference;
    }

    private String billingEmail() {
        return db.require("Business", "SELECT email FROM organisations WHERE tenant_id = :tenantId", Map.of()).str("email");
    }

    // ------------------------------------------------------------------ verification and settlement

    /** The signed-in customer returned from the provider. The reference must belong to their own tenant. */
    public Row confirm(String reference) {
        Row t = db.require("Payment", "SELECT provider, test_mode FROM payment_transactions WHERE tenant_id = :tenantId AND reference = :r", map("r", reference));
        settle(gateways.named(t.str("provider")).verify(reference, t.bool("testMode")));
        return db.require("Payment", "SELECT reference, status, amount, currency, failure_reason FROM payment_transactions WHERE tenant_id = :tenantId AND reference = :r",
                map("r", reference));
    }

    /** Entry point for webhooks, which have no signed-in tenant: the tenant is taken from our own record of the reference. */
    public boolean settleByReference(String reference) {
        List<Row> found = jdbc.query("SELECT tenant_id, provider, test_mode FROM payment_transactions WHERE reference = :r", Map.of("r", reference), SqlRows.MAPPER);
        if (found.isEmpty()) return false;
        Row t = found.getFirst();
        TenantContext.runAs(t.lng("tenantId"), () -> settle(gateways.named(t.str("provider")).verify(reference, t.bool("testMode"))));
        return true;
    }

    /** Idempotent: the transaction row is locked and a successful transaction is never applied twice. */
    public void settle(Verification v) {
        tx.executeWithoutResult(s -> {
            Row sub = lock();
            Row t = db.require("Payment", "SELECT * FROM payment_transactions WHERE tenant_id = :tenantId AND reference = :r FOR UPDATE", map("r", v.reference()));
            if (!Set.of("INITIATED", "ABANDONED", "FAILED").contains(t.str("status"))) return;
            switch (v.outcome()) {
                case PENDING -> {}
                case ABANDONED -> close(v.reference(), "ABANDONED", v.failureReason());
                case FAILED -> {
                    if ("FAILED".equals(t.str("status"))) return;
                    close(v.reference(), "FAILED", v.failureReason());
                    notifications.send(NotificationEvent.SUBSCRIPTION_PAYMENT_FAILED, "WARNING", "Your subscription payment did not go through",
                            "Payment " + v.reference() + " was declined" + (v.failureReason() == null ? "." : ": " + v.failureReason() + ".")
                                    + " Your plan has not changed. You can try again from Billing.", "/app/billing", "payfail-" + v.reference(), null);
                }
                case SUCCESS -> succeed(sub, t, v);
            }
        });
    }

    private void succeed(Row sub, Row t, Verification v) {
        if (!Money.eq(v.amount(), t.dec("amount")) || !t.str("currency").equals(v.currency())) {
            close(v.reference(), "MISMATCH", "Provider reported " + v.currency() + " " + v.amount());
            audit.platform("PAYMENT_MISMATCH", TenantContext.require(), "PAYMENT", v.reference(),
                    "Verified amount does not match invoice; subscription not activated", Map.of("expected", t.dec("amount"), "reported", v.amount()));
            return;
        }
        db.update("""
                UPDATE payment_transactions SET status = 'SUCCESS', gateway_transaction_id = :g, channel = :c, failure_reason = NULL,
                       verified_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND reference = :r""",
                map("g", v.gatewayTransactionId(), "c", v.channel(), "now", Clock.now(), "r", v.reference()));
        Row inv = db.require("Invoice", "SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", t.lng("invoiceId")));
        if ("PAID".equals(inv.str("status"))) {
            audit.platform("DUPLICATE_PAYMENT", TenantContext.require(), "PAYMENT", v.reference(),
                    "Invoice " + inv.str("invoiceNo") + " was already paid; refund " + t.str("currency") + " " + t.dec("amount"), null);
            return;
        }
        // The invoice was voided while the customer was paying (an administrator changed the plan or granted a lifetime plan).
        // The money is recorded, but it must not change the plan: staff refund it.
        if (!"OPEN".equals(inv.str("status")) || isLifetime(sub)) {
            audit.platform("PAYMENT_NEEDS_REFUND", TenantContext.require(), "PAYMENT", v.reference(),
                    "Payment received for invoice " + inv.str("invoiceNo") + " after it was " + (isLifetime(sub) ? "replaced by a lifetime plan" : "voided")
                            + "; plan unchanged; refund " + t.str("currency") + " " + t.dec("amount"),
                    Map.of("invoiceStatus", inv.str("status"), "amount", t.dec("amount")));
            notifications.send(NotificationEvent.PAYMENT_CONFIRMED, "INFO", "Payment received after your plan changed",
                    "We received " + t.str("currency") + " " + t.dec("amount") + " for invoice " + inv.str("invoiceNo")
                            + ", which no longer applies because your plan was changed. Your plan is unchanged and InventryPro will refund this payment.",
                    "/app/billing", "refund-" + v.reference(), null);
            return;
        }
        applyPaidInvoice(sub, inv, v, gateways.named(t.str("provider")).account(t.bool("testMode")));
    }

    private void applyPaidInvoice(Row sub, Row inv, Verification v, String account) {
        Instant now = Clock.now();
        BillingCycle cycle = BillingCycle.valueOf(inv.str("billingCycle"));
        String before = sub.str("status");
        boolean renewing = "RENEWAL".equals(inv.str("purpose")) && PAID_STATES.contains(before);
        Instant start = renewing ? sub.instant("currentPeriodEnd") : now;
        Instant trialEnd = sub.instant("trialEndsAt");
        // Paying during a trial keeps the remaining free days.
        Instant base = "TRIALING".equals(before) && trialEnd != null && trialEnd.isAfter(now) ? trialEnd : start;
        Instant end = cycle.advance(base);
        BigDecimal beforeMrr = PAID_STATES.contains(before) ? BillingCycle.valueOf(sub.str("billingCycle")).monthlyEquivalent(sub.dec("priceAmount")) : Money.ZERO;

        db.updateOne("UPDATE subscription_invoices SET status = 'PAID', paid_at = :now, period_start = :s, period_end = :e WHERE tenant_id = :tenantId AND id = :id AND status <> 'PAID'",
                map("now", now, "s", start, "e", end, "id", inv.lng("id")), "INVOICE_NOT_OPEN", "That invoice was already paid.");
        db.update("""
                UPDATE subscriptions SET status = 'ACTIVE', plan_id = :plan, billing_cycle = :cycle, price_amount = :price, currency = :cur,
                       current_period_start = :s, current_period_end = :e, grace_ends_at = NULL, trial_ends_at = NULL,
                       activated_at = COALESCE(activated_at, :now), cancel_at_period_end = FALSE, cancelled_at = NULL,
                       pending_plan_id = NULL, pending_cycle = NULL, last_renewal_try_at = NULL, updated_at = :now WHERE tenant_id = :tenantId""",
                map("plan", inv.lng("planId"), "cycle", cycle, "price", inv.dec("subtotal"), "cur", inv.str("currency"), "s", start, "e", end, "now", now));
        if (v != null && v.reusableAuthorization() != null) {
            db.update("UPDATE subscriptions SET card_authorization = :a, card_last4 = :l, card_brand = :b, card_account = :acc WHERE tenant_id = :tenantId",
                    map("a", secrets.seal(v.reusableAuthorization()), "l", v.cardLast4(), "b", v.cardBrand(), "acc", account));
        }
        String type = switch (inv.str("purpose")) {
            case "NEW" -> "ACTIVATED";
            case "REACTIVATION" -> "REACTIVATED";
            case "UPGRADE" -> "UPGRADED";
            default -> "RENEWED";
        };
        event(sub.lng("id"), type, before, "ACTIVE", cycle.monthlyEquivalent(inv.dec("subtotal")).subtract(beforeMrr), "Invoice " + inv.str("invoiceNo"));
        audit.record("SUBSCRIPTION_" + type, "SUBSCRIPTION", sub.lng("id"), "Subscription " + type.toLowerCase() + " until " + DAY.format(end));
        notifications.send(NotificationEvent.PAYMENT_CONFIRMED, "SUCCESS", "Payment received. Thank you.",
                "We confirmed " + inv.str("currency") + " " + inv.dec("total") + " for invoice " + inv.str("invoiceNo")
                        + ". Your subscription runs until " + DAY.format(end) + ".", "/app/billing", "paid-" + inv.str("invoiceNo"), null);
    }

    private void close(String reference, String status, String reason) {
        String r = reason != null && reason.length() > 500 ? reason.substring(0, 500) : reason;
        db.update("UPDATE payment_transactions SET status = :s, failure_reason = :f, updated_at = :now WHERE tenant_id = :tenantId AND reference = :r AND status <> 'SUCCESS'",
                map("s", status, "f", r, "now", Clock.now(), "r", reference));
    }

    // ------------------------------------------------------------------ plan changes and cancellation

    @Transactional
    public void scheduleDowngrade(long planId, BillingCycle cycle) {
        requirePurchasable(cycle);
        Row sub = lock();
        requireNotLifetime(sub);
        if (!PAID_STATES.contains(sub.str("status"))) throw ApiException.rule("NOT_ACTIVE", "Choose the plan at checkout instead; no paid period is running.");
        Row plan = plans.requireSellable(planId, product());
        requireFits(plan);
        db.update("UPDATE subscriptions SET pending_plan_id = :p, pending_cycle = :c, updated_at = :now WHERE tenant_id = :tenantId",
                map("p", planId, "c", cycle, "now", Clock.now()));
        db.update("UPDATE subscription_invoices SET status = 'VOID' WHERE tenant_id = :tenantId AND status = 'OPEN'", Map.of());
        event(sub.lng("id"), "DOWNGRADE_SCHEDULED", sub.str("status"), sub.str("status"), Money.ZERO, "To " + plan.str("name") + " " + cycle);
        audit.record("SUBSCRIPTION_CHANGE_SCHEDULED", "SUBSCRIPTION", sub.lng("id"),
                "Change to " + plan.str("name") + " on " + DAY.format(sub.instant("currentPeriodEnd")));
    }

    /** A plan cannot be taken while the business uses more than it allows. */
    private void requireFits(Row plan) {
        @SuppressWarnings("unchecked") Map<String, Object> limits = (Map<String, Object>) plan.get("limits");
        for (Limit l : Limit.values()) {
            long max = ((Number) limits.get(l.name())).longValue();
            long used = entitlements.used(l);
            if (max >= 0 && used > max) {
                throw ApiException.rule("PLAN_TOO_SMALL", plan.str("name") + " allows " + max + " " + l.noun + " but you use " + used
                        + ". Deactivate some first.", Map.of("limit", l.name(), "max", max, "used", used));
            }
        }
    }

    @Transactional
    public void setCancelAtPeriodEnd(boolean cancel, String reason) {
        Row sub = lock();
        requireNotLifetime(sub);
        if (!Set.of("ACTIVE", "PAST_DUE", "TRIALING").contains(sub.str("status"))) throw ApiException.rule("NOT_ACTIVE", "There is no running subscription to change.");
        db.update("UPDATE subscriptions SET cancel_at_period_end = :c, updated_at = :now WHERE tenant_id = :tenantId", map("c", cancel, "now", Clock.now()));
        event(sub.lng("id"), cancel ? "CANCELLATION_SCHEDULED" : "CANCELLATION_WITHDRAWN", sub.str("status"), sub.str("status"), Money.ZERO, reason);
        audit.record(cancel ? "SUBSCRIPTION_CANCEL" : "SUBSCRIPTION_RESUME", "SUBSCRIPTION", sub.lng("id"),
                cancel ? "Subscription will end on " + DAY.format(sub.instant("currentPeriodEnd")) : "Cancellation withdrawn");
    }

    @Transactional
    public void setAutoRenew(boolean on) {
        requireNotLifetime(lock());
        db.update("UPDATE subscriptions SET auto_renew = :a, updated_at = :now WHERE tenant_id = :tenantId", map("a", on, "now", Clock.now()));
        audit.record("SUBSCRIPTION_AUTO_RENEW", "SUBSCRIPTION", null, "Automatic card renewal " + (on ? "enabled" : "disabled"));
    }

    @Transactional
    public void forgetCard() {
        db.update("UPDATE subscriptions SET card_authorization = NULL, card_last4 = NULL, card_brand = NULL, card_account = NULL, updated_at = :now WHERE tenant_id = :tenantId", map("now", Clock.now()));
        audit.record("SUBSCRIPTION_CARD_REMOVED", "SUBSCRIPTION", null, "Saved card removed");
    }

    // ------------------------------------------------------------------ lifecycle (scheduled)

    /** Moves one tenant's subscription forward in time. Safe to run repeatedly. */
    public void advance(Instant now) {
        Row sub = current();
        Instant end = sub.instant("currentPeriodEnd");
        if (end == null || isLifetime(sub)) return;
        String status = sub.str("status");
        boolean cancelling = sub.bool("cancelAtPeriodEnd");

        if (Set.of("TRIALING", "ACTIVE").contains(status) && end.isAfter(now)) {
            if ("ACTIVE".equals(status) && !cancelling && !end.minus(Duration.ofDays(settings.integer("billing.renewal_notice_days", 7))).isAfter(now)) {
                tx.executeWithoutResult(s -> ensureRenewalInvoice(lock()));
            }
            remind(sub, end, now);
            return;
        }
        if ("TRIALING".equals(status)) {
            tx.executeWithoutResult(s -> transition("EXPIRED", "TRIAL_ENDED", null, "Your free trial has ended",
                    "Your records are safe and you can still view them. Choose a plan to keep recording sales and stock."));
        } else if ("ACTIVE".equals(status) && cancelling) {
            tx.executeWithoutResult(s -> transition("CANCELLED", "CANCELLED", null, "Your subscription has ended",
                    "You asked for it to end at the close of the paid period. Your records stay viewable and you can reactivate at any time."));
        } else if ("ACTIVE".equals(status)) {
            if (renewWithSavedCard(sub)) return;
            Instant grace = end.plus(Duration.ofDays(settings.integer("billing.grace_days", 7)));
            tx.executeWithoutResult(s -> {
                ensureRenewalInvoice(lock());
                transition("PAST_DUE", "PAYMENT_OVERDUE", grace, "Your subscription payment is overdue",
                        "Everything still works until " + DAY.format(grace) + ". Pay the open invoice to avoid losing the ability to record new transactions.");
            });
        } else if ("PAST_DUE".equals(status)) {
            Instant last = sub.instant("lastRenewalTryAt");
            if ((last == null || last.plus(Duration.ofHours(24)).isBefore(now)) && renewWithSavedCard(sub)) return;
            if (!sub.instant("graceEndsAt").isAfter(now)) {
                tx.executeWithoutResult(s -> transition("EXPIRED", "EXPIRED", null, "Your subscription has expired",
                        "Your records are safe and viewable. Renew to record new transactions."));
            }
        }
    }

    private void remind(Row sub, Instant end, Instant now) {
        long days = (long) Math.ceil(Duration.between(now, end).toMinutes() / 1440.0);
        for (String d : settings.get("billing.reminder_days", "7,3,1").split(",")) {
            if (!d.trim().equals(String.valueOf(days))) continue;
            boolean trial = "TRIALING".equals(sub.str("status"));
            boolean ending = trial || sub.bool("cancelAtPeriodEnd");
            String title = (trial ? "Your free trial ends " : ending ? "Your subscription ends " : "Your subscription renews ") + "in " + days + (days == 1 ? " day" : " days");
            String body = (trial ? "Choose a plan before " : ending ? "Access to record new transactions stops on " : "The next payment is due on ") + DAY.format(end) + ".";
            tx.executeWithoutResult(s -> notifications.send(ending ? NotificationEvent.SUBSCRIPTION_EXPIRY : NotificationEvent.SUBSCRIPTION_RENEWAL,
                    "INFO", title, body, "/app/billing", "renewal-" + end.getEpochSecond() + "-" + days, null));
        }
    }

    private Row ensureRenewalInvoice(Row sub) {
        var open = db.one("SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND status = 'OPEN' AND purpose = 'RENEWAL'", Map.of());
        if (open.isPresent()) return open.get();
        boolean changing = sub.get("pendingPlanId") != null;
        Row plan = plans.require(changing ? sub.lng("pendingPlanId") : sub.lng("planId"));
        BillingCycle cycle = BillingCycle.valueOf(changing ? sub.str("pendingCycle") : sub.str("billingCycle"));
        Instant from = sub.instant("currentPeriodEnd");
        long id = issue(sub, "RENEWAL", plan, cycle, PlanService.price(plan, cycle), Money.ZERO, from, cycle.advance(from), from);
        return db.require("Invoice", "SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    private boolean renewWithSavedCard(Row sub) {
        PaymentGateway gateway = gateways.active();
        boolean test = gateway.testMode();
        // A card saved under one provider account (say, Paystack test mode) cannot be charged under another.
        if (!sub.bool("autoRenew") || sub.get("cardAuthorization") == null || !gateway.configured()
                || !gateway.account(test).equals(sub.str("cardAccount"))) return false;
        Row inv = tx.execute(s -> {
            db.update("UPDATE subscriptions SET last_renewal_try_at = :now WHERE tenant_id = :tenantId", map("now", Clock.now()));
            return ensureRenewalInvoice(lock());
        });
        String reference = newTransaction(inv, "AUTO_RENEWAL", gateway, test);
        try {
            settle(gateway.chargeSavedCard(reference, billingEmail(), inv.dec("total"), inv.str("currency"), secrets.open(sub.str("cardAuthorization")), test));
        } catch (ApiException e) {
            // The charge may still have reached the provider; its webhook or the reconciliation job will settle it.
            log.warn("Automatic renewal {} is unresolved: {}", reference, e.getMessage());
        }
        return "ACTIVE".equals(current().str("status")) && current().instant("currentPeriodEnd").isAfter(Clock.now());
    }

    private void transition(String to, String eventType, Instant grace, String title, String body) {
        Row sub = lock();
        BigDecimal lost = !PAID_STATES.contains(to) && PAID_STATES.contains(sub.str("status"))
                ? BillingCycle.valueOf(sub.str("billingCycle")).monthlyEquivalent(sub.dec("priceAmount")).negate() : Money.ZERO;
        db.update("UPDATE subscriptions SET status = :s, grace_ends_at = :g, cancelled_at = CASE WHEN :s = 'CANCELLED' THEN :now ELSE cancelled_at END, updated_at = :now WHERE tenant_id = :tenantId",
                map("s", to, "g", grace, "now", Clock.now()));
        if (!"PAST_DUE".equals(to)) db.update("UPDATE subscription_invoices SET status = 'VOID' WHERE tenant_id = :tenantId AND status = 'OPEN'", Map.of());
        event(sub.lng("id"), eventType, sub.str("status"), to, lost, null);
        audit.record("SUBSCRIPTION_" + to, "SUBSCRIPTION", sub.lng("id"), title);
        notifications.send(NotificationEvent.SUBSCRIPTION_EXPIRY, "WARNING", title, body, "/app/billing",
                "state-" + to + "-" + sub.instant("currentPeriodEnd").getEpochSecond(), null);
    }

    /** The product this tenant uses; its subscription only ever moves between plans of that product. */
    private Product product() {
        return Product.valueOf(db.require("Account", "SELECT product FROM tenants WHERE id = :tenantId", Map.of()).str("product"));
    }

    private Row lock() {
        return db.require("Subscription", "SELECT * FROM subscriptions WHERE tenant_id = :tenantId FOR UPDATE", Map.of());
    }

    // ------------------------------------------------------------------ changes made by platform administrators

    /**
     * Puts the current tenant on a plan chosen by a platform administrator, with no payment. A lifetime plan takes effect
     * at once and for good. Moving to a recurring plan keeps any paid period that is running; with none running (for
     * example when leaving a lifetime plan) the business gets the configured grace days to pay the first invoice.
     */
    @Transactional
    public void assignByPlatform(long planId, BillingCycle cycle, String reason) {
        Row plan = plans.requireAssignable(planId);
        PlanService.requireProduct(plan, product());
        Row sub = lock();
        requireFits(plan);
        Instant now = Clock.now();
        String before = sub.str("status");
        BigDecimal beforeMrr = PAID_STATES.contains(before) ? BillingCycle.valueOf(sub.str("billingCycle")).monthlyEquivalent(sub.dec("priceAmount")) : Money.ZERO;
        db.update("UPDATE subscription_invoices SET status = 'VOID' WHERE tenant_id = :tenantId AND status = 'OPEN'", Map.of());
        if (PlanService.isLifetime(plan)) {
            db.update("""
                    UPDATE subscriptions SET plan_id = :plan, billing_cycle = 'LIFETIME', status = 'ACTIVE', price_amount = 0, currency = :cur,
                           current_period_start = :now, current_period_end = NULL, trial_ends_at = NULL, grace_ends_at = NULL,
                           activated_at = COALESCE(activated_at, :now), auto_renew = FALSE, cancel_at_period_end = FALSE, cancelled_at = NULL,
                           pending_plan_id = NULL, pending_cycle = NULL, last_renewal_try_at = NULL, updated_at = :now WHERE tenant_id = :tenantId""",
                    map("plan", planId, "cur", plan.str("currency"), "now", now));
            event(sub.lng("id"), "LIFETIME_GRANTED", before, "ACTIVE", beforeMrr.negate(), reason);
            audit.record("SUBSCRIPTION_LIFETIME", "SUBSCRIPTION", sub.lng("id"), "InventryPro moved this business to the " + plan.str("name") + " plan");
            notifications.send(NotificationEvent.PAYMENT_CONFIRMED, "SUCCESS", "You are on the " + plan.str("name") + " plan",
                    "No subscription payments are due for your business. Your plan does not expire.", "/app/billing", "lifetime-" + now.getEpochSecond(), null);
            return;
        }
        if (cycle == null || !cycle.purchasable()) throw ApiException.badRequest("INVALID_CYCLE", "Choose monthly or annual billing for a recurring plan.");
        boolean paidPeriodRunning = !isLifetime(sub) && PAID_STATES.contains(before) && sub.instant("currentPeriodEnd") != null
                && sub.instant("currentPeriodEnd").isAfter(now);
        Instant end = paidPeriodRunning ? sub.instant("currentPeriodEnd") : now.plus(Duration.ofDays(settings.integer("billing.grace_days", 7)));
        BigDecimal price = PlanService.price(plan, cycle);
        db.update("""
                UPDATE subscriptions SET plan_id = :plan, billing_cycle = :cycle, status = 'ACTIVE', price_amount = :price, currency = :cur,
                       current_period_start = CASE WHEN :keep THEN current_period_start ELSE :now END, current_period_end = :end, trial_ends_at = NULL, grace_ends_at = NULL,
                       activated_at = COALESCE(activated_at, :now), cancel_at_period_end = FALSE, cancelled_at = NULL,
                       pending_plan_id = NULL, pending_cycle = NULL, updated_at = :now WHERE tenant_id = :tenantId""",
                map("plan", planId, "cycle", cycle, "price", price, "cur", plan.str("currency"), "keep", paidPeriodRunning, "now", now, "end", end));
        event(sub.lng("id"), "PLAN_SET_BY_PLATFORM", before, "ACTIVE", cycle.monthlyEquivalent(price).subtract(beforeMrr),
                plan.str("name") + " " + cycle + (reason == null ? "" : ": " + reason));
        audit.record("SUBSCRIPTION_PLAN_SET", "SUBSCRIPTION", sub.lng("id"), "InventryPro moved this business to " + plan.str("name") + " (" + cycle.name().toLowerCase()
                + "); the next payment is due on " + DAY.format(end));
        notifications.send(NotificationEvent.SUBSCRIPTION_RENEWAL, "INFO", "Your plan is now " + plan.str("name"),
                "Billing is " + cycle.name().toLowerCase() + " at " + plan.str("currency") + " " + price + ". The next payment is due on " + DAY.format(end) + ".",
                "/app/billing", "plan-set-" + now.getEpochSecond(), null);
    }

    /**
     * A payment InventryPro received outside the payment provider (bank transfer, cheque), recorded by a platform
     * administrator with its reference. It settles the open invoice, or a new one for the current plan, in full.
     */
    @Transactional
    public Row recordManualPayment(BigDecimal amount, String reference, String channel, String note) {
        Row sub = lock();
        requireNotLifetime(sub);
        Row plan = plans.require(sub.lng("planId"));
        BillingCycle cycle = BillingCycle.valueOf(sub.str("billingCycle"));
        Row inv = db.one("SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND status = 'OPEN' ORDER BY id DESC LIMIT 1 FOR UPDATE", Map.of()).orElse(null);
        if (inv == null) {
            Instant now = Clock.now();
            boolean running = PAID_STATES.contains(sub.str("status")) && sub.instant("currentPeriodEnd") != null;
            Instant from = running ? sub.instant("currentPeriodEnd") : now;
            boolean first = sub.get("activatedAt") == null;
            BigDecimal price = PlanService.price(plan, cycle);
            long id = issue(sub, running ? "RENEWAL" : first ? "NEW" : "REACTIVATION", plan, cycle, price,
                    first ? PlanService.introCredit(plan, price) : Money.ZERO, from, cycle.advance(from), now);
            inv = db.require("Invoice", "SELECT * FROM subscription_invoices WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        }
        if (!Money.eq(amount, inv.dec("total"))) {
            throw ApiException.rule("AMOUNT_MISMATCH", "Invoice " + inv.str("invoiceNo") + " is for " + inv.str("currency") + " " + inv.dec("total")
                    + ". Record the exact amount, or change the plan first.", Map.of("expected", inv.dec("total")));
        }
        String ref = "MANUAL-" + TenantContext.require() + "-" + reference.trim();
        if (db.count("SELECT COUNT(*) FROM payment_transactions WHERE tenant_id = :tenantId AND reference = :r", map("r", ref)) > 0) {
            throw ApiException.conflict("PAYMENT_RECORDED", "A payment with the reference " + reference.trim() + " is already recorded.");
        }
        db.insert("payment_transactions", map("invoice_id", inv.lng("id"), "provider", "MANUAL", "test_mode", false, "reference", ref, "amount", inv.dec("total"),
                "currency", inv.str("currency"), "status", "SUCCESS", "initiated_by", "PLATFORM", "channel", channel, "verified_at", Clock.now(),
                "created_at", Clock.now(), "updated_at", Clock.now()));
        applyPaidInvoice(sub, inv, null, null);
        audit.record("SUBSCRIPTION_MANUAL_PAYMENT", "SUBSCRIPTION", sub.lng("id"), "InventryPro recorded a " + channel.toLowerCase().replace('_', ' ') + " payment of "
                + inv.str("currency") + " " + inv.dec("total") + " (reference " + reference.trim() + ")" + (note == null || note.isBlank() ? "" : ": " + note));
        return new Row().with("invoiceNo", inv.str("invoiceNo")).with("reference", ref);
    }

    /** Moves the date the current trial or paid period ends, or starts a trial for a subscription that never ran. */
    @Transactional
    public void setEndByPlatform(boolean trial, Instant end, String reason) {
        Row sub = lock();
        requireNotLifetime(sub);
        if (!end.isAfter(Clock.now())) throw ApiException.rule("END_IN_PAST", "Choose a date in the future.");
        String before = sub.str("status");
        if (trial && sub.get("activatedAt") != null) throw ApiException.rule("ALREADY_PAID", "This subscription has been paid for before, so extend the paid period instead of giving a trial.");
        String to = trial ? "TRIALING" : "ACTIVE";
        BigDecimal mrr = BillingCycle.valueOf(sub.str("billingCycle")).monthlyEquivalent(sub.dec("priceAmount"));
        BigDecimal delta = !trial && !PAID_STATES.contains(before) ? mrr : Money.ZERO;
        db.update("""
                UPDATE subscriptions SET status = :to, current_period_end = :end, current_period_start = COALESCE(current_period_start, :now),
                       trial_ends_at = CASE WHEN :trial THEN CAST(:end AS timestamp) ELSE NULL END, grace_ends_at = NULL, cancelled_at = NULL, cancel_at_period_end = FALSE,
                       activated_at = CASE WHEN :trial THEN activated_at ELSE COALESCE(activated_at, :now) END, updated_at = :now WHERE tenant_id = :tenantId""",
                map("to", to, "end", end, "now", Clock.now(), "trial", trial));
        event(sub.lng("id"), trial ? "TRIAL_EXTENDED" : "PERIOD_EXTENDED", before, to, delta, "Until " + DAY.format(end) + ": " + reason);
        audit.record("SUBSCRIPTION_EXTENDED", "SUBSCRIPTION", sub.lng("id"), "InventryPro set the " + (trial ? "trial" : "subscription") + " to run until " + DAY.format(end));
    }

    private void event(long subId, String type, String from, String to, BigDecimal mrrDelta, String details) {
        db.insert("subscription_events", map("subscription_id", subId, "event_type", type, "from_status", from, "to_status", to, "mrr_delta", mrrDelta,
                "details", details, "actor", Principals.current().map(p -> p.name()).orElse("InventryPro"), "created_at", Clock.now()));
    }

    /** Re-checks payments the customer started but never returned from. */
    public void reconcileStalePayments() {
        List<String> refs = jdbc.queryForList("SELECT reference FROM payment_transactions WHERE status = 'INITIATED' AND created_at BETWEEN :from AND :to LIMIT 100",
                SqlRows.bind(map("from", Clock.now().minus(Duration.ofDays(3)), "to", Clock.now().minus(Duration.ofMinutes(15)))), String.class);
        for (String r : refs) {
            try {
                settleByReference(r);
            } catch (RuntimeException e) {
                log.warn("Could not reconcile payment {}: {}", r, e.getMessage());
            }
        }
    }
}
