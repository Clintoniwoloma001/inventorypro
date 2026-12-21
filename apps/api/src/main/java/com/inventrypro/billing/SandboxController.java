package com.inventrypro.billing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.security.PublicEndpoint;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Backs the local test checkout page. Not present outside the dev and test profiles. */
@RestController
@Profile({"dev", "test"})
@ConditionalOnProperty(name = "app.payments.sandbox-enabled", havingValue = "true")
@RequiredArgsConstructor
public class SandboxController {
    private final SandboxGateway gateway;
    private final WebhookService webhooks;
    private final ObjectMapper json;

    @GetMapping("/api/public/sandbox-payments/{reference}")
    @PublicEndpoint
    Map<String, Object> show(@PathVariable String reference) {
        var t = gateway.verify(reference, true);
        if (t.amount() == null) throw ApiException.notFound("Test payment");
        return Map.of("reference", reference, "amount", t.amount(), "currency", t.currency(), "outcome", t.outcome());
    }

    /** Records the choice, then notifies ourselves through the real webhook path with a real signature. */
    @PostMapping("/api/public/sandbox-payments/{reference}")
    @PublicEndpoint
    Map<String, Object> decide(@PathVariable String reference, @RequestParam boolean approve) throws JsonProcessingException {
        var t = gateway.decide(reference, approve);
        if (t == null) throw ApiException.notFound("Test payment");
        byte[] body = json.writeValueAsBytes(Map.of("event", approve ? "charge.success" : "charge.failed",
                "data", Map.of("id", t.gatewayTransactionId(), "reference", reference)));
        webhooks.receive(gateway.name(), body, SandboxGateway.sign(body));
        return Map.of("outcome", t.outcome());
    }
}
