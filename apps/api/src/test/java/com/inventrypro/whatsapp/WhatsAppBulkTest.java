package com.inventrypro.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.support.IntegrationTest;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** Single and bulk WhatsApp messages, by click to chat and through a (fake) WAHA gateway. */
class WhatsAppBulkTest extends IntegrationTest {
    private HttpServer waha;
    private final List<JsonNode> sent = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (waha != null) waha.stop(0);
    }

    private String startWaha() throws Exception {
        ObjectMapper m = new ObjectMapper();
        waha = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        waha.createContext("/api/sessions/default", x -> reply(x, 200, "{\"name\":\"default\",\"status\":\"WORKING\"}"));
        waha.createContext("/api/sendText", x -> {
            keys.add(x.getRequestHeaders().getFirst("X-Api-Key"));
            sent.add(m.readTree(x.getRequestBody().readAllBytes()));
            reply(x, 201, "{\"id\":\"true_" + sent.size() + "@c.us_ABC\"}");
        });
        waha.start();
        return "http://127.0.0.1:" + waha.getAddress().getPort();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange x, int status, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    private long customer(String token, String name, String phone) throws Exception {
        Map<String, Object> c = new HashMap<>();
        c.put("name", name);
        c.put("phone", phone);
        Res r = post("/api/customers", token, c);
        assertStatus(r, 200);
        return r.body().path("id").asLong();
    }

    @Test
    void clickToChatNeedsNoSetupAndGivesAWhatsAppLink() throws Exception {
        Business b = register("STARTER");
        long ada = customer(b.token(), "Ada Obi", "0803 123 4567");
        Res r = post("/api/whatsapp/messages", b.token(), Map.of("customerId", ada, "message", "Hello {first_name}, thanks for buying from {business}!"));
        assertStatus(r, 200);
        assertThat(r.body().path("status").asText()).isEqualTo("OPENED");
        assertThat(r.body().path("link").asText()).startsWith("https://wa.me/2348031234567?text=Hello%20Ada%2C%20thanks");

        Res campaign = post("/api/whatsapp/campaigns", b.token(), Map.of("message", "Hi {name}", "audience", "ALL"));
        assertStatus(campaign, 200);
        JsonNode msg = campaign.body().path("messages").get(0);
        assertThat(msg.path("link").asText()).isEqualTo("https://wa.me/2348031234567?text=Hi%20Ada%20Obi");
        Res opened = post("/api/whatsapp/campaigns/" + campaign.body().path("id").asLong() + "/messages/" + msg.path("id").asLong() + "/opened", b.token(), null);
        assertStatus(opened, 200);
        assertThat(opened.body().path("status").asText()).isEqualTo("COMPLETED");
        assertThat(opened.body().path("sent").asInt()).isEqualTo(1);
    }

    @Test
    void bulkMessagesGoThroughTheGatewayOneAtATimeAndSkipBadNumbers() throws Exception {
        Business b = register("BUSINESS");
        customer(b.token(), "Ada Obi", "0803 123 4567");
        customer(b.token(), "Bayo Ade", "+234 805 000 1111");
        customer(b.token(), "Chi Twin", "2348031234567");   // same number as Ada
        customer(b.token(), "No Phone", null);
        customer(b.token(), "Bad Phone", "call me");

        String url = startWaha();
        Res saved = put("/api/whatsapp/settings", b.token(), Map.of("provider", "WAHA", "baseUrl", url + "/", "apiKey", "secret-key", "delaySeconds", 3));
        assertStatus(saved, 200);
        assertThat(saved.body().path("hasApiKey").asBoolean()).isTrue();
        assertThat(saved.body().toString()).doesNotContain("secret-key");
        Res test = post("/api/whatsapp/settings/test", b.token(), null);
        assertStatus(test, 200);
        assertThat(test.body().path("ok").asBoolean()).as(test.body().toString()).isTrue();

        Res audience = post("/api/whatsapp/audience", b.token(), Map.of("audience", "ALL"));
        assertThat(audience.body().path("customers").asInt()).isEqualTo(4);   // "No Phone" has no number at all
        assertThat(audience.body().path("withPhone").asInt()).isEqualTo(3);

        Res campaign = post("/api/whatsapp/campaigns", b.token(), Map.of("name", "Promo", "message", "Hi {first_name}, 10% off at {business} this week.", "audience", "ALL"));
        assertStatus(campaign, 200);
        long id = campaign.body().path("id").asLong();
        assertThat(campaign.body().path("total").asInt()).isEqualTo(4);
        assertThat(campaign.body().path("skipped").asInt()).isEqualTo(2);    // bad number, duplicate number

        assertStatus(post("/api/whatsapp/campaigns/" + id + "/send-next", b.token(), null), 200);
        assertThat(sent).hasSize(1);
        Res early = post("/api/whatsapp/campaigns/" + id + "/send-next", b.token(), null);
        assertThat(sent).as("the next message waits for the delay").hasSize(1);
        assertThat(early.body().path("waitSeconds").asInt()).isBetween(1, 3);

        jdbc.update("UPDATE whatsapp_campaigns SET next_send_at = next_send_at - INTERVAL '1 minute' WHERE id = :id", Map.of("id", id));
        Res done = post("/api/whatsapp/campaigns/" + id + "/send-next", b.token(), null);
        assertThat(sent).hasSize(2);
        assertThat(done.body().path("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.body().path("sent").asInt()).isEqualTo(2);

        assertThat(sent.get(0).path("chatId").asText()).isEqualTo("2348031234567@c.us");
        assertThat(sent.get(0).path("session").asText()).isEqualTo("default");
        assertThat(sent.get(0).path("text").asText()).startsWith("Hi Ada, 10% off at Solar Shop");
        assertThat(sent.get(1).path("chatId").asText()).isEqualTo("2348050001111@c.us");
        assertThat(keys).containsOnly("secret-key");
    }

    @Test
    void aMessageCutOffByARestartIsFailedNotResentAndTheCampaignFinishes() throws Exception {
        Business b = register("BUSINESS");
        customer(b.token(), "Ada Obi", "0803 123 4567");
        customer(b.token(), "Bayo Ade", "0805 000 1111");
        assertStatus(put("/api/whatsapp/settings", b.token(), Map.of("provider", "WAHA", "baseUrl", startWaha(), "apiKey", "k", "delaySeconds", 3)), 200);
        Res campaign = post("/api/whatsapp/campaigns", b.token(), Map.of("message", "Hi {name}", "audience", "ALL"));
        long id = campaign.body().path("id").asLong();
        long cutOff = campaign.body().path("messages").get(0).path("id").asLong();
        jdbc.update("UPDATE whatsapp_messages SET status = 'SENDING', updated_at = updated_at - INTERVAL '10 minutes' WHERE id = :m", Map.of("m", cutOff));

        Res done = post("/api/whatsapp/campaigns/" + id + "/send-next", b.token(), null);
        assertStatus(done, 200);
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).path("text").asText()).isEqualTo("Hi Bayo Ade");
        assertThat(done.body().path("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.body().path("sent").asInt()).isEqualTo(1);
        assertThat(done.body().path("failed").asInt()).isEqualTo(1);
    }

    @Test
    void anotherBusinessCannotSeeOrDriveTheCampaign() throws Exception {
        Business a = register("BUSINESS");
        Business other = register("BUSINESS");
        customer(a.token(), "Ada Obi", "08031234567");
        long id = post("/api/whatsapp/campaigns", a.token(), Map.of("message", "Hi", "audience", "ALL")).body().path("id").asLong();
        assertThat(get("/api/whatsapp/campaigns/" + id, other.token()).status()).isEqualTo(404);
        assertThat(post("/api/whatsapp/campaigns/" + id + "/cancel", other.token(), null).status()).isIn(404, 409);
        assertThat(get("/api/whatsapp/campaigns/" + id, a.token()).body().path("status").asText()).isEqualTo("SENDING");
    }
}
