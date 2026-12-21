package com.inventrypro.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every read endpoint behind the administration screens answers, filters work, and businesses cannot reach any of them. */
class PlatformAdminScreensTest extends IntegrationTest {

    @Test
    void everyAdministrationScreenLoads() throws Exception {
        Business b = register("STARTER");
        String a = admin();
        for (String path : new String[] {"/api/platform/dashboard", "/api/platform/health", "/api/platform/tenants", "/api/platform/tenants/" + b.tenantId(),
                "/api/platform/plans", "/api/platform/payments", "/api/platform/payments?status=SUCCESS&q=IPRO", "/api/platform/webhook-events",
                "/api/platform/settings", "/api/platform/settings/payments/paystack", "/api/platform/admins", "/api/platform/audit-logs?q=plan"}) {
            assertStatus(get(path, a), 200);
            assertThat(get(path, b.token()).status()).as(path).isIn(401, 403);
        }
    }

    @Test
    void theBusinessListSearchesAndFiltersByLifetime() throws Exception {
        Business b = register("STARTER");
        String a = admin();
        JsonNode found = get("/api/platform/tenants?q=" + b.tenantId(), a).body();
        assertThat(found.get("total").asLong()).isEqualTo(1);
        JsonNode row = found.get("items").get(0);
        assertThat(row.get("id").asLong()).isEqualTo(b.tenantId());
        assertThat(row.get("ownerEmail").asText()).isEqualTo(b.email());
        assertThat(row.get("subscriptionStatus").asText()).isEqualTo("TRIALING");

        assertStatus(put("/api/platform/tenants/" + b.tenantId() + "/plan", a, Map.of("planId", planId("LIFETIME"), "reason", "Founding customer")), 200);
        JsonNode lifetime = get("/api/platform/tenants?status=LIFETIME&size=100", a).body();
        boolean listed = false;
        for (JsonNode t : lifetime.get("items")) {
            assertThat(t.get("billingCycle").asText()).isEqualTo("LIFETIME");
            listed |= t.get("id").asLong() == b.tenantId();
        }
        assertThat(listed).isTrue();
    }
}
