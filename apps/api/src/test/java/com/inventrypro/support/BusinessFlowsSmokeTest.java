package com.inventrypro.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.alerts.AlertService;
import com.inventrypro.billing.SubscriptionService;
import com.inventrypro.common.Clock;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.notification.PushService;
import com.inventrypro.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One business doing a bit of everything, then every screen's data and every background job, so that SQL that only
 * PostgreSQL rejects (a query no other test happens to run) fails here rather than in production.
 */
class BusinessFlowsSmokeTest extends IntegrationTest {
    @Autowired AlertService alerts;
    @Autowired SubscriptionService subscriptions;
    @Autowired PushService pushes;
    @Autowired EmailOutbox outbox;

    @Test
    void aDayOfTradingThenEveryScreenAndJob() throws Exception {
        Business b = register("BUSINESS");
        String t = b.token();
        JsonNode me = get("/api/auth/me", t).body();
        long store = me.path("warehouses").get(0).path("id").asLong();
        long branch = me.path("branches").get(0).path("id").asLong();
        long unit = get("/api/catalog/units", t).body().get(0).path("id").asLong();
        String today = LocalDate.now().toString();
        String monthAgo = LocalDate.now().minusDays(30).toString();

        long panel = product(t, "Solar panel 200W", unit, store, 50, 600, 1000, 5);
        long battery = product(t, "Battery 100Ah", unit, store, 3, 900, 1500, 10);   // low stock

        long supplier = id(post("/api/suppliers", t, Map.of("name", "Lagos Solar Supplies", "phone", "08030000000", "paymentTermsDays", 30, "status", "ACTIVE")));
        Map<String, Object> customer = new HashMap<>(Map.of("name", "Ada Obi", "phone", "08031234567", "creditLimit", 100000, "paymentTermsDays", 7));
        long ada = id(post("/api/customers", t, customer));
        JsonNode cash = get("/api/accounting/money-accounts", t).body().get(0);
        long cashAccount = cash.path("id").asLong(), cashLedger = cash.path("glAccountId").asLong();

        // Buying: order, approve, receive, bill, pay.
        long order = id(postOnce("/api/purchases/orders", t, Map.of("supplierId", supplier, "warehouseId", store, "approve", true,
                "lines", List.of(Map.of("productId", battery, "quantity", 10, "unitPrice", 850)))));
        long orderLine = get("/api/purchases/orders/" + order, t).body().path("lines").get(0).path("id").asLong();
        id(postOnce("/api/purchases/orders/" + order + "/receipts", t, Map.of("deliveryNoteNo", "DN-1", "lines", List.of(Map.of("orderLineId", orderLine, "quantity", 10)))));
        id(postOnce("/api/purchases/orders/" + order + "/bills", t, Map.of("supplierInvoiceNo", "SUP-INV-1", "dueDate", today,
                "lines", List.of(Map.of("orderLineId", orderLine, "quantity", 10, "unitPrice", 850)))));
        id(postOnce("/api/suppliers/" + supplier + "/payments", t, Map.of("amount", 3000, "method", "CASH", "moneyAccountId", cashAccount)));

        // Selling: a cash sale at the till, an invoice on credit, payments against both, a cancellation.
        long cashSale = id(postOnce("/api/sales", t, Map.of("warehouseId", store, "lines", List.of(Map.of("productId", panel, "quantity", 2)),
                "payments", List.of(Map.of("method", "CASH", "amount", 2000)))));
        long invoice = id(postOnce("/api/sales", t, Map.of("warehouseId", store, "customerId", ada, "channel", "INVOICE", "dueDate", today,
                "lines", List.of(Map.of("productId", panel, "quantity", 3), Map.of("productId", battery, "quantity", 1)))));
        // The app refuses a due date in the past, so age the debt here for the overdue alerts and reports.
        assertThat(jdbc.update("UPDATE open_items SET due_date = due_date - 30 WHERE tenant_id = :t AND customer_id = :c", Map.of("t", b.tenantId(), "c", ada))).isPositive();
        id(postOnce("/api/sales/" + invoice + "/payments", t, Map.of("amount", 500, "method", "BANK_TRANSFER", "moneyAccountId", cashAccount)));
        id(postOnce("/api/customers/" + ada + "/payments", t, Map.of("amount", 1000, "method", "CASH", "moneyAccountId", cashAccount)));
        long refunded = id(postOnce("/api/sales", t, Map.of("warehouseId", store, "lines", List.of(Map.of("productId", panel, "quantity", 1)),
                "payments", List.of(Map.of("method", "CASH", "amount", 1000)))));
        id(postOnce("/api/sales/" + refunded + "/cancel", t, Map.of("reason", "Customer changed their mind")));

        // Stock and money.
        id(postOnce("/api/inventory/adjustments", t, Map.of("warehouseId", store, "reason", "DAMAGE", "lines", List.of(Map.of("productId", panel, "quantity", -1)))));
        JsonNode accounts = get("/api/accounting/accounts", t).body();
        long expenseAccount = first(accounts, "EXPENSE"), equity = first(accounts, "EQUITY");
        long expense = id(postOnce("/api/accounting/expenses", t, Map.of("expenseAccountId", expenseAccount, "description", "Diesel for the generator",
                "amount", 1500, "moneyAccountId", cashAccount, "payee", "Filling station")));
        long journal = id(postOnce("/api/accounting/journals", t, Map.of("memo", "Owner's top-up", "lines", List.of(
                Map.of("accountId", expenseAccount, "debit", 100), Map.of("accountId", equity, "credit", 100)))));
        id(postOnce("/api/accounting/journals/" + journal + "/reverse", t, Map.of("reason", "Posted twice")));
        id(postOnce("/api/accounting/expenses/" + expense + "/reverse", t, Map.of("reason", "Wrong account")));
        // The cash sales above opened a till by themselves: close that one with what it expects before opening another.
        JsonNode auto = get("/api/tills/current?branchId=" + branch, t).body();
        assertThat(auto.path("open").asBoolean()).isTrue();
        assertStatus(post("/api/tills/" + auto.path("id").asLong() + "/close", t, Map.of("countedCash", auto.path("expectedCash").decimalValue().max(java.math.BigDecimal.ZERO))), 200);
        long till = post("/api/tills", t, Map.of("branchId", branch, "openingFloat", 5000)).body().path("id").asLong();
        assertThat(till).isPositive();
        assertStatus(post("/api/tills/" + till + "/close", t, Map.of("countedCash", 5000, "notes", "Balanced")), 200);

        // Every background job, for this business and across all of them.
        TenantContext.runAs(b.tenantId(), alerts::scan);
        TenantContext.runAs(b.tenantId(), () -> subscriptions.advance(Clock.now()));
        subscriptions.reconcileStalePayments();
        pushes.sendDue();
        outbox.sendDue();

        // Every screen's data, with and without its filters.
        List<String> paths = new ArrayList<>(List.of(
                "/api/auth/me", "/api/auth/sessions", "/api/organisation", "/api/branches", "/api/users", "/api/roles", "/api/employees",
                "/api/dashboard", "/api/alerts", "/api/billing", "/api/document-settings",
                "/api/notifications?page=0&size=20", "/api/notifications/preferences", "/api/notifications/push/devices", "/api/notifications/push/key",
                "/api/audit-logs", "/api/audit-logs?q=sale&area=SALES&signIns=false&from=" + monthAgo + "&to=" + today, "/api/audit-logs?signIns=true",
                "/api/audit-logs?userId=" + me.path("user").path("id").asLong() + "&branchId=" + branch, "/api/audit-logs/people",
                "/api/catalog/products", "/api/catalog/products?q=solar&status=ACTIVE&warehouseId=" + store + "&stock=low",
                "/api/catalog/products/" + panel,
                "/api/catalog/categories", "/api/catalog/units", "/api/catalog/tax-codes",
                "/api/inventory/stock?warehouseId=" + store, "/api/inventory/stock?warehouseId=" + store + "&q=bat&filter=low",
                "/api/inventory/stock?warehouseId=" + store + "&filter=out", "/api/inventory/stock?warehouseId=" + store + "&filter=attention",
                "/api/inventory/summary?warehouseId=" + store, "/api/inventory/movements", "/api/inventory/movements?productId=" + panel + "&warehouseId=" + store
                        + "&from=" + monthAgo + "&to=" + today, "/api/inventory/adjustments", "/api/inventory/reorder?warehouseId=" + store,
                "/api/inventory/reorder?warehouseId=" + store + "&all=true", "/api/transfers",
                "/api/customers", "/api/customers?q=ada&status=ACTIVE&owing=true", "/api/customers/" + ada, "/api/customer-categories",
                "/api/suppliers", "/api/suppliers?q=lagos&status=ACTIVE", "/api/suppliers/" + supplier,
                "/api/payments", "/api/payments?kind=RECEIPT&customerId=" + ada, "/api/payments?supplierId=" + supplier,
                "/api/sales", "/api/sales?q=INV&status=PAID&customerId=" + ada + "&channel=INVOICE&from=" + monthAgo + "&to=" + today,
                "/api/sales/" + cashSale, "/api/sales/" + invoice, "/api/sales/" + refunded,
                "/api/tills", "/api/tills?status=CLOSED&branchId=" + branch + "&from=" + monthAgo + "&to=" + today, "/api/tills/current?branchId=" + branch,
                "/api/purchases/orders", "/api/purchases/orders?q=PO&status=RECEIVED&supplierId=" + supplier, "/api/purchases/orders/" + order,
                "/api/accounting/accounts", "/api/accounting/accounts?asOf=" + today, "/api/accounting/accounts/" + expenseAccount + "/ledger",
                "/api/accounting/accounts/" + cashLedger + "/ledger?from=" + monthAgo + "&to=" + today,
                "/api/accounting/journals", "/api/accounting/journals?q=top&source=MANUAL&accountId=" + expenseAccount + "&from=" + monthAgo + "&to=" + today,
                "/api/accounting/journals/" + journal, "/api/accounting/trial-balance", "/api/accounting/trial-balance?asOf=" + today,
                "/api/accounting/profit-and-loss", "/api/accounting/profit-and-loss?from=" + monthAgo + "&to=" + today,
                "/api/accounting/balance-sheet", "/api/accounting/balance-sheet?asOf=" + today, "/api/accounting/periods",
                "/api/accounting/money-accounts", "/api/accounting/expenses", "/api/accounting/expenses?q=diesel&from=" + monthAgo + "&to=" + today,
                "/api/reports/overview", "/api/reports/overview?from=" + monthAgo + "&to=" + today + "&branchId=" + branch,
                "/api/whatsapp/settings", "/api/whatsapp/messages", "/api/whatsapp/campaigns",
                "/api/documents/sales/" + invoice + "/invoice", "/api/documents/sales/" + cashSale + "/receipt", "/api/documents/purchase-orders/" + order));
        List<String> failures = new ArrayList<>();
        for (String p : paths) {
            Res r = get(p, t);
            if (r.status() != 200) failures.add(p + " -> " + r.status() + " " + r.body());
        }
        assertThat(failures).as("screens that failed").isEmpty();
        assertThat(get("/api/catalog/products/lookup?code=NOPE&warehouseId=" + store, t).status()).isEqualTo(404);

        // The cancelled sale and the reversals left the books balanced.
        JsonNode tb = get("/api/accounting/trial-balance", t).body();
        assertThat(tb.toString()).doesNotContain("\"balanced\":false");
    }

