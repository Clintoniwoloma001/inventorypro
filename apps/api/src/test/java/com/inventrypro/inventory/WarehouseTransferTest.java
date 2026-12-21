package com.inventrypro.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The owner's warehouse: hidden from staff, goods sent to a shop and confirmed by the shop (shortfalls written off and
 * flagged), and bargaining at the till down to a product's lowest price, paid several ways.
 */
class WarehouseTransferTest extends IntegrationTest {

    @Test
    void goodsGoFromTheWarehouseToAShopAndStaffBargainWithinTheLowestPrice() throws Exception {
        Business b = register("BUSINESS");
        JsonNode me = get("/api/auth/me", b.token()).body();
        long branch = me.path("branches").get(0).path("id").asLong();
        long shop = me.path("warehouses").get(0).path("id").asLong();

        // The owner sets up a warehouse and stocks it.
        Res wh = post("/api/warehouses", b.token(), Map.of("branchId", branch, "code", "WH-1", "name", "Main Warehouse", "status", "ACTIVE", "kind", "WAREHOUSE"));
        assertStatus(wh, 200);
        long warehouse = wh.body().path("id").asLong();
        long unit = get("/api/catalog/units", b.token()).body().get(0).path("id").asLong();
        Map<String, Object> product = new HashMap<>();
        product.put("name", "Inverter 5kVA " + UUID.randomUUID().toString().substring(0, 6));
        product.put("baseUnitId", unit);
        product.put("purchasePrice", 600);
        product.put("sellingPrice", 1000);
        product.put("minPrice", 900);
        product.put("reorderLevel", 5);
        product.put("stocked", true);
        Res created = post("/api/catalog/products", b.token(), product);
        assertStatus(created, 200);
        long productId = created.body().path("id").asLong();
        assertStatus(postOnce("/api/inventory/opening", b.token(), Map.of("warehouseId", warehouse,
                "lines", List.of(Map.of("productId", productId, "quantity", 20, "unitCost", 600)))), 200);

        // Sales come from shops, never from the warehouse.
        Res fromWarehouse = postOnce("/api/sales", b.token(), Map.of("warehouseId", warehouse, "lines", List.of(Map.of("productId", productId, "quantity", 1)),
                "payments", List.of(Map.of("method", "CASH", "amount", 1000))));
        assertThat(fromWarehouse.code()).isEqualTo("NOT_A_SHOP");

        // 10 sent, 9 arrive: 9 enter the shop, 1 is written off, and the owner is alerted.
        Res sent = postOnce("/api/transfers/dispatch", b.token(), Map.of("fromWarehouseId", warehouse,
                "shops", List.of(Map.of("shopId", shop, "lines", List.of(Map.of("productId", productId, "quantity", 10))))));
        assertStatus(sent, 200);
        long transfer = sent.body().path("transfers").get(0).path("id").asLong();
        long line = get("/api/transfers/" + transfer, b.token()).body().path("lines").get(0).path("id").asLong();
        assertThat(onHand(b, warehouse, productId)).isEqualByComparingTo("10");
        assertThat(onHand(b, shop, productId)).isEqualByComparingTo("0");

        Res more = postOnce("/api/transfers/" + transfer + "/receive", b.token(), Map.of("lines", List.of(Map.of("lineId", line, "receivedQuantity", 11))));
        assertThat(more.code()).isEqualTo("MORE_THAN_SENT");
        assertStatus(postOnce("/api/transfers/" + transfer + "/receive", b.token(),
                Map.of("notes", "One box crushed", "lines", List.of(Map.of("lineId", line, "receivedQuantity", 9)))), 200);
        assertThat(onHand(b, shop, productId)).isEqualByComparingTo("9");
        assertThat(onHand(b, warehouse, productId)).isEqualByComparingTo("10");
        Map<String, Object> t = jdbc.queryForMap("SELECT status, total_value, received_value, shortage_value FROM stock_transfers WHERE id = :id", Map.of("id", transfer));
        assertThat(t.get("status")).isEqualTo("RECEIVED");
        assertThat((BigDecimal) t.get("shortage_value")).isEqualByComparingTo("600");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND action = 'FLAG_TRANSFER_SHORT'", Map.of("t", b.tenantId()), Long.class)).isEqualTo(1);
        // Goods in transit are cleared: what left the warehouse is in the shop or written off.
        assertThat(jdbc.queryForObject("""
                SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN journal_entries j ON j.id = l.journal_entry_id
                  JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                 WHERE l.tenant_id = :t AND a.system_key = 'INVENTORY_IN_TRANSIT'""", Map.of("t", b.tenantId()), BigDecimal.class)).isEqualByComparingTo("0");

        // A cashier at the shop: no warehouse anywhere, and bargaining down to the lowest price only.
        long cashierRole = 0;
        for (JsonNode r : get("/api/roles", b.token()).body().path("roles")) if ("CASHIER".equals(r.path("code").asText())) cashierRole = r.path("id").asLong();
        String email = "till-" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        assertStatus(post("/api/users", b.token(), Map.of("fullName", "Till One", "email", email, "roleIds", List.of(cashierRole), "allBranches", false,
                "branchIds", List.of(branch), "temporaryPassword", "Temporary-Pass-2026!")), 200);
        String first = post("/api/auth/login", null, Map.of("email", email, "password", "Temporary-Pass-2026!")).body().path("accessToken").asText();
        assertStatus(post("/api/auth/password/change", first, Map.of("currentPassword", "Temporary-Pass-2026!", "newPassword", "Cashier-Own-Pass-2026!")), 200);
        String cashier = post("/api/auth/login", null, Map.of("email", email, "password", "Cashier-Own-Pass-2026!")).body().path("accessToken").asText();

        assertThat(get("/api/warehouse/" + warehouse + "/stock", cashier).status()).isEqualTo(403);
        assertThat(get("/api/inventory/stock?warehouseId=" + warehouse, cashier).status()).isEqualTo(403);
        assertThat(get("/api/branches", cashier).raw().getResponse().getContentAsString()).doesNotContain("Main Warehouse");
        assertThat(get("/api/auth/me", cashier).body().path("hasWarehouse").asBoolean()).isTrue();
        assertThat(get("/api/auth/me", cashier).body().has("storageWarehouses")).isFalse();

        Res tooLow = postOnce("/api/sales", cashier, Map.of("warehouseId", shop, "lines", List.of(Map.of("productId", productId, "quantity", 1, "unitPrice", 850)),
                "payments", List.of(Map.of("method", "CASH", "amount", 850))));
        assertThat(tooLow.code()).isEqualTo("BELOW_LOWEST_PRICE");
        Res bargained = postOnce("/api/sales", cashier, Map.of("warehouseId", shop, "lines", List.of(Map.of("productId", productId, "quantity", 1, "unitPrice", 950)),
                "payments", List.of(Map.of("method", "CASH", "amount", 500), Map.of("method", "BANK_TRANSFER", "amount", 450)), "amountTendered", 1000));
        assertStatus(bargained, 200);
        long sale = bargained.body().path("id").asLong();
        Map<String, Object> sold = jdbc.queryForMap("SELECT unit_price, list_price FROM sale_lines WHERE sale_id = :s", Map.of("s", sale));
        assertThat((BigDecimal) sold.get("unit_price")).isEqualByComparingTo("950");
        assertThat((BigDecimal) sold.get("list_price")).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT change_given FROM sales WHERE id = :s", Map.of("s", sale), BigDecimal.class)).isEqualByComparingTo("500");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE sale_id = :s", Map.of("s", sale), Long.class)).isEqualTo(2);

        JsonNode report = get("/api/reports/overview", b.token()).body();
        assertThat(report.path("totals").path("bargained").decimalValue()).isEqualByComparingTo("50");
        assertThat(report.path("productsByQuantity").get(0).path("id").asLong()).isEqualTo(productId);
        assertThat(report.path("warehouse").path("units").decimalValue()).isEqualByComparingTo("10");
    }

    private BigDecimal onHand(Business b, long warehouseId, long productId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM stock_balances WHERE tenant_id = :t AND warehouse_id = :w AND product_id = :p",
                Map.of("t", b.tenantId(), "w", warehouseId, "p", productId), BigDecimal.class);
    }
}
