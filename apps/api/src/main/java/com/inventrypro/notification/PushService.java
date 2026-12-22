package com.inventrypro.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SecretBox;
import com.inventrypro.tenancy.TenantDb;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static com.inventrypro.common.SqlRows.map;

/**
 * Rings people's devices through the browsers' push services, so alerts arrive like any phone notification even when
 * InventryPro is closed. Notifications are their own outbox ({@code notifications.push_due_at}); a job sends what is
 * due every few seconds. Critical and warning alerts ring again at intervals until someone acknowledges them.
 */
@Service
@Slf4j
public class PushService {
    /** How often an unacknowledged alert rings again, and how many rings in all. */
    record Ringing(int rings, Duration every, String urgency, int ttlSeconds) {}

    static Ringing ringing(String severity) {
        return switch (severity == null ? "" : severity) {
            case "CRITICAL", "ERROR" -> new Ringing(6, Duration.ofMinutes(5), "high", 3600);
            case "WARNING" -> new Ringing(3, Duration.ofMinutes(15), "high", 3600);
            default -> new Ringing(1, null, "normal", 86_400);
        };
    }

    private static final Duration STALE = Duration.ofHours(24);
    private static final int MAX_FAILURES = 20;

    private final NamedParameterJdbcTemplate jdbc;
    private final TenantDb db;
    private final SecretBox secrets;
    private final AppProperties props;
    private final ObjectMapper json;
    private final byte[] ackKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, String[]> vapidCache = new ConcurrentHashMap<>();
    private volatile String[] keys;

