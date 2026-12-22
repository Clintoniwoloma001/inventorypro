package com.inventrypro.billing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.Tokens;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Verifies, records and processes payment provider webhooks. A replayed event is acknowledged and ignored. */
@Service
@RequiredArgsConstructor
@Slf4j
public class WebhookService {
    private final PaymentGateways gateways;
    private final SubscriptionService subscriptions;
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public void receive(String provider, byte[] body, String signature) {
        PaymentGateway gateway = gateways.named(provider);
        if (!gateway.signatureValid(body, signature)) {
            log.warn("Rejected {} webhook with an invalid signature", provider);
            throw ApiException.unauthorized("INVALID_SIGNATURE", "The webhook signature is not valid.");
        }
        JsonNode event = parse(body);
        String type = event.path("event").asText("unknown");
        String reference = event.path("data").path("reference").asText(null);
        String id = event.path("data").path("id").asText("");
        String key = id.isEmpty() ? Tokens.sha256(body) : type + ":" + id;

        jdbc.update("""
                INSERT INTO payment_webhook_events (provider, event_key, event_type, reference, payload, status, received_at)
                VALUES (:p, :k, :t, :r, :b, 'RECEIVED', :now) ON CONFLICT DO NOTHING""",
                SqlRows.bind(map("p", gateway.name(), "k", key, "t", type, "r", reference, "b", new String(body, StandardCharsets.UTF_8), "now", Clock.now())));
        Row stored = jdbc.query("SELECT id, status FROM payment_webhook_events WHERE provider = :p AND event_key = :k",
                Map.of("p", gateway.name(), "k", key), SqlRows.MAPPER).getFirst();
        if (stored.str("status").equals("PROCESSED") || stored.str("status").equals("IGNORED")) return;

        try {
            boolean relevant = type.startsWith("charge.") && reference != null;
            // The body is only a hint: settleByReference asks the provider for the real amount and status.
            boolean known = relevant && subscriptions.settleByReference(reference);
            finish(stored.lng("id"), known ? "PROCESSED" : "IGNORED", null);
        } catch (RuntimeException e) {
            finish(stored.lng("id"), "FAILED", String.valueOf(e.getMessage()));
            throw e; // A non-2xx answer makes the provider retry.
        }
    }

    private JsonNode parse(byte[] body) {
        try {
            return json.readTree(body);
        } catch (IOException e) {
            throw ApiException.badRequest("MALFORMED_REQUEST", "The webhook body is not valid JSON.");
        }
    }

    private void finish(long id, String status, String error) {
        jdbc.update("UPDATE payment_webhook_events SET status = :s, error = :e, processed_at = :now WHERE id = :id",
                SqlRows.bind(map("s", status, "e", error != null && error.length() > 500 ? error.substring(0, 500) : error, "now", Clock.now(), "id", id)));
    }
}
