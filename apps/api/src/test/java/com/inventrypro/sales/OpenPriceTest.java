package com.inventrypro.sales;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Products with no price yet: the seller says what they sold for, and may say what they cost. Stock and the books stay in step. */
class OpenPriceTest extends IntegrationTest {

    private long store(Business b) throws Exception {
        return get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
    }

    private JsonNode product(Business b, String name) throws Exception {
        return get("/api/catalog/products?q=" + name, b.token()).body().path("items").get(0);
    }

    private String cashier(Business b) throws Exception {
        JsonNode me = get("/api/auth/me", b.token()).body();
        long role = 0;
        for (JsonNode r : get("/api/roles", b.token()).body().path("roles")) if ("CASHIER".equals(r.path("code").asText())) role = r.path("id").asLong();
        String email = "till-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        assertStatus(post("/api/users", b.token(), Map.of("fullName", "Till One", "email", email, "roleIds", List.of(role), "allBranches", false,
                "branchIds", List.of(me.path("branches").get(0).path("id").asLong()), "temporaryPassword", "Temporary-Pass-2026!")), 200);
        String first = post("/api/auth/login", null, Map.of("email", email, "password", "Temporary-Pass-2026!")).body().path("accessToken").asText();
        assertStatus(post("/api/auth/password/change", first, Map.of("currentPassword", "Temporary-Pass-2026!", "newPassword", "Cashier-Own-Pass-2026!")), 200);
        return post("/api/auth/login", null, Map.of("email", email, "password", "Cashier-Own-Pass-2026!")).body().path("accessToken").asText();
    }

    private Res sell(String token, long store, Map<String, Object> line, int paid) throws Exception {
        return postOnce("/api/sales", token, Map.of("warehouseId", store, "lines", List.of(line), "payments", List.of(Map.of("method", "CASH", "amount", paid))));
    }

    private BigDecimal ledger(Business b, String account) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id "
                + "WHERE l.tenant_id = :t AND a.system_key = :k", Map.of("t", b.tenantId(), "k", account), BigDecimal.class);
    }

    private void stockAgreesWithTheBooks(Business b) {
        assertThat(ledger(b, "INVENTORY")).isEqualByComparingTo(jdbc.queryForObject("SELECT COALESCE(SUM(total_value), 0) FROM stock_balances WHERE tenant_id = :t",
                Map.of("t", b.tenantId()), BigDecimal.class));
    }

    private BigDecimal cost(long sale) {
        return jdbc.queryForObject("SELECT cost_total FROM sales WHERE id = :s", Map.of("s", sale), BigDecimal.class);
    }

    @Test
    void aProductWithNoPriceSellsAtThePriceTypedAndTheCostIsOptional() throws Exception {
        Business b = register("BUSINESS");
        long store = store(b);
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", store, "quantities", "ADD", "rows",
                List.of(Map.of("name", "Breaker", "quantity", "10", "category", "Breakers"), Map.of("name", "Cable", "category", "Cables")))), 200);
        long id = product(b, "Breaker").path("id").asLong();
        String till = cashier(b);
        JsonNode seen = get("/api/catalog/products?q=Breaker", till).body().path("items").get(0);
        assertThat(seen.path("needsCost").asBoolean()).isTrue();
        assertThat(seen.has("purchasePrice")).isFalse();

        assertThat(sell(till, store, Map.of("productId", id, "quantity", 1), 0 + 1).code()).isEqualTo("PRICE_REQUIRED");
        assertThat(sell(till, store, Map.of("productId", id, "quantity", 1, "unitPrice", 0), 1).code()).isEqualTo("PRICE_REQUIRED");

        // Without a cost.
        Res plain = sell(till, store, Map.of("productId", id, "quantity", 1, "unitPrice", 4500), 4500);
        assertStatus(plain, 200);
        JsonNode receipt = get("/api/sales/" + plain.body().path("id").asLong(), till).body();
        assertThat(receipt.path("lines").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("4500");
        assertThat(receipt.path("total").decimalValue()).isEqualByComparingTo("4500");
        assertThat(cost(plain.body().path("id").asLong())).isEqualByComparingTo("0");

        // With one: profit is right, and the value of the stock is untouched.
        Res costed = sell(till, store, Map.of("productId", id, "quantity", 2, "unitPrice", 5000, "unitCost", 3000), 10000);
        assertStatus(costed, 200);
        long sale = costed.body().path("id").asLong();
        assertThat(cost(sale)).isEqualByComparingTo("6000");
        assertThat(ledger(b, "COGS")).isEqualByComparingTo("6000");
        stockAgreesWithTheBooks(b);

        // Cancelling puts back what left, and nothing more.
        assertStatus(postOnce("/api/sales/" + sale + "/cancel", b.token(), Map.of("reason", "Wrong item")), 200);
        assertThat(ledger(b, "COGS")).isEqualByComparingTo("0");
        assertThat(product(b, "Breaker").path("onHand").asInt()).isEqualTo(9);
        stockAgreesWithTheBooks(b);

        // The owner adds prices later: the listed price applies, bargaining still works, and the cost price is used for stock counted before it was known.
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", store, "quantities", "ADD", "rows",
                List.of(Map.of("name", "Breaker", "sellingPrice", "6000", "costPrice", "3500")))), 200);
        assertThat(product(b, "Breaker").path("needsCost").asBoolean()).isFalse();
        Res listed = sell(till, store, Map.of("productId", id, "quantity", 1, "unitCost", 1), 6000);
        assertStatus(listed, 200);
        assertThat(cost(listed.body().path("id").asLong())).isEqualByComparingTo("3500");
        for (int price : new int[] {5200, 7000}) {
            Res agreed = sell(till, store, Map.of("productId", id, "quantity", 1, "unitPrice", price), price);
            assertStatus(agreed, 200);
            assertThat(get("/api/sales/" + agreed.body().path("id").asLong(), till).body().path("lines").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo(String.valueOf(price));
        }
        stockAgreesWithTheBooks(b);
        assertThat(get("/api/accounting/trial-balance", b.token()).body().toString()).doesNotContain("\"balanced\":false");
    }

    @Test
    void aProductWithNoPriceCannotBeOfferedOnline() throws Exception {
        Business b = register("BUSINESS");
        long store = store(b);
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", store, "quantities", "ADD", "rows", List.of(Map.of("name", "Fuse", "quantity", "5")))), 200);
        assertStatus(put("/api/online-orders/account", b.token(), Map.of("bankName", "Test Bank", "accountName", "Shop Ltd", "accountNumber", "0123456789")), 200);
        Res r = post("/api/whatsapp/messages", b.token(), Map.of("phone", "08030000001", "message", "New", "productIds", List.of(product(b, "Fuse").path("id").asLong()), "warehouseId", store));
        assertThat(r.code()).isEqualTo("PRODUCT_NOT_SOLD_ONLINE");
    }
}