    public PushService(NamedParameterJdbcTemplate jdbc, TenantDb db, SecretBox secrets, AppProperties props, ObjectMapper json) throws GeneralSecurityException {
        this.jdbc = jdbc;
        this.db = db;
        this.secrets = secrets;
        this.props = props;
        this.json = json;
        this.ackKey = WebPushCrypto.hmac(props.security().jwtSecret().getBytes(StandardCharsets.UTF_8), "inventrypro-push-ack".getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ VAPID keys

    /** The platform key pair, created and stored (private half sealed) the first time it is needed. */
    private String[] keys() {
        String[] k = keys;
        if (k != null) return k;
        synchronized (this) {
            if (keys != null) return keys;
            List<Row> rows = jdbc.query("SELECT public_key, private_key_sealed FROM web_push_keys WHERE id = 1", Map.of(), SqlRows.MAPPER);
            if (rows.isEmpty()) {
                KeyPair pair = WebPushCrypto.generateKeyPair();
                jdbc.update("INSERT INTO web_push_keys (id, public_key, private_key_sealed, created_at) VALUES (1, :p, :s, :now) ON CONFLICT DO NOTHING",
                        SqlRows.bind(map("p", WebPushCrypto.b64(WebPushCrypto.rawPublic((ECPublicKey) pair.getPublic())),
                                "s", secrets.seal(WebPushCrypto.b64(WebPushCrypto.rawPrivate((ECPrivateKey) pair.getPrivate()))), "now", Clock.now())));
                rows = jdbc.query("SELECT public_key, private_key_sealed FROM web_push_keys WHERE id = 1", Map.of(), SqlRows.MAPPER);
                log.info("Created the Web Push (VAPID) key pair");
            }
            keys = new String[] {rows.get(0).str("publicKey"), secrets.open(rows.get(0).str("privateKeySealed"))};
            return keys;
        }
    }

    public Map<String, Object> config() {
        return Map.of("enabled", props.push().enabled(), "publicKey", props.push().enabled() ? keys()[0] : "");
    }

    // ------------------------------------------------------------------ devices

    @Transactional
    public void subscribe(String endpoint, String p256dh, String auth, String label) {
        checkEndpoint(endpoint);
        if (!WebPushCrypto.validPublicKey(p256dh) || !validAuth(auth)) {
            throw ApiException.badRequest("PUSH_KEYS", "This browser sent keys that cannot be used for notifications.");
        }
        db.update("""
                INSERT INTO push_subscriptions (tenant_id, user_id, endpoint, endpoint_hash, p256dh, auth_secret, device_label, created_at)
                VALUES (:tenantId, :u, :e, :h, :p, :a, :l, :now)
                ON CONFLICT (endpoint_hash) DO UPDATE SET tenant_id = :tenantId, user_id = :u, endpoint = :e, p256dh = :p, auth_secret = :a,
                                        device_label = :l, failure_count = 0, last_error = NULL""",
                map("u", Principals.userIdOrNull(), "e", endpoint, "h", hash(endpoint), "p", p256dh, "a", auth, "l", label, "now", Clock.now()));
    }

    @Transactional
    public void unsubscribe(String endpoint) {
        db.update("DELETE FROM push_subscriptions WHERE tenant_id = :tenantId AND user_id = :u AND endpoint_hash = :h",
                map("u", Principals.userIdOrNull(), "h", hash(endpoint)));
    }

    @Transactional(readOnly = true)
    public List<Row> devices() {
        List<Row> rows = db.list("""
                SELECT id, endpoint, endpoint_hash, device_label, created_at, last_success_at, failure_count, last_error
                  FROM push_subscriptions WHERE tenant_id = :tenantId AND user_id = :u ORDER BY created_at DESC""", map("u", Principals.userIdOrNull()));
        for (Row r : rows) r.with("service", service(r.str("endpoint"))).remove("endpoint");
        return rows;
    }

    @Transactional
    public void removeDevice(long id) {
        db.update("DELETE FROM push_subscriptions WHERE tenant_id = :tenantId AND user_id = :u AND id = :id", map("u", Principals.userIdOrNull(), "id", id));
    }

    /** Rings every device of the signed-in person now, and reports what each push service said. */
    public Map<String, Object> test() {
        List<Row> subs = db.list("SELECT * FROM push_subscriptions WHERE tenant_id = :tenantId AND user_id = :u", map("u", Principals.userIdOrNull()));
        if (subs.isEmpty()) throw ApiException.rule("NO_DEVICES", "Turn on alarms on this device first.");
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("id", 0);
        msg.put("title", "Test alarm");
        msg.put("body", "This is how InventryPro alarms ring on this device. Critical alerts keep ringing until someone acknowledges them.");
        msg.put("link", "/app/notifications");
        msg.put("severity", "CRITICAL");
        msg.put("event", "TEST");
        msg.put("ring", 1);
        msg.put("rings", 1);
        msg.put("sentAt", Clock.now().toString());
        byte[] payload = bytes(msg);
        List<CompletableFuture<Integer>> sent = subs.stream().map(s -> send(s, payload, new Ringing(1, null, "high", 300), "test")).toList();
        int delivered = 0;
        for (CompletableFuture<Integer> f : sent) if (join(f) / 100 == 2) delivered++;
        return Map.of("devices", subs.size(), "delivered", delivered);
    }

    // ------------------------------------------------------------------ acknowledgement from the notification itself

    /** A token in each push lets the device acknowledge the alert from the system notification, without signing in. */
    String ackToken(long tenantId, long userId, long notificationId) {
        String claims = tenantId + "." + userId + "." + notificationId + "." + Clock.now().plus(Duration.ofDays(7)).getEpochSecond();
        return WebPushCrypto.b64(claims.getBytes(StandardCharsets.US_ASCII)) + "." + WebPushCrypto.b64(sign(claims));
    }

    @Transactional
    public boolean acknowledge(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 2) return false;
        String claims;
        try {
            claims = new String(WebPushCrypto.decode(parts[0]), StandardCharsets.US_ASCII);
            if (!MessageDigest.isEqual(sign(claims), WebPushCrypto.decode(parts[1]))) return false;
        } catch (IllegalArgumentException e) {
            return false;
        }
        String[] c = claims.split("\\.");
        if (c.length != 4 || Long.parseLong(c[3]) < Clock.now().getEpochSecond()) return false;
        return jdbc.update("""
                UPDATE notifications SET read_at = COALESCE(read_at, :now), push_due_at = NULL
                 WHERE tenant_id = :t AND user_id = :u AND id = :id""",
                SqlRows.bind(map("now", Clock.now(), "t", Long.parseLong(c[0]), "u", Long.parseLong(c[1]), "id", Long.parseLong(c[2])))) == 1;
    }

    /** The browser replaced a subscription (pushsubscriptionchange). Knowing the old endpoint is the proof of ownership. */
    @Transactional
    public void renew(String oldEndpoint, String endpoint, String p256dh, String auth) {
        checkEndpoint(endpoint);
        if (!WebPushCrypto.validPublicKey(p256dh) || !validAuth(auth)) return;
        jdbc.update("""
                UPDATE push_subscriptions SET endpoint = :e, endpoint_hash = :h, p256dh = :p, auth_secret = :a, failure_count = 0, last_error = NULL
                 WHERE endpoint_hash = :old AND NOT EXISTS (SELECT 1 FROM (SELECT endpoint_hash FROM push_subscriptions WHERE endpoint_hash = :h) x)""",
                SqlRows.bind(map("e", endpoint, "h", hash(endpoint), "p", p256dh, "a", auth, "old", hash(oldEndpoint))));
    }

    // ------------------------------------------------------------------ the outbox

    /** Sends every ring that is due. Called every few seconds by a job holding a cluster-wide lock. */
    public int sendDue() {
        if (!props.push().enabled()) return 0;
        Instant now = Clock.now();
        jdbc.update("""
                UPDATE notifications n SET push_due_at = NULL
                 WHERE n.push_due_at IS NOT NULL AND n.push_due_at <= :now
                   AND (n.read_at IS NOT NULL OR n.created_at < :stale
                        OR NOT EXISTS (SELECT 1 FROM push_subscriptions s WHERE s.tenant_id = n.tenant_id AND s.user_id = n.user_id))""",
                SqlRows.bind(map("now", now, "stale", now.minus(STALE))));
        List<Row> due = jdbc.query("""
                SELECT n.id, n.tenant_id, n.user_id, n.event_type, n.severity, n.title, n.body, n.link, n.push_count, n.created_at,
                       (SELECT COUNT(*) FROM notifications u WHERE u.tenant_id = n.tenant_id AND u.user_id = n.user_id AND u.read_at IS NULL) AS unread
                  FROM notifications n WHERE n.push_due_at IS NOT NULL AND n.push_due_at <= :now ORDER BY n.push_due_at, n.id LIMIT 100""",
                SqlRows.bind(map("now", now)), SqlRows.MAPPER);
        if (due.isEmpty()) return 0;

        Map<String, List<Row>> subsByUser = new LinkedHashMap<>();
        for (Row s : jdbc.query("SELECT * FROM push_subscriptions WHERE user_id IN (:users)",
                SqlRows.bind(map("users", due.stream().map(n -> n.lng("userId")).distinct().toList())), SqlRows.MAPPER)) {
            subsByUser.computeIfAbsent(s.lng("tenantId") + ":" + s.lng("userId"), k -> new ArrayList<>()).add(s);
        }
        List<CompletableFuture<Integer>> sends = new ArrayList<>();
        for (Row n : due) {
            Ringing r = ringing(n.str("severity"));
            int ring = n.integer("pushCount") + 1;
            Instant next = ring < r.rings() && r.every() != null ? now.plus(r.every()) : null;
            jdbc.update("UPDATE notifications SET push_count = :c, push_due_at = :next WHERE id = :id",
                    SqlRows.bind(map("c", ring, "next", next, "id", n.lng("id"))));
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("id", n.lng("id"));
            msg.put("title", clip(n.str("title"), 150));
            msg.put("body", clip(n.str("body"), 700));
            msg.put("link", n.str("link"));
            msg.put("severity", n.str("severity"));
            msg.put("event", n.str("eventType"));
            msg.put("ring", ring);
            msg.put("rings", r.rings());
            msg.put("unread", n.lng("unread"));
            msg.put("ack", ackToken(n.lng("tenantId"), n.lng("userId"), n.lng("id")));
            msg.put("sentAt", now.toString());
            byte[] payload = bytes(msg);
            for (Row s : subsByUser.getOrDefault(n.lng("tenantId") + ":" + n.lng("userId"), List.of())) {
                sends.add(send(s, payload, r, "n" + n.lng("id")));
            }
        }
        sends.forEach(PushService::join);
        return sends.size();
    }

    // ------------------------------------------------------------------ sending

    private CompletableFuture<Integer> send(Row sub, byte[] payload, Ringing r, String topic) {
        String endpoint = sub.str("endpoint");
        try {
            URI uri = checkEndpoint(endpoint);
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("TTL", String.valueOf(r.ttlSeconds()))
                    .header("Urgency", r.urgency())
                    .header("Topic", topic)
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("Authorization", vapid(uri))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(WebPushCrypto.encrypt(payload, sub.str("p256dh"), sub.str("authSecret"))))
                    .build();
            return http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .thenApply(res -> { record(sub, res.statusCode(), res.body()); return res.statusCode(); })
                    .exceptionally(e -> { record(sub, 0, e.getMessage()); return 0; });
        } catch (RuntimeException e) {
            record(sub, 0, e.getMessage());
            return CompletableFuture.completedFuture(0);
        }
    }

