package com.inventrypro.billing;

import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The Lifetime plan: granted by InventryPro staff, never sold, never billed, never expires. */
class LifetimePlanTest extends IntegrationTest {
    @Autowired SubscriptionService subscriptions;

    @Test
    void aPaymentFinishedAfterLifetimeWasGrantedDoesNotEndTheLifetimePlan() throws Exception {
        Business b = register("STARTER");
        Res checkout = post("/api/billing/checkout", b.token(), Map.of("planId", planId("BUSINESS"), "cycle", "ANNUAL"));
        assertStatus(checkout, 200);
        String reference = checkout.body().path("reference").asText();

        // Staff grant the lifetime plan while the customer is still on the payment page.
        assertStatus(put("/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("LIFETIME"), "reason", "Founding customer")), 200);

        // The customer then completes the payment, through whichever gateway is active in this test run.
        if (checkout.body().path("authorizationUrl").asText().contains("/sandbox-checkout")) {
            assertStatus(post("/api/public/sandbox-payments/" + reference + "?approve=true", null, null), 200);
        } else {
            assertStatus(post("/api/billing/payments/" + reference + "/confirm", b.token(), null), 200);
        }

        Map<String, Object> sub = subscription(b.tenantId());
        assertThat(sub.get("billing_cycle")).isEqualTo("LIFETIME");
        assertThat(sub.get("status")).isEqualTo("ACTIVE");
        assertThat(sub.get("current_period_end")).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM payment_transactions WHERE reference = :r", Map.of("r", reference), String.class)).isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("SELECT i.status FROM subscription_invoices i JOIN payment_transactions t ON t.invoice_id = i.id AND t.tenant_id = i.tenant_id"
                + " WHERE t.reference = :r", Map.of("r", reference), String.class)).isEqualTo("VOID");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_audit_logs WHERE action = 'PAYMENT_NEEDS_REFUND' AND entity_id = :r",
                Map.of("r", reference), Long.class)).isEqualTo(1);
    }

    @Test
    void lifetimeIsNotOfferedAtSignUpOrCheckout() throws Exception {
        Res plans = get("/api/public/plans", null);
        assertStatus(plans, 200);
        plans.body().forEach(p -> assertThat(p.path("code").asText()).isNotEqualTo("LIFETIME"));

        Res signUp = post("/api/public/register", null, registration("Free Rider", "free-rider@example.test", planId("LIFETIME"), "LIFETIME", OWNER_PASSWORD));
        assertStatus(signUp, 422);
        assertThat(signUp.code()).isEqualTo("PLAN_UNAVAILABLE");

        Business b = register("STARTER");
        Res checkout = post("/api/billing/checkout", b.token(), Map.of("planId", planId("LIFETIME"), "cycle", "MONTHLY"));
        assertStatus(checkout, 422);
        Res cycle = post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "LIFETIME"));
        assertStatus(cycle, 400);
    }

    @Test
    void anAdministratorGrantsLifetimeAndTheBusinessNeverPays() throws Exception {
        Business b = register("STARTER");
        // A pending invoice exists before the grant.
        post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY"));

        Res grant = put("/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("LIFETIME"), "reason", "Founding customer"));
        assertStatus(grant, 200);

        Map<String, Object> sub = subscription(b.tenantId());
        assertThat(sub.get("plan_code")).isEqualTo("LIFETIME");
        assertThat(sub.get("billing_cycle")).isEqualTo("LIFETIME");
        assertThat(sub.get("status")).isEqualTo("ACTIVE");
        assertThat(sub.get("current_period_end")).isNull();
        assertThat(((java.math.BigDecimal) sub.get("price_amount")).signum()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_invoices WHERE tenant_id = :t AND status = 'OPEN'", Map.of("t", b.tenantId()), Long.class)).isZero();

        Res overview = get("/api/billing", b.token());
        assertStatus(overview, 200);
        assertThat(overview.body().path("subscription").path("lifetime").asBoolean()).isTrue();
        assertThat(overview.body().path("entitlements").path("features").path("ADVANCED_REPORTS").asBoolean()).isTrue();

        for (String[] action : new String[][]{{"/api/billing/checkout", "{\"planId\":" + planId("BUSINESS") + ",\"cycle\":\"MONTHLY\"}"},
                {"/api/billing/cancel", "{\"reason\":\"x\"}"}, {"/api/billing/downgrade", "{\"planId\":" + planId("STARTER") + ",\"cycle\":\"MONTHLY\"}"}}) {
            Res r = post(action[0], b.token(), action[1]);
            assertStatus(r, 422);
        }

        // Ten years on, the subscription job finds nothing to bill or expire.
        Instant decadeLater = Instant.now().plus(3650, ChronoUnit.DAYS);
        com.inventrypro.tenancy.TenantContext.runAs(b.tenantId(), () -> subscriptions.advance(decadeLater));
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_invoices WHERE tenant_id = :t AND status = 'OPEN'", Map.of("t", b.tenantId()), Long.class)).isZero();

        // The business can record new work: writes are allowed.
        Res user = post("/api/users", b.token(), Map.of("fullName", "Sales Rep", "email", "rep-" + b.tenantId() + "@example.test",
                "roleIds", java.util.List.of(jdbc.queryForObject("SELECT id FROM roles WHERE tenant_id = :t AND code = 'SALES_REPRESENTATIVE'", Map.of("t", b.tenantId()), Long.class)),
                "allBranches", true));
        assertStatus(user, 200);

        String audit = jdbc.queryForObject("SELECT summary FROM platform_audit_logs WHERE tenant_id = :t AND action = 'TENANT_PLAN_SET' ORDER BY id DESC LIMIT 1", Map.of("t", b.tenantId()), String.class);
        assertThat(audit).contains("Lifetime").contains("Founding customer");
        assertThat(get("/api/platform/dashboard", admin()).body().path("subscriptions").path("lifetime").asLong()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void movingOffLifetimeGivesGraceDaysToPay() throws Exception {
        Business b = register("STARTER");
        assertStatus(put("/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("LIFETIME"), "reason", "Promo")), 200);
        Res noCycle = put("/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("PROFESSIONAL"), "reason", "Promo ended"));
        assertStatus(noCycle, 400);
        assertStatus(put("/api/platform/tenants/" + b.tenantId() + "/plan", admin(), Map.of("planId", planId("PROFESSIONAL"), "cycle", "MONTHLY", "reason", "Promo ended")), 200);

        Map<String, Object> sub = subscription(b.tenantId());
        assertThat(sub.get("plan_code")).isEqualTo("PROFESSIONAL");
        assertThat(sub.get("billing_cycle")).isEqualTo("MONTHLY");
        assertThat(sub.get("status")).isEqualTo("ACTIVE");
        assertThat(((java.sql.Timestamp) sub.get("current_period_end")).toLocalDateTime()).isAfter(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(6));
        assertThat(get("/api/billing", b.token()).body().path("subscription").path("lifetime").asBoolean()).isFalse();
    }

    @Test
    void administratorsCanCreateABusinessDirectlyOnLifetime() throws Exception {
        Map<String, Object> r = registration("Founding Solar Ltd", "founder@example.test", planId("LIFETIME"), "LIFETIME", null);
        Res created = post("/api/platform/tenants", admin(), r);
        assertStatus(created, 201);
        long tenant = created.body().path("tenantId").asLong();
        Map<String, Object> sub = subscription(tenant);
        assertThat(sub.get("billing_cycle")).isEqualTo("LIFETIME");
        assertThat(sub.get("status")).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT status FROM users WHERE tenant_id = :t AND is_owner", Map.of("t", tenant), String.class)).isEqualTo("INVITED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE tenant_id = :t", Map.of("t", tenant), Long.class)).isEqualTo(1);
    }

    @Test
    void aLifetimePlanCannotBePricedOrListedPublicly() throws Exception {
        long id = planId("LIFETIME");
        Business holder = register("STARTER");
        assertStatus(put("/api/platform/tenants/" + holder.tenantId() + "/plan", admin(), Map.of("planId", id, "reason", "Keeps the plan in use")), 200);
        Map<String, Object> f = new java.util.HashMap<>();
        f.put("code", "LIFETIME");
        f.put("name", "Lifetime");
        f.put("billingType", "LIFETIME");
        f.put("monthlyPrice", 5000);
        f.put("annualPrice", 50000);
        f.put("trialDays", 30);
        f.put("isPublic", true);
        f.put("status", "ACTIVE");
        f.put("sortOrder", 40);
        f.put("limits", Map.of("MAX_BRANCHES", 4, "MAX_USERS", -1));
        f.put("features", Map.of("ACCOUNTING", true, "ADVANCED_REPORTS", true, "ADVANCED_CONTROLS", true));
        assertStatus(put("/api/platform/plans/" + id, admin(), f), 200);
        Map<String, Object> plan = jdbc.queryForMap("SELECT * FROM subscription_plans WHERE id = :id", Map.of("id", id));
        assertThat(((java.math.BigDecimal) plan.get("monthly_price")).signum()).isZero();
        assertThat(plan.get("is_public")).isEqualTo(false);
        assertThat(plan.get("trial_days")).isEqualTo(0);
        assertThat(jdbc.queryForObject("SELECT limit_value FROM plan_entitlements WHERE plan_id = :id AND entitlement_key = 'MAX_USERS'", Map.of("id", id), Long.class)).isEqualTo(-1);
        // Restore the seeded allowance.
        f.put("limits", Map.of("MAX_BRANCHES", 10, "MAX_USERS", 15));
        assertStatus(put("/api/platform/plans/" + id, admin(), f), 200);

        f.put("billingType", "RECURRING");
        Res switchType = put("/api/platform/plans/" + id, admin(), f);
        assertStatus(switchType, 422);
        assertThat(switchType.code()).isEqualTo("PLAN_IN_USE");
    }

    @Test
    void businessUsersCannotUseThePlatformPortal() throws Exception {
        Business b = register("STARTER");
        assertStatus(put("/api/platform/tenants/" + b.tenantId() + "/plan", b.token(), Map.of("planId", planId("LIFETIME"), "reason", "please")), 403);
        assertStatus(get("/api/platform/tenants", b.token()), 403);
        assertStatus(get("/api/billing", admin()), 403);
    }
}
