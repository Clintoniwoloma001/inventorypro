package com.inventrypro.billing;

import com.inventrypro.support.FakePaystack;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Paystack keys entered by a super administrator in the settings panel, and payments that use them. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaystackSettingsTest extends IntegrationTest {

    private Map<String, Object> form(boolean enabled, String mode, String testSecret, String liveSecret) {
        Map<String, Object> f = new HashMap<>();
        f.put("enabled", enabled);
        f.put("mode", mode);
        f.put("testPublicKey", testSecret == null ? "" : "pk_test_publickey0123456789");
        f.put("testSecretKey", testSecret);
        f.put("livePublicKey", liveSecret == null ? "" : "pk_live_publickey0123456789");
        f.put("liveSecretKey", liveSecret);
        return f;
    }

    @Test
    @Order(1)
    void beforeKeysAreSavedTheLocalTestCheckoutIsUsed() throws Exception {
        Res view = get("/api/platform/settings/payments/paystack", admin());
        assertStatus(view, 200);
        assertThat(view.body().path("enabled").asBoolean()).isFalse();
        assertThat(view.body().path("webhookUrl").asText()).endsWith("/api/webhooks/payments/paystack");

        Business b = register("STARTER");
        Res checkout = post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY"));
        assertStatus(checkout, 200);
        assertThat(checkout.body().path("authorizationUrl").asText()).contains("/sandbox-checkout?reference=");
    }

    @Test
    @Order(2)
    void keysAreValidatedAndRejectedKeysDoNotSwitchPaystackOn() throws Exception {
        String admin = admin();
        Res badPrefix = put("/api/platform/settings/payments/paystack", admin, form(true, "TEST", "pk_test_wrongkind0123456789", null));
        assertStatus(badPrefix, 400);
        assertThat(badPrefix.code()).isEqualTo("INVALID_KEY");

        Res noSecret = put("/api/platform/settings/payments/paystack", admin, form(true, "LIVE", null, null));
        assertStatus(noSecret, 400);
        assertThat(noSecret.code()).isEqualTo("SECRET_KEY_REQUIRED");

        Res rejected = put("/api/platform/settings/payments/paystack", admin, form(true, "TEST", FakePaystack.REJECTED_SECRET, null));
        assertStatus(rejected, 400);
        assertThat(rejected.code()).isEqualTo("KEY_REJECTED");
        assertThat(jdbc.queryForObject("SELECT enabled FROM payment_gateway_settings WHERE provider = 'PAYSTACK'", Map.of(), Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT test_secret_key FROM payment_gateway_settings WHERE provider = 'PAYSTACK'", Map.of(), String.class)).isNull();
    }

    @Test
    @Order(3)
    void savedSecretKeysAreEncryptedAndNeverSentBack() throws Exception {
        Res saved = put("/api/platform/settings/payments/paystack", admin(), form(true, "TEST", FakePaystack.TEST_SECRET, null));
        assertStatus(saved, 200);
        assertThat(saved.body().path("enabled").asBoolean()).isTrue();
        assertThat(saved.body().path("active").asBoolean()).isTrue();
        assertThat(saved.body().path("lastCheck").path("ok").asBoolean()).isTrue();
        String hint = saved.body().path("test").path("secretKeyHint").asText();
        assertThat(hint).startsWith("sk_test_").endsWith(FakePaystack.TEST_SECRET.substring(FakePaystack.TEST_SECRET.length() - 4)).contains("••••");

        String page = get("/api/platform/settings/payments/paystack", admin()).raw().getResponse().getContentAsString();
        assertThat(page).doesNotContain(FakePaystack.TEST_SECRET);
        String stored = jdbc.queryForObject("SELECT test_secret_key FROM payment_gateway_settings WHERE provider = 'PAYSTACK'", Map.of(), String.class);
        assertThat(stored).isNotBlank().doesNotContain("sk_test_");
        String audit = jdbc.queryForObject("SELECT string_agg(COALESCE(details::text, '') || summary, ',') FROM platform_audit_logs WHERE action = 'PAYMENT_SETTINGS_UPDATED'", Map.of(), String.class);
        assertThat(audit).doesNotContain(FakePaystack.TEST_SECRET);

        // Leaving the key field blank on a later save keeps the stored key.
        Res again = put("/api/platform/settings/payments/paystack", admin(), form(true, "TEST", "", null));
        assertStatus(again, 200);
        assertThat(again.body().path("test").path("hasSecretKey").asBoolean()).isTrue();
    }

    @Test
    @Order(4)
    void onlySuperAdministratorsCanSeeOrChangePaymentKeys() throws Exception {
        String admin = admin();
        assertStatus(post("/api/platform/admins", admin, Map.of("email", "billing-staff@inventrypro.test", "fullName", "Billing Staff",
                "role", "BILLING", "temporaryPassword", "Ledger-Keeper-Pass-2026")), 200);
        Res login = post("/api/platform/auth/login", null, Map.of("email", "billing-staff@inventrypro.test", "password", "Ledger-Keeper-Pass-2026"));
        String first = login.body().path("accessToken").asText();
        assertStatus(post("/api/platform/auth/password", first, Map.of("currentPassword", "Ledger-Keeper-Pass-2026", "newPassword", "Ledger-Keeper-Pass-2027")), 200);
        String billing = post("/api/platform/auth/login", null, Map.of("email", "billing-staff@inventrypro.test", "password", "Ledger-Keeper-Pass-2027"))
                .body().path("accessToken").asText();
        assertStatus(get("/api/platform/settings/payments/paystack", billing), 403);
        assertStatus(put("/api/platform/settings/payments/paystack", billing, form(false, "TEST", null, null)), 403);

        Business b = register("STARTER");
        assertStatus(get("/api/platform/settings/payments/paystack", b.token()), 403);
        assertStatus(get("/api/platform/settings/payments/paystack", null), 401);
    }

    @Test
    @Order(5)
    void checkoutUsesPaystackWithTheSavedTestKeyAndActivatesOnlyAfterVerification() throws Exception {
        Business b = register("PROFESSIONAL");
        Res checkout = post("/api/billing/checkout", b.token(), Map.of("planId", planId("PROFESSIONAL"), "cycle", "MONTHLY"));
        assertStatus(checkout, 200);
        String reference = checkout.body().path("reference").asText();
        assertThat(checkout.body().path("authorizationUrl").asText()).startsWith("https://checkout.paystack.com/fake-");
        assertThat(checkout.body().path("testMode").asBoolean()).isTrue();
        assertThat(paystack.transactions.get(reference).key()).isEqualTo(FakePaystack.TEST_SECRET);
        assertThat(paystack.transactions.get(reference).kobo()).isEqualTo(3_990_000L);
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("TRIALING");

        Res confirmed = post("/api/billing/payments/" + reference + "/confirm", b.token(), null);
        assertStatus(confirmed, 200);
        assertThat(confirmed.body().path("status").asText()).isEqualTo("SUCCESS");
        Map<String, Object> sub = subscription(b.tenantId());
        assertThat(sub.get("status")).isEqualTo("ACTIVE");
        assertThat(sub.get("card_account")).isEqualTo("PAYSTACK:TEST");

        // Confirming again changes nothing and never charges twice.
        assertStatus(post("/api/billing/payments/" + reference + "/confirm", b.token(), null), 200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_invoices WHERE tenant_id = :t AND status = 'PAID'", Map.of("t", b.tenantId()), Long.class)).isEqualTo(1);
    }

    @Test
    @Order(6)
    void anotherBusinessCannotConfirmSomeoneElsesPayment() throws Exception {
        Business owner = register("STARTER");
        Business other = register("STARTER");
        String reference = post("/api/billing/checkout", owner.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY")).body().path("reference").asText();
        assertStatus(post("/api/billing/payments/" + reference + "/confirm", other.token(), null), 404);
        assertThat(subscription(owner.tenantId()).get("status")).isEqualTo("TRIALING");
    }

    @Test
    @Order(7)
    void signedWebhooksSettlePaymentsAndForgedOnesAreRejected() throws Exception {
        Business b = register("STARTER");
        String reference = post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "ANNUAL")).body().path("reference").asText();
        String body = "{\"event\":\"charge.success\",\"data\":{\"id\":991,\"reference\":\"" + reference + "\",\"amount\":19900000,\"status\":\"success\"}}";

        Res forged = call("POST", "/api/webhooks/payments/paystack", null, body);
        assertStatus(forged, 401);
        Res wrongKey = webhook(body, FakePaystack.sign(body, "sk_test_someone_elses_key_000000000"));
        assertStatus(wrongKey, 401);
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("TRIALING");

        assertStatus(webhook(body, FakePaystack.sign(body, FakePaystack.TEST_SECRET)), 200);
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("ACTIVE");
        assertThat(subscription(b.tenantId()).get("billing_cycle")).isEqualTo("ANNUAL");
        // A replay is acknowledged and ignored.
        assertStatus(webhook(body, FakePaystack.sign(body, FakePaystack.TEST_SECRET)), 200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_webhook_events WHERE reference = :r", Map.of("r", reference), Long.class)).isEqualTo(1);
    }

    @Test
    @Order(8)
    void aWebhookBodyCannotOverstateThePaymentBecauseTheAmountComesFromPaystack() throws Exception {
        Business b = register("BUSINESS");
        String reference = post("/api/billing/checkout", b.token(), Map.of("planId", planId("BUSINESS"), "cycle", "MONTHLY")).body().path("reference").asText();
        paystack.outcomes.put(reference, "failed");
        String body = "{\"event\":\"charge.success\",\"data\":{\"id\":992,\"reference\":\"" + reference + "\"}}";
        assertStatus(webhook(body, FakePaystack.sign(body, FakePaystack.TEST_SECRET)), 200);
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("TRIALING");
        assertThat(jdbc.queryForObject("SELECT status FROM payment_transactions WHERE reference = :r", Map.of("r", reference), String.class)).isEqualTo("FAILED");
    }

    @Test
    @Order(9)
    void aPaymentStartedInTestModeIsStillVerifiedWithTheTestKeyAfterSwitchingToLive() throws Exception {
        Business b = register("STARTER");
        String reference = post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY")).body().path("reference").asText();

        Res live = put("/api/platform/settings/payments/paystack", admin(), form(true, "LIVE", "", FakePaystack.LIVE_SECRET));
        assertStatus(live, 200);
        assertThat(live.body().path("mode").asText()).isEqualTo("LIVE");

        assertStatus(post("/api/billing/payments/" + reference + "/confirm", b.token(), null), 200);
        assertThat(subscription(b.tenantId()).get("status")).isEqualTo("ACTIVE");

        Business next = register("STARTER");
        Res checkout = post("/api/billing/checkout", next.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY"));
        assertThat(checkout.body().path("testMode").asBoolean()).isFalse();
        assertThat(paystack.transactions.get(checkout.body().path("reference").asText()).key()).isEqualTo(FakePaystack.LIVE_SECRET);

        // Back to test mode for any later test.
        assertStatus(put("/api/platform/settings/payments/paystack", admin(), form(true, "TEST", "", "")), 200);
    }

    @Test
    @Order(10)
    void switchingPaystackOffStopsNewOnlinePaymentsOutsideDevelopment() throws Exception {
        assertStatus(put("/api/platform/settings/payments/paystack", admin(), form(false, "TEST", "", "")), 200);
        assertThat(get("/api/platform/settings/payments/paystack", admin()).body().path("active").asBoolean()).isFalse();
        // In the test profile the local test checkout takes over again; in staging and production there is none.
        Business b = register("STARTER");
        Res checkout = post("/api/billing/checkout", b.token(), Map.of("planId", planId("STARTER"), "cycle", "MONTHLY"));
        assertThat(checkout.body().path("authorizationUrl").asText()).contains("/sandbox-checkout");
        assertStatus(put("/api/platform/settings/payments/paystack", admin(), form(true, "TEST", "", "")), 200);
    }

    private Res webhook(String body, String signature) throws Exception {
        var b = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/webhooks/payments/paystack")
                .contentType("application/json").content(body).header("x-paystack-signature", signature);
        var r = mvc.perform(b).andReturn();
        String text = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), text.isBlank() ? json.createObjectNode() : json.readTree(text), r);
    }
}
