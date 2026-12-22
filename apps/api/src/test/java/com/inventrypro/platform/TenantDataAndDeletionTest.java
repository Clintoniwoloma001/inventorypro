package com.inventrypro.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Platform staff see a business's records, and a super administrator can delete a business without touching another. */
class TenantDataAndDeletionTest extends IntegrationTest {
    private static final List<String> SECTIONS = List.of("sales", "customers", "suppliers", "staff", "stock", "stock-outs", "warehouses", "transfers",
            "movements", "purchases", "payments", "expenses", "messages", "audit");

    /** A shop with 10 panels (cost 600, price 1,000), one customer, one credit sale of 2 and one message. Returns the sale. */
    private long trade(Business b) throws Exception {
        String t = b.token();
        JsonNode me = get("/api/auth/me", t).body();
        long store = me.path("warehouses").get(0).path("id").asLong();
        Map<String, Object> p = new HashMap<>(Map.of("name", "Solar panel", "baseUnitId", get("/api/catalog/units", t).body().get(0).path("id").asLong(),
                "purchasePrice", 600, "sellingPrice", 1000, "reorderLevel", 9, "reorderQuantity", 20, "stocked", true));
        p.putAll(Map.of("openingQuantity", 10, "openingUnitCost", 600, "openingWarehouseId", store));
        Res product = post("/api/catalog/products", t, p);
        assertStatus(product, 200);
        Res ada = post("/api/customers", t, Map.of("name", "Ada Obi", "phone", "08031234567", "creditLimit", 100000, "paymentTermsDays", 7));
        assertStatus(ada, 200);
        Res sale = postOnce("/api/sales", t, Map.of("warehouseId", store, "customerId", ada.body().path("id").asLong(), "channel", "INVOICE",
                "lines", List.of(Map.of("productId", product.body().path("id").asLong(), "quantity", 2))));
        assertThat(sale.status()).as(sale.body().toString()).isIn(200, 201);
        assertStatus(post("/api/whatsapp/messages", t, Map.of("customerId", ada.body().path("id").asLong(), "message", "Thank you")), 200);
        return sale.body().path("id").asLong();
    }

    @Test
    void administratorsSeeOneBusinessesFiguresAndRecords() throws Exception {
        Business b = register("BUSINESS");
        Business other = register("BUSINESS");
        long sale = trade(b);
        jdbc.update("""
                INSERT INTO whatsapp_messages (tenant_id, phone, body, provider, status, error, created_at, updated_at)
                VALUES (:t, '2348000000000', 'x', 'WAHA', 'FAILED', 'No WhatsApp', LOCALTIMESTAMP, LOCALTIMESTAMP)""", Map.of("t", b.tenantId()));
        String a = admin(), base = "/api/platform/tenants/" + b.tenantId();

        Res r = get(base + "/insights", a);
        assertStatus(r, 200);
        JsonNode i = r.body();
        assertThat(i.at("/sales/count").asInt()).isEqualTo(1);
        assertThat(i.at("/sales/total").decimalValue()).isEqualByComparingTo("2000");
        assertThat(i.at("/profitAndLoss/netProfit").decimalValue()).isEqualByComparingTo("800");
        assertThat(i.at("/balances/owedByCustomers").decimalValue()).isEqualByComparingTo("2000");
        assertThat(i.at("/stock/value").decimalValue()).isEqualByComparingTo("4800");
        assertThat(i.at("/stock/lowStock").asInt()).isEqualTo(1);
        assertThat(i.at("/whatsapp/sendRate").decimalValue()).isEqualByComparingTo(new BigDecimal("50"));
        assertThat(i.at("/whatsapp/failRate").decimalValue()).isEqualByComparingTo(new BigDecimal("50"));

        for (String s : SECTIONS) {
            for (String filter : List.of("", "?q=a&from=2026-01-01")) {
                assertStatus(get(base + "/data/" + s + filter, a), 200);
            }
            assertThat(get(base + "/data/" + s, b.token()).status()).as(s).isIn(401, 403);
        }
        assertThat(get(base + "/data/customers", a).body().at("/items/0/spent").decimalValue()).isEqualByComparingTo("2000");
        assertThat(get(base + "/data/messages", a).body().path("total").asInt()).isEqualTo(2);
        assertThat(get(base + "/data/staff", a).body().toString()).contains(b.email()).doesNotContainIgnoringCase("password");
        assertThat(get(base + "/sales/" + sale, a).body().path("lines")).hasSize(1);
        assertThat(get(base + "/data/audit?q=Opened the records", a).body().path("total").asInt()).as("visits are recorded once an hour").isEqualTo(1);
        assertThat(get(base + "/data/nothing", a).status()).isEqualTo(404);

        // The other business shows none of it.
        assertThat(get("/api/platform/tenants/" + other.tenantId() + "/data/customers", a).body().path("total").asInt()).isZero();
        assertThat(get("/api/platform/tenants/" + other.tenantId() + "/sales/" + sale, a).status()).isEqualTo(404);
    }

    @Test
    void deletingABusinessRemovesAllOfItAndNothingElse() throws Exception {
        Business gone = register("BUSINESS");
        Business stays = register("BUSINESS");
        trade(gone);
        trade(stays);
        String a = admin(), path = "/api/platform/tenants/" + gone.tenantId() + "/delete";
        String name = jdbc.queryForObject("SELECT name FROM tenants WHERE id = :id", Map.of("id", gone.tenantId()), String.class);
        Map<String, Long> before = rows(stays.tenantId());

        assertThat(post(path, gone.token(), Map.of("confirmName", name, "reason", "Not mine to do")).status()).isIn(401, 403);
        assertThat(post(path, a, Map.of("confirmName", "Something else", "reason", "Closed down")).code()).isEqualTo("NAME_MISMATCH");
        assertThat(rows(gone.tenantId()).get("sales")).isEqualTo(1);

        assertStatus(post(path, a, Map.of("confirmName", name, "reason", "Closed down")), 200);
        assertThat(rows(gone.tenantId())).allSatisfy((table, n) -> assertThat(n).as(table).isZero());
        assertThat(rows(stays.tenantId())).isEqualTo(before);
        assertThat(get("/api/platform/tenants/" + gone.tenantId(), a).status()).isEqualTo(404);
        assertThat(get("/api/auth/me", gone.token()).status()).isEqualTo(401);
        assertStatus(get("/api/auth/me", stays.token()), 200);
        assertThat(get("/api/platform/audit-logs?q=Permanently deleted business " + name, a).body().at("/items/0/summary").asText()).contains(gone.email(), "Closed down");

        // The ledgers and logs are as locked as before for everyone else.
        for (String t : List.of("audit_logs", "journal_lines", "stock_movements")) {
            assertThatThrownBy(() -> jdbc.update("DELETE FROM " + t + " WHERE tenant_id = :t", Map.of("t", stays.tenantId()))).isInstanceOf(DataAccessException.class);
        }
    }

    private Map<String, Long> rows(long tenant) {
        Map<String, Long> out = new HashMap<>();
        for (String t : jdbc.queryForList("""
                SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
                 WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id' AND t.table_type = 'BASE TABLE' AND c.table_name <> 'platform_audit_logs'""", Map.of(), String.class)) {
            out.put(t, jdbc.queryForObject("SELECT COUNT(*) FROM " + t + " WHERE tenant_id = :t", Map.of("t", tenant), Long.class));
        }
        return out;
    }
}
