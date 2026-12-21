package com.inventrypro.tenancy;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.alerts.AlertService;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One business never sees, receives or touches another business's data: not in lists, not in alerts or notifications,
 * not by guessing another business's ids.
 */
class BusinessIsolationTest extends IntegrationTest {
    @Autowired AlertService alerts;

    @Test
    void aBusinessNeverSeesAnotherBusinesssStockSalesAlertsOrNotifications() throws Exception {
        Business a = register("BUSINESS");
        Business b = register("BUSINESS");
        String probe = "Isolation Probe " + UUID.randomUUID().toString().substring(0, 8);

        // Business A: a product with 2 in stock and a reorder level of 5, then a sale that empties it.
        long storeA = get("/api/auth/me", a.token()).body().path("warehouses").get(0).path("id").asLong();
        long storeB = get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
        long unit = get("/api/catalog/units", a.token()).body().get(0).path("id").asLong();
        Map<String, Object> product = new HashMap<>();
        product.put("name", probe);
        product.put("baseUnitId", unit);
        product.put("purchasePrice", 600);
        product.put("sellingPrice", 1000);
        product.put("reorderLevel", 5);
        product.put("reorderQuantity", 10);
        product.put("stocked", true);
        product.put("openingQuantity", 2);
        product.put("openingUnitCost", 600);
        product.put("openingWarehouseId", storeA);
        Res created = post("/api/catalog/products", a.token(), product);
        assertStatus(created, 200);
        long productId = created.body().path("id").asLong();
        Res sale = postOnce("/api/sales", a.token(), Map.of("warehouseId", storeA, "lines", List.of(Map.of("productId", productId, "quantity", 2)),
                "payments", List.of(Map.of("method", "CASH", "amount", 2000))));
        assertStatus(sale, 200);
        long saleId = sale.body().path("id").asLong();

        // The hourly scan runs for both businesses.
        TenantContext.runAs(a.tenantId(), alerts::scan);
        TenantContext.runAs(b.tenantId(), alerts::scan);

        // A is told (so the checks below are meaningful)...
        assertThat(text(get("/api/notifications?page=0&size=100", a.token()))).contains(probe);
        assertThat(text(get("/api/alerts", a.token()))).contains(probe);

        // ...and B sees nothing of it anywhere.
        for (String path : List.of("/api/notifications?page=0&size=100", "/api/alerts", "/api/dashboard", "/api/catalog/products?size=200",
                "/api/catalog/products/lookup?code=" + productId, "/api/inventory/stock?warehouseId=" + storeB, "/api/inventory/movements",
                "/api/inventory/reorder?warehouseId=" + storeB, "/api/sales", "/api/audit-logs?signIns=true&size=200", "/api/audit-logs/people", "/api/reports/overview",
                "/api/branches", "/api/tills", "/api/payments")) {
            Res r = get(path, b.token());
            assertThat(r.status()).as(path).isIn(200, 403, 404);
            assertThat(text(r)).as(path).doesNotContain(probe);
        }

        // B cannot reach A's records by id, nor sell from A's store.
        assertThat(get("/api/catalog/products/" + productId, b.token()).status()).isEqualTo(404);
        assertThat(get("/api/sales/" + saleId, b.token()).status()).isEqualTo(404);
        assertThat(get("/api/inventory/stock?warehouseId=" + storeA, b.token()).status()).isIn(403, 404);
        long branchA = get("/api/auth/me", a.token()).body().path("branches").get(0).path("id").asLong();
        for (String path : List.of("/api/inventory/reorder?warehouseId=" + storeA, "/api/inventory/summary?warehouseId=" + storeA,
                "/api/inventory/movements?warehouseId=" + storeA, "/api/tills/current?branchId=" + branchA, "/api/reports/overview?branchId=" + branchA,
                "/api/audit-logs?branchId=" + branchA)) {
            Res r = get(path, b.token());
            assertThat(r.status()).as(path).isIn(200, 403, 404);
            assertThat(text(r)).as(path).doesNotContain(probe);
        }
        assertThat(postOnce("/api/sales", b.token(), Map.of("warehouseId", storeA, "lines", List.of(Map.of("productId", productId, "quantity", 1)),
                "payments", List.of(Map.of("method", "CASH", "amount", 1000)))).status()).isIn(403, 404, 422);
        assertThat(postOnce("/api/sales/" + saleId + "/cancel", b.token(), Map.of("reason", "Not mine")).status()).isIn(403, 404);

        // In the database, every notification belongs to a person of the same business, and none of A's reached B.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications n JOIN users u ON u.id = n.user_id WHERE n.tenant_id <> u.tenant_id",
                Map.of(), Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND (title LIKE :p OR body LIKE :p)",
                Map.of("t", b.tenantId(), "p", "%" + probe + "%"), Long.class)).isZero();
    }

    private static String text(Res r) throws Exception {
        return r.raw().getResponse().getContentAsString();
    }
}
