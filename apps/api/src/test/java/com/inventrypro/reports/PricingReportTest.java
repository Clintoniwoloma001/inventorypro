package com.inventrypro.reports;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Prices added after goods were sold are used to show what those sales earned or lost, without changing the sales or the books. */
class PricingReportTest extends IntegrationTest {

    private long store;

    private void load(Business b, Map<String, Object> row) throws Exception {
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", store, "quantities", "ADD", "rows", List.of(row))), 200);
    }

    private long id(Business b, String name) throws Exception {
        return get("/api/catalog/products?q=" + name, b.token()).body().path("items").get(0).path("id").asLong();
    }

    private long sell(Business b, long product, int quantity, int price, Integer cost) throws Exception {
        Map<String, Object> line = new HashMap<>(Map.of("productId", product, "quantity", quantity, "unitPrice", price));
        if (cost != null) line.put("unitCost", cost);
        Res r = postOnce("/api/sales", b.token(), Map.of("warehouseId", store, "lines", List.of(line), "payments", List.of(Map.of("method", "CASH", "amount", price * quantity))));
        assertStatus(r, 200);
        return r.body().path("id").asLong();
    }

    private JsonNode report(String token) throws Exception {
        Res r = get("/api/reports/overview", token);
        assertStatus(r, 200);
        return r.body();
    }

    private static void is(JsonNode n, String field, String value) {
        assertThat(n.path(field).decimalValue()).as(field).isEqualByComparingTo(value);
    }

    private static JsonNode named(JsonNode list, String name) {
        for (JsonNode n : list) if (name.equals(n.path("name").asText())) return n;
        throw new AssertionError(name + " is not in " + list);
    }

    @Test
    void pricesAddedLaterShowWhatEarlierSalesEarnedOrLost() throws Exception {
        Business b = register("BUSINESS");
        store = get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
        load(b, Map.of("name", "Breaker", "quantity", "20", "category", "Breakers"));
        load(b, Map.of("name", "Cable", "quantity", "20", "category", "Cables"));
        long breaker = id(b, "Breaker"), cable = id(b, "Cable");
        long low = sell(b, breaker, 2, 4000, null);   // 8,000
        sell(b, breaker, 1, 7000, null);              // 7,000
        sell(b, breaker, 1, 5500, 3000);              // cost told at the sale
        sell(b, cable, 1, 900, null);

        // Nothing to compare with yet: unknown is reported as unknown, not as a loss.
        JsonNode t = report(b.token()).path("pricing").path("totals");
        assertThat(t.path("lossLines").asInt()).isZero();
        assertThat(t.path("noCostLines").asInt()).isEqualTo(3);
        is(t, "noCostSales", "15900");
        is(t, "netSales", "5500");
        is(t, "profit", "2500");
        assertThat(t.path("noListLines").asInt()).isEqualTo(4);

        // The owner adds both prices to the breaker.
        load(b, Map.of("name", "Breaker", "costPrice", "5000", "sellingPrice", "6000"));
        JsonNode r = report(b.token());
        t = r.path("pricing").path("totals");
        // 2 at 4,000 lost 2,000; 1 at 7,000 earned 2,000; the one with its own cost still earned 2,500.
        is(t, "loss", "2000");
        is(t, "lossCost", "10000");
        assertThat(t.path("lossLines").asInt()).isEqualTo(1);
        is(t, "profit", "2500");
        is(t, "netSales", "20500");
        is(t, "cost", "18000");
        is(t, "lateCost", "15000");
        is(t, "belowList", "4500");
        is(t, "aboveList", "1000");
        assertThat(t.path("noCostLines").asInt()).isEqualTo(1);

        JsonNode p = named(r.path("pricing").path("products"), "Breaker");
        is(p, "averagePrice", "5125");
        is(p, "averageCost", "4500");
        is(p, "lowestPrice", "4000");
        is(p, "highestPrice", "7000");
        is(named(r.path("pricing").path("categories"), "Breakers"), "profit", "2500");
        is(r.path("pricing").path("staff").get(0), "loss", "2000");
        JsonNode loss = r.path("pricing").path("losses");
        assertThat(loss.size()).isEqualTo(1);
        assertThat(loss.get(0).path("saleId").asLong()).isEqualTo(low);
        assertThat(loss.get(0).path("costAddedLater").asBoolean()).isTrue();

        // Every other profit figure tells the same story. The unknown cable counts as before.
        is(r.path("totals"), "grossProfit", "3400");
        is(r.path("totals"), "cost", "18000");
        is(r.path("totals"), "bargained", "4500");
        is(r.path("staff").get(0), "grossProfit", "3400");
        is(r.path("staff").get(0), "bargained", "4500");
        is(r.path("daily").get(0), "grossProfit", "3400");
        is(named(r.path("products"), "Breaker"), "grossProfit", "2500");
        JsonNode sale = get("/api/sales/" + low, b.token()).body();
        is(sale, "grossProfit", "-2000");
        assertThat(sale.has("lateCost")).isFalse();
        is(get("/api/dashboard", b.token()).body().path("salesMonth"), "grossProfit", "3400");

        // The sale and the books keep what was recorded.
        assertThat(jdbc.queryForObject("SELECT cost_total FROM sales WHERE id = :s", Map.of("s", low), BigDecimal.class)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id "
                + "WHERE l.tenant_id = :t AND a.system_key = 'COGS'", Map.of("t", b.tenantId()), BigDecimal.class)).isEqualByComparingTo("3000");

        // A cost recorded at a sale is never replaced by a later one.
        load(b, Map.of("name", "Breaker", "costPrice", "5500"));
        is(report(b.token()).path("pricing").path("totals"), "cost", "19500");

        // Cancelled sales leave the comparison.
        assertStatus(postOnce("/api/sales/" + low + "/cancel", b.token(), Map.of("reason", "Wrong item")), 200);
        assertThat(report(b.token()).path("pricing").path("totals").path("lossLines").asInt()).isZero();

        // Another business sees none of it.
        assertThat(report(register("BUSINESS").token()).path("pricing").path("products").size()).isZero();
    }

    @Test
    void someoneWhoMayNotSeeCostsGetsNoComparison() throws Exception {
        Business b = register("BUSINESS");
        JsonNode me = get("/api/auth/me", b.token()).body();
        Res role = post("/api/roles", b.token(), Map.of("name", "Sales reader", "permissions", List.of("reports.sales")));
        assertStatus(role, 200);
        String email = "reader-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        assertStatus(post("/api/users", b.token(), Map.of("fullName", "Reader", "email", email, "roleIds", List.of(role.body().path("id").asLong()), "allBranches", false,
                "branchIds", List.of(me.path("branches").get(0).path("id").asLong()), "temporaryPassword", "Temporary-Pass-2026!")), 200);
        String first = post("/api/auth/login", null, Map.of("email", email, "password", "Temporary-Pass-2026!")).body().path("accessToken").asText();
        assertStatus(post("/api/auth/password/change", first, Map.of("currentPassword", "Temporary-Pass-2026!", "newPassword", "Reader-Own-Pass-2026!")), 200);
        String token = post("/api/auth/login", null, Map.of("email", email, "password", "Reader-Own-Pass-2026!")).body().path("accessToken").asText();
        JsonNode r = report(token);
        assertThat(r.has("pricing")).isFalse();
        assertThat(r.path("totals").has("grossProfit")).isFalse();
    }
}
