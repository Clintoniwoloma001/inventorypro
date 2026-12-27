package com.inventrypro.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Every stock product is listed in the warehouse by itself, so it can be found and ordered before any has arrived. */
class WarehouseCatalogueTest extends IntegrationTest {

    private static JsonNode named(JsonNode list, String name) {
        for (JsonNode n : list) if (name.equals(n.path("name").asText())) return n;
        return null;
    }

    private void load(Business b, long shop, String name) throws Exception {
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", shop, "quantities", "ADD", "rows", List.of(Map.of("name", name, "category", "Breakers")))), 200);
    }

    @Test
    void everyProductIsInTheWarehouseWithoutBeingPutThere() throws Exception {
        Business b = register("BUSINESS");
        JsonNode me = get("/api/auth/me", b.token()).body();
        long shop = me.path("warehouses").get(0).path("id").asLong();
        load(b, shop, "Before");
        Res wh = post("/api/warehouses", b.token(), Map.of("branchId", me.path("branches").get(0).path("id").asLong(), "code", "WH-1", "name", "Central", "status", "ACTIVE", "kind", "WAREHOUSE"));
        assertStatus(wh, 200);
        long warehouse = wh.body().path("id").asLong();
        load(b, shop, "After");

        JsonNode stock = get("/api/warehouse/" + warehouse + "/stock", b.token()).body();
        for (String name : List.of("Before", "After")) {
            JsonNode p = named(stock.path("items"), name);
            assertThat(p).as(name).isNotNull();
            assertThat(p.path("quantity").asInt()).isZero();
            assertThat(p.path("status").asText()).isEqualTo("NONE");
            assertThat(p.has("heldBefore")).isFalse();
        }
        assertThat(stock.path("summary").path("products").asInt()).isEqualTo(2);
        assertThat(stock.path("summary").path("held").asInt()).isZero();
        assertThat(stock.path("summary").path("out").asInt()).isZero();
        assertThat(get("/api/warehouse/" + warehouse + "/stock?q=aft", b.token()).body().path("items").size()).isEqualTo(1);

        // Found for ordering, but not pushed into an order nobody asked for.
        assertThat(get("/api/inventory/reorder?warehouseId=" + warehouse, b.token()).body().size()).isZero();
        JsonNode all = get("/api/inventory/reorder?all=true&warehouseId=" + warehouse, b.token()).body();
        assertThat(all.size()).isEqualTo(2);
        assertThat(all.get(0).path("due").asBoolean()).isFalse();

        // Once a level is set it counts as short, and once stocked as in stock.
        long id = named(stock.path("items"), "Before").path("productId").asLong();
        assertStatus(put("/api/warehouse/levels/" + id, b.token(), Map.of("level", 5, "quantity", 20)), 200);
        assertThat(named(get("/api/warehouse/" + warehouse + "/stock", b.token()).body().path("items"), "Before").path("status").asText()).isEqualTo("OUT");
        assertThat(get("/api/inventory/reorder?warehouseId=" + warehouse, b.token()).body().get(0).path("due").asBoolean()).isTrue();
        assertStatus(postOnce("/api/inventory/opening", b.token(), Map.of("warehouseId", warehouse, "lines", List.of(Map.of("productId", id, "quantity", 30, "unitCost", 0)))), 200);
        stock = get("/api/warehouse/" + warehouse + "/stock", b.token()).body();
        assertThat(named(stock.path("items"), "Before").path("status").asText()).isEqualTo("OK");
        assertThat(stock.path("summary").path("held").asInt()).isEqualTo(1);
    }
}