    private long product(String t, String name, long unit, long store, int qty, int cost, int price, int reorder) throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("name", name);
        p.put("baseUnitId", unit);
        p.put("purchasePrice", cost);
        p.put("sellingPrice", price);
        p.put("reorderLevel", reorder);
        p.put("reorderQuantity", 20);
        p.put("stocked", true);
        p.put("openingQuantity", qty);
        p.put("openingUnitCost", cost);
        p.put("openingWarehouseId", store);
        return id(post("/api/catalog/products", t, p));
    }

    /** A postable account of this type that is not a control account (receivables, payables, stock), so manual entries may use it. */
    private static long first(JsonNode accounts, String type) {
        for (JsonNode a : accounts) {
            if (type.equals(a.path("type").asText()) && a.path("postable").asBoolean() && a.path("systemKey").isNull()) return a.path("id").asLong();
        }
        for (JsonNode a : accounts) if (type.equals(a.path("type").asText()) && a.path("postable").asBoolean()) return a.path("id").asLong();
        throw new AssertionError("No " + type + " account in " + accounts);
    }

    private static long id(Res r) {
        if (r.status() != 200 && r.status() != 201) throw new AssertionError("HTTP " + r.status() + ": " + r.body());
        long id = r.body().path("id").asLong();
        assertThat(id).as(r.body().toString()).isPositive();
        return id;
    }
}