    private void record(Row sub, int status, String detail) {
        long id = sub.lng("id");
        if (status / 100 == 2) {
            jdbc.update("UPDATE push_subscriptions SET last_success_at = :now, failure_count = 0, last_error = NULL WHERE id = :id",
                    SqlRows.bind(map("now", Clock.now(), "id", id)));
        } else if (status == 404 || status == 410) {
            // The browser revoked the subscription (permission withdrawn, app uninstalled, data cleared).
            jdbc.update("DELETE FROM push_subscriptions WHERE id = :id", SqlRows.bind(map("id", id)));
        } else {
            String error = clip((status == 0 ? "" : "HTTP " + status + ": ") + (detail == null ? "" : detail), 250);
            jdbc.update("UPDATE push_subscriptions SET failure_count = failure_count + 1, last_error = :e WHERE id = :id",
                    SqlRows.bind(map("e", error, "id", id)));
            jdbc.update("DELETE FROM push_subscriptions WHERE id = :id AND failure_count >= :max", SqlRows.bind(map("id", id, "max", MAX_FAILURES)));
            log.warn("Push to device {} failed: {}", id, error);
        }
    }

    private String vapid(URI endpoint) {
        String audience = endpoint.getScheme() + "://" + endpoint.getHost() + (endpoint.getPort() > 0 ? ":" + endpoint.getPort() : "");
        long nowSec = Clock.now().getEpochSecond();
        String[] cached = vapidCache.get(audience);
        if (cached != null && Long.parseLong(cached[1]) > nowSec + 3600) return cached[0];
        String[] k = keys();
        long exp = nowSec + 12 * 3600;
        String header = WebPushCrypto.vapidAuthorization(audience, props.push().subject(), k[0], k[1], exp);
        vapidCache.put(audience, new String[] {header, String.valueOf(exp)});
        return header;
    }

