package com.inventrypro.orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** A product in a WhatsApp message, from the link to the delivered order. */
class OnlineOrderTest extends IntegrationTest {
    private record Shop(Business b, long store, long rice, long beans) {}

    private Shop open() throws Exception {
        Business b = register("BUSINESS");
        long store = get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
        assertStatus(postOnce("/api/catalog/import", b.token(), Map.of("warehouseId", store, "quantities", "ADD", "rows", List.of(
                Map.of("name", "Rice", "quantity", "10", "costPrice", "40000", "sellingPrice", "52000"),
                Map.of("name", "Beans", "quantity", "3", "costPrice", "20000", "sellingPrice", "30000"),
                Map.of("name", "Oil", "sellingPrice", "9000")))), 200);
        assertStatus(put("/api/online-orders/account", b.token(), Map.of("bankName", "Test Bank", "accountName", "Solar Shop Ltd", "accountNumber", "0123456789")), 200);
        return new Shop(b, store, product(b, "Rice").path("id").asLong(), product(b, "Beans").path("id").asLong());
    }

    private JsonNode product(Business b, String name) throws Exception {
        return get("/api/catalog/products?q=" + name, b.token()).body().path("items").get(0);
    }

    /** Sends the message as the business does and returns the link's token, as the customer would read it. */
    private String message(Shop s, Object... products) throws Exception {
        Res r = post("/api/whatsapp/messages", s.b().token(), Map.of("phone", "08030000001", "message", "New stock!", "productIds", List.of(products), "warehouseId", s.store()));
        assertStatus(r, 200);
        String body = jdbc.queryForObject("SELECT body FROM whatsapp_messages WHERE tenant_id = :t ORDER BY id DESC LIMIT 1", Map.of("t", s.b().tenantId()), String.class);
        assertThat(body).startsWith("New stock!").contains("*Rice* ₦52,000.00");
        Matcher m = Pattern.compile("/shop/([A-Za-z0-9_-]+)/" + s.rice()).matcher(body);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private static byte[] picture(int w, int h) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    private MockHttpServletResponse send(String path, String token, byte[] file) throws Exception {
        var b = MockMvcRequestBuilders.multipart(path).file(new MockMultipartFile("file", "paid.png", "image/png", file)).header("X-Requested-With", "XMLHttpRequest");
        if (token != null) b.header("Authorization", "Bearer " + token);
        return mvc.perform(b).andReturn().getResponse();
    }

    private static Map<String, Object> order(Object... productThenQuantity) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < productThenQuantity.length; i += 2) items.add(Map.of("productId", productThenQuantity[i], "quantity", productThenQuantity[i + 1]));
        return Map.of("items", items, "name", "Chika Buyer", "phone", "0803 111 2222", "address", "4 Marina Road");
    }

    @Test
    void fromMessageToDelivery() throws Exception {
        Shop s = open();
        String t = s.b().token(), link = message(s, s.rice(), s.beans());

        JsonNode shop = get("/api/public/shop/" + link, null).body();
        assertThat(shop.at("/business/phone").asText()).isNotBlank();
        assertThat(shop.at("/business/addressLine").asText()).isEqualTo("12 Allen Avenue");
        assertThat(shop.path("products")).hasSize(2);
        assertThat(shop.toString()).doesNotContain("purchasePrice", "available", "40000");   // nothing the customer should not see

        assertThat(postOnce("/api/public/shop/" + link + "/orders", null, order(s.beans(), 4)).code()).isEqualTo("NOT_ENOUGH");
        Res placed = postOnce("/api/public/shop/" + link + "/orders", null, order(s.rice(), 2, s.beans(), 1));
        assertStatus(placed, 200);
        String mine = "/api/public/orders/" + placed.body().path("token").asText();
        JsonNode view = get(mine, null).body();
        assertThat(view.at("/order/total").decimalValue()).isEqualByComparingTo("134000");
        assertThat(view.at("/account/accountNumber").asText()).isEqualTo("0123456789");
        assertThat(get(mine + "/receipt", null).code()).isEqualTo("NOT_PAID");

        // Uploading the payment gives the customer their receipt and tells the business, but moves no stock or money yet.
        assertThat(send(mine + "/proof", null, "not a picture".getBytes()).getStatus()).isEqualTo(422);
        assertThat(send(mine + "/proof", null, picture(400, 800)).getStatus()).isEqualTo(200);
        assertThat(send(mine + "/proof", null, picture(400, 800)).getContentAsString()).contains("ALREADY_SENT");
        assertThat(new String(get(mine + "/receipt", null).raw().getResponse().getContentAsByteArray(), 0, 4)).isEqualTo("%PDF");
        JsonNode note = get("/api/notifications", t).body().at("/page/items").findParents("eventType").stream().filter(n -> n.path("eventType").asText().equals("ONLINE_ORDER")).findFirst().orElseThrow();
        assertThat(note.path("body").asText()).contains("+2348031112222", "2 × Rice", "4 Marina Road");
        long id = Long.parseLong(note.path("link").asText().replaceAll("\\D", ""));
        assertThat(get("/api/online-orders/" + id + "/proof", t).raw().getResponse().getContentType()).isEqualTo("image/jpeg");
        assertThat(get("/api/online-orders/" + id + "/receipt", t).status()).isEqualTo(200);
        assertThat(product(s.b(), "Rice").path("onHand").asInt()).isEqualTo(10);

        // The shop asks again, the customer sends another picture, and then it is confirmed: at the price they were shown.
        assertThat(post("/api/online-orders/" + id + "/reject-payment", t, Map.of("reason", "Not in our account yet")).body().path("status").asText()).isEqualTo("AWAITING_PAYMENT");
        assertThat(get(mine, null).body().at("/order/statusReason").asText()).isEqualTo("Not in our account yet");
        assertThat(send(mine + "/proof", null, picture(400, 800)).getStatus()).isEqualTo(200);
        assertStatus(postOnce("/api/catalog/import", t, Map.of("warehouseId", s.store(), "quantities", "ADD", "rows", List.of(Map.of("name", "Rice", "sellingPrice", "60000")))), 200);
        Res confirmed = post("/api/online-orders/" + id + "/confirm", t, null);
        assertStatus(confirmed, 200);
        assertThat(confirmed.body().path("invoiceNo").asText()).isNotBlank();
        assertThat(post("/api/online-orders/" + id + "/confirm", t, null).code()).isEqualTo("ORDER_STATUS");   // a double tap sells once
        assertThat(product(s.b(), "Rice").path("onHand").asInt()).isEqualTo(8);
        assertThat(get("/api/sales/" + confirmed.body().path("saleId").asLong(), t).body().path("total").decimalValue()).isEqualByComparingTo("134000");
        assertThat(post("/api/online-orders/" + id + "/delivered", t, null).body().path("status").asText()).isEqualTo("DELIVERED");
        assertThat(get("/api/platform/tenants/" + s.b().tenantId() + "/data/orders", admin()).body().at("/items/0/customerPhone").asText()).isEqualTo("2348031112222");
    }

    @Test
    void linksOnlyReachTheirOwnBusinessAndProducts() throws Exception {
        Shop s = open(), other = open();
        String link = message(s, s.rice());
        assertThat(postOnce("/api/public/shop/" + link + "/orders", null, order(s.beans(), 1)).code()).isEqualTo("NOT_AVAILABLE");   // not in this link
        assertThat(postOnce("/api/public/shop/" + link + "/orders", null, order(other.rice(), 1)).code()).isEqualTo("NOT_AVAILABLE");
        assertThat(get("/api/public/shop/nothing", null).status()).isEqualTo(404);
        // Someone signed in to another business can still buy, as an ordinary customer.
        Res placed = call("POST", "/api/public/shop/" + link + "/orders", other.b().token(), order(s.rice(), 1), "order-key-1234");
        assertStatus(placed, 200);
        assertThat(get("/api/online-orders", other.b().token()).body().path("total").asInt()).isZero();
        long id = get("/api/online-orders", s.b().token()).body().at("/items/0/id").asLong();
        assertThat(get("/api/online-orders/" + id, other.b().token()).status()).isEqualTo(404);
        assertThat(get("/api/online-orders/" + id, null).status()).isEqualTo(401);

        // Out of stock, and shops without a payment account, cannot be sent.
        long oil = product(s.b(), "Oil").path("id").asLong();
        assertThat(post("/api/whatsapp/messages", s.b().token(), Map.of("phone", "08030000001", "message", "Hi", "productIds", List.of(oil), "warehouseId", s.store())).code()).isEqualTo("OUT_OF_STOCK");
        jdbc.update("DELETE FROM online_store_settings WHERE tenant_id = :t", Map.of("t", s.b().tenantId()));
        assertThat(post("/api/whatsapp/messages", s.b().token(), Map.of("phone", "08030000001", "message", "Hi", "productIds", List.of(s.rice()), "warehouseId", s.store())).code()).isEqualTo("PAYMENT_ACCOUNT_MISSING");

        // A suspended business's pages close, and deleting a business takes its orders with it.
        String name = jdbc.queryForObject("SELECT name FROM tenants WHERE id = :t", Map.of("t", s.b().tenantId()), String.class);
        assertStatus(post("/api/platform/tenants/" + s.b().tenantId() + "/suspend", admin(), Map.of("reason", "Testing")), 200);
        assertThat(get("/api/public/shop/" + link, null).status()).isEqualTo(404);
        assertThat(post("/api/platform/tenants/" + s.b().tenantId() + "/delete", admin(), Map.of("confirmName", name, "reason", "Testing")).status()).isBetween(200, 204);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM online_orders WHERE tenant_id = :t", Map.of("t", s.b().tenantId()), Long.class)).isZero();
    }

    @Test
    void theSuperAdministratorSetsABusinessesLetterhead() throws Exception {
        Shop s = open();
        String base = "/api/platform/tenants/" + s.b().tenantId() + "/document-settings", a = admin();
        MockHttpServletResponse up = send(base + "/letterhead", a, picture(1240, 300));
        assertThat(up.getStatus()).isEqualTo(200);
        var settings = (com.fasterxml.jackson.databind.node.ObjectNode) get(base, a).body().path("settings");
        settings.put("letterheadFileId", json.readTree(up.getContentAsString()).path("fileId").asLong());
        ((com.fasterxml.jackson.databind.node.ObjectNode) settings.path("letterhead")).put("enabled", true);
        assertStatus(put(base, a, settings), 200);
        assertThat(get("/api/document-settings", s.b().token()).body().at("/settings/letterheadFileId").asLong()).isPositive();   // the owner sees it

        String link = message(s, s.rice());
        String mine = "/api/public/orders/" + postOnce("/api/public/shop/" + link + "/orders", null, order(s.rice(), 1)).body().path("token").asText();
        assertThat(get(mine + "/letterhead", null).status()).isEqualTo(404);
        assertThat(json.readTree(send(mine + "/proof", null, picture(300, 300)).getContentAsString()).path("letterhead").asBoolean()).isTrue();
        assertThat(get(mine + "/letterhead", null).raw().getResponse().getContentType()).startsWith("image/");
        assertThat(get(mine + "/receipt", null).status()).isEqualTo(200);
        assertThat(get(base, s.b().token()).status()).isIn(401, 403);
    }
}
