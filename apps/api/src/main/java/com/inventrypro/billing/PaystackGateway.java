package com.inventrypro.billing;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.Function;

/** Paystack (https://paystack.com/docs/api). Amounts are sent in kobo. Keys come from {@link PaystackSettings} on every call. */
@Component
@Slf4j
public class PaystackGateway implements PaymentGateway {
    private static final BigDecimal KOBO = new BigDecimal("100");
    private final PaystackSettings settings;
    private final RestClient http;

    public PaystackGateway(PaystackSettings settings, AppProperties props) {
        this.settings = settings;
        var cfg = props.payments() == null ? null : props.payments().paystack();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(Duration.ofSeconds(20));
        http = RestClient.builder().requestFactory(factory)
                .baseUrl(cfg == null || cfg.baseUrl() == null ? "https://api.paystack.co" : cfg.baseUrl()).build();
    }

    @Override
    public String name() {
        return PaystackSettings.PROVIDER;
    }

    @Override
    public boolean configured() {
        return settings.active().isPresent();
    }

    @Override
    public boolean testMode() {
        return settings.active().map(k -> k.mode() == PaystackSettings.Mode.TEST).orElse(true);
    }

    private static ApiException notConfigured() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENTS_NOT_CONFIGURED",
                "Online payment is not set up yet. Contact InventryPro support.", Map.of());
    }

    private String key(boolean test) {
        return settings.secret(test ? PaystackSettings.Mode.TEST : PaystackSettings.Mode.LIVE).orElseThrow(PaystackGateway::notConfigured);
    }

    @Override
    public Checkout initialize(String reference, String email, BigDecimal amount, String currency, String callbackUrl, boolean test) {
        if (!configured()) throw notConfigured();
        JsonNode data = call(key(test), c -> c.post().uri("/transaction/initialize").body(Map.of("reference", reference, "email", email,
                "amount", kobo(amount), "currency", currency, "callback_url", callbackUrl)));
        return new Checkout(data.path("authorization_url").asText());
    }

    @Override
    public Verification verify(String reference, boolean test) {
        return toVerification(reference, call(key(test), c -> c.get().uri("/transaction/verify/{r}", reference)));
    }

    @Override
    public Verification chargeSavedCard(String reference, String email, BigDecimal amount, String currency, String authorizationCode, boolean test) {
        return toVerification(reference, call(key(test), c -> c.post().uri("/transaction/charge_authorization").body(Map.of("reference", reference,
                "email", email, "amount", kobo(amount), "currency", currency, "authorization_code", authorizationCode))));
    }

    /** Checks a secret key against Paystack without moving money: lists at most one transaction. */
    public CheckResult check(String secretKey) {
        try {
            JsonNode body = http.get().uri("/transaction?perPage=1").header("Authorization", "Bearer " + secretKey).retrieve().body(JsonNode.class);
            boolean ok = body != null && body.path("status").asBoolean();
            return new CheckResult(ok, false, ok ? "Paystack accepted the key." : "Paystack answered: " + (body == null ? "nothing" : body.path("message").asText()));
        } catch (RestClientResponseException e) {
            boolean rejected = e.getStatusCode().value() == 401 || e.getStatusCode().value() == 403;
            return new CheckResult(false, rejected, rejected ? "Paystack rejected the secret key. Check that you copied the whole key for the right mode."
                    : "Paystack answered with HTTP " + e.getStatusCode().value() + ".");
        } catch (RestClientException e) {
            return new CheckResult(false, false, "Could not reach Paystack from this server: " + e.getMostSpecificCause().getMessage());
        }
    }

    public record CheckResult(boolean ok, boolean rejected, String message) {}

    private JsonNode call(String key, Function<RestClient, RestClient.RequestHeadersSpec<?>> request) {
        try {
            JsonNode body = request.apply(http).header("Authorization", "Bearer " + key).retrieve().body(JsonNode.class);
            if (body == null || !body.path("status").asBoolean()) throw unavailable(body == null ? "empty response" : body.path("message").asText());
            return body.path("data");
        } catch (RestClientResponseException e) {
            throw unavailable("HTTP " + e.getStatusCode().value() + " " + e.getResponseBodyAsString());
        } catch (RestClientException e) {
            throw unavailable(e.getMessage());
        }
    }

    private static ApiException unavailable(String reason) {
        log.warn("Paystack call failed: {}", reason);
        return new ApiException(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR",
                "The payment provider did not respond as expected. No payment was recorded; try again shortly.", Map.of());
    }

    static Verification toVerification(String requested, JsonNode d) {
        Verification.Outcome outcome = switch (d.path("status").asText()) {
            case "success" -> Verification.Outcome.SUCCESS;
            case "failed", "reversed" -> Verification.Outcome.FAILED;
            case "abandoned" -> Verification.Outcome.ABANDONED;
            default -> Verification.Outcome.PENDING;
        };
        JsonNode auth = d.path("authorization");
        return new Verification(outcome, d.path("reference").asText(requested),
                new BigDecimal(d.path("amount").asText("0")).divide(KOBO, 2, RoundingMode.HALF_UP), d.path("currency").asText(),
                d.path("id").asText(null), d.path("channel").asText(null), d.path("gateway_response").asText(null),
                auth.path("reusable").asBoolean(false) ? auth.path("authorization_code").asText(null) : null,
                auth.path("last4").asText(null), auth.path("brand").asText(null));
    }

    private static String kobo(BigDecimal amount) {
        return amount.multiply(KOBO).setScale(0, RoundingMode.UNNECESSARY).toPlainString();
    }

    @Override
    public boolean signatureValid(byte[] body, String signature) {
        return signature != null && settings.signingKeys().stream().anyMatch(k -> hmacMatches(body, signature, k));
    }

    static boolean hmacMatches(byte[] body, String signature, String key) {
        try {
            return MessageDigest.isEqual(hmac(body, key).getBytes(StandardCharsets.US_ASCII), signature.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hmac(byte[] body, String key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
}