    /** Only HTTPS endpoints at the known browser push services: the server never calls an address a user chose. */
    private URI checkEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("PUSH_ENDPOINT", "This browser's push address is not valid.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean allowed = props.push().allowedHosts().stream().map(h -> h.trim().toLowerCase(Locale.ROOT))
                .anyMatch(h -> !h.isEmpty() && (host.equals(h) || host.endsWith("." + h)));
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null || !allowed) {
            throw ApiException.badRequest("PUSH_ENDPOINT", "Notifications from this browser's push service are not supported.");
        }
        return uri;
    }

    // ------------------------------------------------------------------ helpers

    private static String service(String endpoint) {
        String host = URI.create(endpoint).getHost();
        if (host == null) return "Unknown";
        if (host.endsWith("push.apple.com")) return "Safari / iPhone";
        if (host.endsWith("mozilla.com")) return "Firefox";
        if (host.endsWith("notify.windows.com")) return "Edge";
        if (host.endsWith("googleapis.com")) return "Chrome / Android";
        return host;
    }

    private byte[] bytes(Map<String, Object> msg) {
        try {
            return json.writeValueAsBytes(msg);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] sign(String claims) {
        try {
            return WebPushCrypto.hmac(ackKey, claims.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean validAuth(String auth) {
        try {
            return WebPushCrypto.decode(auth).length == 16;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static String hash(String endpoint) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(endpoint.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static int join(CompletableFuture<Integer> f) {
        try {
            return f.get(15, TimeUnit.SECONDS);
        } catch (Exception e) {
            return 0;
        }
    }
}
