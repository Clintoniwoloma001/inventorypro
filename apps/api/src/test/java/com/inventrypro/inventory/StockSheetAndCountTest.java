package com.inventrypro.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Quantities and re-order levels for the shop and the warehouse on one sheet, and counting either of them. */
class StockSheetAndCountTest extends IntegrationTest {
    private record Shop(Business b, long shop, long warehouse, long cable, long breaker) {}

    private Shop open() throws Exception {
        Business b = register("BUSINESS");
        JsonNode me = get("/api/auth/me", b.token()).body();
        long shop = me.path("warehouses").get(0).path("id").asLong();
        Res wh = post("/api/warehouses", b.token(), Map.of("branchId", me.path("branches").get(0).path("id").asLong(), "code", "WH-1", "name", "Central", "status", "ACTIVE", "kind", "WAREHOUSE"));
        assertStatus(wh, 200);
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", shop, "quantities", "ADD",
                "rows", List.of(Map.of("name", "Cable", "costPrice", "100"), Map.of("name", "Breaker", "costPrice", "50")))), 200);
        long warehouse = wh.body().path("id").asLong();
        JsonNode items = get("/api/inventory/setup?shopId=" + shop + "&warehouseId=" + warehouse, b.token()).body().path("items");
        assertThat(items.size()).isEqualTo(2);
        return new Shop(b, shop, warehouse, items.get(1).path("productId").asLong(), items.get(0).path("productId").asLong());
    }

    private static Map<String, Object> line(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private Res save(Shop s, Map<String, Object> line) throws Exception {
        return postOnce("/api/inventory/setup", s.b().token(), Map.of("shopId", s.shop(), "warehouseId", s.warehouse(), "lines", List.of(line)));
    }

    private JsonNode row(Shop s, long product) throws Exception {
        for (JsonNode n : get("/api/inventory/setup?shopId=" + s.shop() + "&warehouseId=" + s.warehouse(), s.b().token()).body().path("items")) if (n.path("productId").asLong() == product) return n;
        throw new AssertionError("Product not on the sheet");
    }

    private double ledgerBalance(Shop s) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :t AND a.system_key = 'INVENTORY'",
                Map.of("t", s.b().tenantId()), Double.class);
    }

    private double stockValue(Shop s) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(total_value), 0) FROM stock_balances WHERE tenant_id = :t", Map.of("t", s.b().tenantId()), Double.class);
    }

    @Test
    void oneSaveSetsQuantitiesAndLevelsInBothPlaces() throws Exception {
        Shop s = open();
        Res r = save(s, line("productId", s.cable(), "shopQuantity", 20, "shopBefore", 0, "shopLevel", 5, "warehouseQuantity", 200, "warehouseBefore", 0, "warehouseLevel", 50));
        assertStatus(r, 200);
        assertThat(r.body().path("stock").asInt()).isEqualTo(2);
        assertThat(r.body().path("levels").asInt()).isEqualTo(1);
        JsonNode row = row(s, s.cable());
        assertThat(row.path("shopQuantity").asInt()).isEqualTo(20);
        assertThat(row.path("shopLevel").asInt()).isEqualTo(5);
        assertThat(row.path("warehouseQuantity").asInt()).isEqualTo(200);
        assertThat(row.path("warehouseLevel").asInt()).isEqualTo(50);
        // First stock comes in at the cost price, and the books agree with the shelves.
        assertThat(stockValue(s)).isEqualTo(22000);
        assertThat(ledgerBalance(s)).isEqualTo(22000);

        // A later figure is what is there now, not an addition; untouched figures stay.
        assertStatus(save(s, line("productId", s.cable(), "warehouseQuantity", 180, "warehouseBefore", 200)), 200);
        row = row(s, s.cable());
        assertThat(row.path("warehouseQuantity").asInt()).isEqualTo(180);
        assertThat(row.path("shopQuantity").asInt()).isEqualTo(20);
        assertThat(row.path("warehouseLevel").asInt()).isEqualTo(50);
        assertThat(ledgerBalance(s)).isEqualTo(20000);
        // 0 clears a level.
        assertStatus(save(s, line("productId", s.cable(), "warehouseLevel", 0, "shopLevel", 0)), 200);
        assertThat(row(s, s.cable()).path("warehouseLevel").asInt()).isZero();
        assertThat(row(s, s.cable()).path("shopLevel").asInt()).isZero();
    }

    @Test
    void anOldSheetCannotUndoWhatHappenedSince() throws Exception {
        Shop s = open();
        assertStatus(save(s, line("productId", s.cable(), "shopQuantity", 20, "shopBefore", 0)), 200);
        Res stale = save(s, line("productId", s.cable(), "shopQuantity", 30, "shopBefore", 0, "shopLevel", 9));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.code()).isEqualTo("STOCK_CHANGED");
        assertThat(row(s, s.cable()).path("shopQuantity").asInt()).isEqualTo(20);
        assertThat(row(s, s.cable()).path("shopLevel").asInt()).isZero();
    }

    @Test
    void aWarehouseCountFindsTheDifferencesAndCorrectsThem() throws Exception {
        Shop s = open();
        assertStatus(save(s, line("productId", s.cable(), "warehouseQuantity", 100, "warehouseBefore", 0)), 200);
        Res started = post("/api/inventory/counts", s.b().token(), Map.of("warehouseId", s.warehouse()));
        assertStatus(started, 200);
        long id = started.body().path("id").asLong();
        assertThat(started.body().path("lines").size()).isEqualTo(2);
        assertThat(post("/api/inventory/counts", s.b().token(), Map.of("warehouseId", s.warehouse())).code()).isEqualTo("COUNT_OPEN");
        assertThat(post("/api/inventory/counts/" + id + "/approve", s.b().token(), null).code()).isEqualTo("NOTHING_COUNTED");

        Res counted = put("/api/inventory/counts/" + id + "/lines", s.b().token(), Map.of("lines", List.of(line("productId", s.cable(), "quantity", 97, "notes", "3 missing"), line("productId", s.breaker(), "quantity", 4))));
        assertStatus(counted, 200);
        assertThat(counted.body().path("summary").path("short").asInt()).isEqualTo(1);
        assertThat(counted.body().path("summary").path("over").asInt()).isEqualTo(1);
        assertThat(counted.body().path("summary").path("missingValue").asInt()).isEqualTo(300);
        assertThat(row(s, s.cable()).path("warehouseQuantity").asInt()).as("nothing moves until it is finished").isEqualTo(100);

        // Ten leave for the shop after the cable was counted: the count corrects the 3 missing, not the 10 that left.
        assertStatus(postOnce("/api/transfers/dispatch", s.b().token(), Map.of("fromWarehouseId", s.warehouse(), "shops", List.of(Map.of("shopId", s.shop(), "lines", List.of(Map.of("productId", s.cable(), "quantity", 10)))))), 200);
        Res done = post("/api/inventory/counts/" + id + "/approve", s.b().token(), null);
        assertStatus(done, 200);
        assertThat(done.body().path("status").asText()).isEqualTo("APPROVED");
        assertThat(row(s, s.cable()).path("warehouseQuantity").asInt()).isEqualTo(87);
        assertThat(row(s, s.breaker()).path("warehouseQuantity").asInt()).isEqualTo(4);
        assertThat(post("/api/inventory/counts/" + id + "/approve", s.b().token(), null).status()).isEqualTo(409);
        assertThat(get("/api/inventory/counts?warehouseId=" + s.warehouse(), s.b().token()).body().path("items").get(0).path("different").asInt()).isEqualTo(2);
        // Another business sees none of it.
        Business other = register("BUSINESS");
        assertThat(get("/api/inventory/counts/" + id, other.token()).status()).isEqualTo(404);
        assertThat(get("/api/inventory/setup?shopId=" + s.shop(), other.token()).status()).isEqualTo(404);
        assertThat(postOnce("/api/inventory/setup", other.token(), Map.of("lines", List.of(line("productId", s.cable(), "shopLevel", 3)))).status()).isEqualTo(404);
    }
}
