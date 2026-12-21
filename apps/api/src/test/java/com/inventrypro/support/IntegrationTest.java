package com.inventrypro.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.mysql.MySQLContainer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Full application against a real MySQL 8.4 in a container (shared by all test classes) and a fake Paystack. Each test
 * creates its own businesses, so tests do not depend on one another.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTest {
    public static final String ADMIN_EMAIL = "root-admin@inventrypro.test";
    public static final String ADMIN_FIRST_PASSWORD = "First-Admin-Password-2026";
    public static final String ADMIN_PASSWORD = "Rotated-Admin-Password-2026";
    public static final String OWNER_PASSWORD = "Owner-Password-2026!";
    private static final AtomicInteger SEQ = new AtomicInteger();

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withCommand("--log-bin-trust-function-creators=1", "--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci")
            .withReuse(false);

    static {
        MYSQL.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("app.payments.paystack.base-url", () -> FakePaystack.get().baseUrl());
        r.add("app.bootstrap-admin.email", () -> ADMIN_EMAIL);
        r.add("app.bootstrap-admin.password", () -> ADMIN_FIRST_PASSWORD);
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected NamedParameterJdbcTemplate jdbc;
    protected final FakePaystack paystack = FakePaystack.get();

    public record Res(int status, JsonNode body, MvcResult raw) {
        public String code() {
            return body.path("code").asText();
        }
    }

    protected Res call(String method, String path, String token, Object body) throws Exception {
        return call(method, path, token, body, null);
    }

    /** A posting request (sale, payment, transfer), sent once with its own Idempotency-Key. */
    protected Res postOnce(String path, String token, Object body) throws Exception {
        return call("POST", path, token, body, UUID.randomUUID().toString());
    }

    protected Res call(String method, String path, String token, Object body, String idempotencyKey) throws Exception {
        MockHttpServletRequestBuilder b = request(org.springframework.http.HttpMethod.valueOf(method), path)
                .header("X-Requested-With", "XMLHttpRequest").accept(MediaType.APPLICATION_JSON);
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (idempotencyKey != null) b.header("Idempotency-Key", idempotencyKey);
        if (body != null) b.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        MvcResult r = mvc.perform(b).andReturn();
        String type = r.getResponse().getContentType();
        String text = type != null && !type.contains("json") ? "" : r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), text.isBlank() ? json.createObjectNode() : json.readTree(text), r);
    }

    protected Res get(String path, String token) throws Exception {
        return call("GET", path, token, null);
    }

    protected Res post(String path, String token, Object body) throws Exception {
        return call("POST", path, token, body);
    }

    protected Res put(String path, String token, Object body) throws Exception {
        return call("PUT", path, token, body);
    }

    private static String adminToken;

    /** Signs in as the bootstrap super administrator, changing the first-use password the first time. */
    protected String admin() throws Exception {
        if (adminToken != null && get("/api/platform/auth/me", adminToken).status() == 200) return adminToken;
        Res r = post("/api/platform/auth/login", null, Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD));
        if (r.status() != 200) {
            r = post("/api/platform/auth/login", null, Map.of("email", ADMIN_EMAIL, "password", ADMIN_FIRST_PASSWORD));
            assertStatus(r, 200);
            String first = r.body().path("accessToken").asText();
            assertStatus(post("/api/platform/auth/password", first, Map.of("currentPassword", ADMIN_FIRST_PASSWORD, "newPassword", ADMIN_PASSWORD)), 200);
            r = post("/api/platform/auth/login", null, Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD));
        }
        assertStatus(r, 200);
        adminToken = r.body().path("accessToken").asText();
        return adminToken;
    }

    public record Business(long tenantId, String token, String email) {}

    protected long planId(String code) {
        return jdbc.queryForObject("SELECT id FROM subscription_plans WHERE code = :c", Map.of("c", code), Long.class);
    }

    /** Self-service registration exactly as the public sign-up page sends it. */
    protected Business register(String planCode) throws Exception {
        int n = SEQ.incrementAndGet();
        String email = "owner" + n + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        Res r = post("/api/public/register", null, registration("Solar Shop " + n, email, planId(planCode), "MONTHLY", OWNER_PASSWORD));
        assertStatus(r, 201);
        long tenant = jdbc.queryForObject("SELECT tenant_id FROM users WHERE email = :e", Map.of("e", email), Long.class);
        return new Business(tenant, r.body().path("accessToken").asText(), email);
    }

    protected Map<String, Object> registration(String name, String email, long planId, String cycle, String password) {
        Map<String, Object> business = new LinkedHashMap<>();
        business.put("name", name);
        business.put("businessType", "SOLE_PROPRIETORSHIP");
        business.put("industry", "SOLAR_ELECTRICAL");
        business.put("email", email);
        business.put("phone", "+234 801 234 5678");
        business.put("addressLine", "12 Allen Avenue");
        business.put("city", "Ikeja");
        business.put("state", "Lagos");
        business.put("country", "NG");
        business.put("currency", "NGN");
        business.put("vatRegistered", false);
        Map<String, Object> administrator = new LinkedHashMap<>();
        administrator.put("fullName", "Ada Owner");
        administrator.put("email", email);
        administrator.put("phone", "+234 801 234 5678");
        administrator.put("password", password);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("business", business);
        out.put("administrator", administrator);
        out.put("branch", Map.of("name", "Head Office", "city", "Ikeja", "state", "Lagos"));
        out.put("planId", planId);
        out.put("billingCycle", cycle);
        out.put("acceptTerms", true);
        return out;
    }

    protected Map<String, Object> subscription(long tenantId) {
        return jdbc.queryForMap("SELECT s.*, p.code AS plan_code FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id WHERE s.tenant_id = :t", Map.of("t", tenantId));
    }

    public static void assertStatus(Res r, int expected) {
        if (r.status() != expected) throw new AssertionError("Expected HTTP " + expected + " but got " + r.status() + ": " + r.body());
    }

    @BeforeEach
    void resetPaystackOutcomes() {
        paystack.outcomes.clear();
    }
}
