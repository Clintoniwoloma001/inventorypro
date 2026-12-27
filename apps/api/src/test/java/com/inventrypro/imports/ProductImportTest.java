package com.inventrypro.imports;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The owner and platform staff import lists; stock, the books and the activity log stay in step. */
class ProductImportTest extends IntegrationTest {
    private long store(Business b) throws Exception {
        return get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
    }

    private static Map<String, Object> list(long store, String how, List<Map<String, String>> rows) {
        return Map.of("warehouseId", store, "quantities", how, "rows", rows);
    }

    private JsonNode product(Business b, String name) throws Exception {
        for (JsonNode p : get("/api/catalog/products?q=" + name, b.token()).body().path("items")) if (p.path("name").asText().equals(name)) return p;
        throw new AssertionError("No product " + name);
    }

    @Test
    void theOwnerImportsThenCorrectsByCount() throws Exception {
        Business b = register("BUSINESS");
        long store = store(b);
        List<Map<String, String>> rows = new ArrayList<>(List.of(
                Map.of("name", "Rice 50kg", "quantity", "10 bags", "costPrice", "45,000", "sellingPrice", "₦52,000", "unit", "Bag", "category", "Food"),
                Map.of("name", "Beans", "quantity", "5", "costPrice", "30000", "sellingPrice", "35000", "category", "food"),
                Map.of("name", "rice  50KG", "quantity", "1", "sellingPrice", "1"),
                Map.of("name", "Garri", "quantity", "3"),
                Map.of("name", "Oil", "quantity", "lots", "sellingPrice", "100")));
        JsonNode checked = post("/api/catalog/import/check", b.token(), list(store, "ADD", rows)).body();
        assertThat(checked.findValuesAsText("status")).containsExactly("NEW", "NEW", "ERROR", "NEW", "ERROR");
        assertThat(checked.get(2).path("message").asText()).isEqualTo("Same product as row 1");

        String key = UUID.randomUUID().toString();
        for (int twice = 0; twice < 2; twice++) {   // a double tap saves once
            Res r = call("POST", "/api/catalog/import", b.token(), list(store, "ADD", rows), key);
            assertStatus(r, 200);
            assertThat(r.body().path("created").asInt()).isEqualTo(3);
            assertThat(r.body().path("skipped").asInt()).isEqualTo(2);
        }
        JsonNode rice = product(b, "Rice 50kg");
        assertThat(rice.path("onHand").asInt()).isEqualTo(10);
        assertThat(rice.path("stockValue").decimalValue()).isEqualByComparingTo("450000");
        assertThat(rice.path("categoryName").asText()).isEqualTo("Food");
        assertThat(product(b, "Beans").path("categoryId")).isEqualTo(rice.path("categoryId"));

        // Counted: 8 bags. Added: 2 more beans, at a new price.
        assertStatus(postOnce("/api/catalog/import", b.token(), list(store, "SET", List.of(Map.of("name", "RICE 50kg", "quantity", "8")))), 200);
        assertThat(product(b, "Rice 50kg").path("onHand").asInt()).isEqualTo(8);
        assertThat(product(b, "Rice 50kg").path("sellingPrice").decimalValue()).isEqualByComparingTo("52000");
        assertStatus(postOnce("/api/catalog/import", b.token(), list(store, "ADD", List.of(Map.of("name", "Beans", "quantity", "2", "sellingPrice", "36,000")))), 200);
        assertThat(product(b, "Beans").path("onHand").asInt()).isEqualTo(7);
        assertThat(product(b, "Beans").path("sellingPrice").decimalValue()).isEqualByComparingTo("36000");
        assertThat(get("/api/accounting/trial-balance", b.token()).body().toString()).doesNotContain("\"balanced\":false");
        assertThat(postOnce("/api/catalog/import", b.token(), list(store, "ADD", List.of(Map.of("name", "Oil", "quantity", "lots")))).code()).isEqualTo("NOTHING_TO_IMPORT");
    }

    @Test
    void platformStaffImportForABusinessAndBothLogsShowIt() throws Exception {
        Business b = register("BUSINESS");
        Business other = register("BUSINESS");
        String a = admin(), base = "/api/platform/tenants/" + b.tenantId() + "/import";
        long store = get(base + "/stores", a).body().get(0).path("id").asLong();
        assertThat(store).isEqualTo(store(b));

        var upload = MockMvcRequestBuilders.multipart(base + "/file").file(new MockMultipartFile("file", "list.csv", "text/csv", "Name,Qty,Price\nFan,4,9000".getBytes()))
                .header("Authorization", "Bearer " + a).header("X-Requested-With", "XMLHttpRequest");
        assertThat(mvc.perform(upload).andReturn().getResponse().getContentAsString()).contains("[\"Fan\",\"4\",\"9000\"]");

        List<Map<String, String>> rows = List.of(Map.of("name", "Fan", "quantity", "4", "sellingPrice", "9000", "costPrice", "7000"));
        assertStatus(post(base + "/check", a, list(store, "ADD", rows)), 200);
        Res r = postOnce(base, a, list(store, "ADD", rows));
        assertStatus(r, 200);
        assertThat(product(b, "Fan").path("onHand").asInt()).isEqualTo(4);
        assertThat(get("/api/audit-logs?q=Imported a product list", b.token()).body().at("/items/0/actorType").asText()).isEqualTo("PLATFORM_SUPPORT");
        assertThat(get("/api/platform/audit-logs?q=TENANT_PRODUCTS_IMPORTED", a).body().path("total").asInt()).isPositive();

        // The administrator is still only an administrator afterwards, and cannot use one business's store for another.
        assertThat(get("/api/catalog/products", a).status()).isIn(401, 403);
        assertThat(postOnce("/api/platform/tenants/" + other.tenantId() + "/import", a, list(store, "ADD", rows)).status()).isEqualTo(404);
        assertThat(postOnce(base, b.token(), list(store, "ADD", rows)).status()).isIn(401, 403);
    }
}
