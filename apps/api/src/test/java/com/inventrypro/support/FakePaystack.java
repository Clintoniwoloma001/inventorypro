package com.inventrypro.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A stand-in for api.paystack.co that behaves like the real API for the calls InventryPro makes. It only accepts the
 * secret keys it was told about, and remembers which key each transaction was created with, so tests can prove that a
 * payment is verified with the key of the mode it started in.
 */
public final class FakePaystack {
    public static final String TEST_SECRET = "sk_test_" + "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0";
    public static final String LIVE_SECRET = "sk_live_" + "f0e9d8c7b6a5f4e3d2c1b0a9f8e7d6c5b4a3f2e1";
    public static final String REJECTED_SECRET = "sk_test_" + "0000000000000000000000000000000000000000";

    public record Tx(String reference, long kobo, String currency, String key, String email) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private static FakePaystack instance;
    private final HttpServer server;
    public final Map<String, Tx> transactions = new ConcurrentHashMap<>();
    public final Map<String, String> outcomes = new ConcurrentHashMap<>();
    public final List<String> calls = new CopyOnWriteArrayList<>();

    public static synchronized FakePaystack get() {
        if (instance == null) instance = new FakePaystack();
        return instance;
    }

    private FakePaystack() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange x) throws IOException {
        String auth = x.getRequestHeaders().getFirst("Authorization");
        String key = auth == null ? "" : auth.replace("Bearer ", "");
        String path = x.getRequestURI().getPath();
        calls.add(x.getRequestMethod() + " " + path + " " + key.substring(0, Math.min(8, key.length())));
        if (!key.equals(TEST_SECRET) && !key.equals(LIVE_SECRET)) {
            send(x, 401, Map.of("status", false, "message", "Invalid key"));
            return;
        }
        if (path.equals("/transaction") && x.getRequestMethod().equals("GET")) {
            send(x, 200, Map.of("status", true, "message", "Transactions retrieved", "data", List.of()));
        } else if (path.equals("/transaction/initialize")) {
            JsonNode b = JSON.readTree(x.getRequestBody());
            Tx t = new Tx(b.path("reference").asText(), Long.parseLong(b.path("amount").asText()), b.path("currency").asText(), key, b.path("email").asText());
            transactions.put(t.reference(), t);
            send(x, 200, Map.of("status", true, "message", "Authorization URL created", "data",
                    Map.of("authorization_url", "https://checkout.paystack.com/fake-" + t.reference(), "reference", t.reference(), "access_code", "fake")));
        } else if (path.startsWith("/transaction/verify/")) {
            String ref = path.substring("/transaction/verify/".length());
            Tx t = transactions.get(ref);
            if (t == null || !t.key().equals(key)) {
                send(x, 400, Map.of("status", false, "message", "Transaction reference not found"));
                return;
            }
            String status = outcomes.getOrDefault(ref, "success");
            send(x, 200, Map.of("status", true, "message", "Verification successful", "data", Map.of(
                    "id", Math.abs(ref.hashCode()), "status", status, "reference", ref, "amount", t.kobo(), "currency", t.currency(),
                    "channel", "card", "gateway_response", status.equals("success") ? "Approved" : "Declined",
                    "authorization", Map.of("authorization_code", "AUTH_" + ref, "reusable", true, "last4", "4081", "brand", "visa"))));
        } else {
            send(x, 404, Map.of("status", false, "message", "Not found"));
        }
    }

    private static void send(HttpExchange x, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }

    public static String sign(String body, String key) throws Exception {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA512");
        mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
