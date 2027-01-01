package com.inventrypro.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Talks to a free, self-hosted community WhatsApp gateway linked to the business's own WhatsApp number:
 * <ul>
 *   <li><b>WAHA</b> (WhatsApp HTTP API, free Core edition, https://waha.devlike.pro): {@code POST /api/sendText}
 *       with {@code X-Api-Key}; the session name defaults to {@code default}.</li>
 *   <li><b>Evolution API</b> (open source, https://doc.evolution-api.com): {@code POST /message/sendText/{instance}}
 *       with an {@code apikey} header.</li>
 * </ul>
 * The address is typed in by a business, so it must be a public HTTPS address (no private, loopback or cloud metadata
 * addresses) and redirects are never followed.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WhatsAppGateway {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private final AppProperties props;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public enum Provider { CLICK_TO_CHAT, WAHA, EVOLUTION }

    public record Connection(Provider provider, String baseUrl, String apiKey, String instance) {}

    public record Result(boolean ok, String messageId, String error) {
        static Result ok(String id) { return new Result(true, id, null); }
        static Result failed(String error) { return new Result(false, null, error.length() > 290 ? error.substring(0, 290) : error); }
    }

    /** Checks that the gateway is reachable and its WhatsApp session is connected. */
    public Result check(Connection c) {
        try {
            HttpResponse<String> r = switch (c.provider()) {
                case WAHA -> call(c, "GET", "/api/sessions/" + enc(session(c)), null, "X-Api-Key");
                case EVOLUTION -> call(c, "GET", "/instance/connectionState/" + enc(c.instance()), null, "apikey");
                case CLICK_TO_CHAT -> throw new IllegalArgumentException("Click to chat needs no gateway");
            };
            if (r.statusCode() == 401 || r.statusCode() == 403) return Result.failed("The gateway refused the API key.");
            if (r.statusCode() == 404) return Result.failed("The gateway has no session or instance called \"" + (c.provider() == Provider.WAHA ? session(c) : c.instance()) + "\".");
            if (r.statusCode() >= 300) return Result.failed("The gateway answered " + r.statusCode() + ".");
            JsonNode body = parse(r.body());
            String state = c.provider() == Provider.WAHA ? body.path("status").asText("") : body.path("instance").path("state").asText(body.path("state").asText(""));
            boolean connected = c.provider() == Provider.WAHA ? "WORKING".equalsIgnoreCase(state) : "open".equalsIgnoreCase(state);
            if (!connected) {
                return Result.failed("The gateway is reachable but WhatsApp is not linked yet (state: " + (state.isBlank() ? "unknown" : state)
                        + "). Open the gateway's dashboard and scan the QR code with the business phone.");
            }
            return Result.ok(null);
        } catch (ApiException e) {
            return Result.failed(e.getMessage());
        } catch (IOException e) {
            return Result.failed("The gateway could not be reached: " + e.getClass().getSimpleName() + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("Interrupted.");
        }
    }

    /** Sends one text message. {@code phone} is digits only, with the country code (e.g. 2348012345678). */
    public Result sendText(Connection c, String phone, String text) {
        try {
            HttpResponse<String> r = switch (c.provider()) {
                case WAHA -> call(c, "POST", "/api/sendText",
                        Map.of("session", session(c), "chatId", phone + "@c.us", "text", text), "X-Api-Key");
                case EVOLUTION -> call(c, "POST", "/message/sendText/" + enc(c.instance()),
                        Map.of("number", phone, "text", text), "apikey");
                case CLICK_TO_CHAT -> throw new IllegalArgumentException("Click to chat is sent from the person's own device");
            };
            if (r.statusCode() >= 200 && r.statusCode() < 300) {
                JsonNode b = parse(r.body());
                String id = b.path("id").isTextual() ? b.path("id").asText()
                        : b.path("id").path("_serialized").asText(b.path("key").path("id").asText(null));
                return Result.ok(id);
            }
            if (r.statusCode() == 401 || r.statusCode() == 403) return Result.failed("The gateway refused the API key.");
            String detail = parse(r.body()).path("message").asText("");
            return Result.failed("The gateway answered " + r.statusCode() + (detail.isBlank() ? "." : ": " + detail));
        } catch (ApiException e) {
            return Result.failed(e.getMessage());
        } catch (IOException e) {
            return Result.failed("The gateway could not be reached: " + e.getClass().getSimpleName() + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("Interrupted.");
        }
    }

    /** A file with a few words. Some free gateway editions send text only; the caller then sends a link instead. */
    public Result sendFile(Connection c, String phone, String caption, String name, String type, byte[] bytes) {
        String data = java.util.Base64.getEncoder().encodeToString(bytes);
        try {
            HttpResponse<String> r = switch (c.provider()) {
                case WAHA -> call(c, "POST", "/api/sendFile", Map.of("session", session(c), "chatId", phone + "@c.us", "caption", caption, "file", Map.of("mimetype", type, "filename", name, "data", data)), "X-Api-Key");
                case EVOLUTION -> call(c, "POST", "/message/sendMedia/" + enc(c.instance()), Map.of("number", phone, "mediatype", "document", "mimetype", type, "caption", caption, "media", data, "fileName", name), "apikey");
                case CLICK_TO_CHAT -> throw new IllegalArgumentException("Click to chat is sent from the person's own device");
            };
            return r.statusCode() >= 200 && r.statusCode() < 300 ? Result.ok(null) : Result.failed("The gateway answered " + r.statusCode() + ".");
        } catch (ApiException e) {
            return Result.failed(e.getMessage());
        } catch (IOException e) {
            return Result.failed("The gateway could not be reached: " + e.getClass().getSimpleName() + ".");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("Interrupted.");
        }
    }

    private HttpResponse<String> call(Connection c, String method, String path, Object body, String keyHeader) throws IOException, InterruptedException {
        URI uri = URI.create(stripSlash(c.baseUrl()) + path);
        checkAddress(uri);
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json");
        if (c.apiKey() != null && !c.apiKey().isBlank()) b.header(keyHeader, c.apiKey());
        if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
        else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** Rejects addresses a business must not make the server call: anything that is not a public HTTPS host. */
    public void checkAddress(URI uri) {
        boolean allowPrivate = props.whatsapp() != null && props.whatsapp().allowPrivateHosts();
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("https") && !(allowPrivate && scheme.equals("http"))) {
            throw ApiException.badRequest("GATEWAY_URL", "The gateway address must start with https://");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) throw ApiException.badRequest("GATEWAY_URL", "That gateway address is not valid.");
        if (allowPrivate) return;
        try {
            for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
                if (!isPublic(a)) throw ApiException.badRequest("GATEWAY_URL", "The gateway must be on a public internet address.");
            }
        } catch (UnknownHostException e) {
            throw ApiException.badRequest("GATEWAY_URL", "The gateway address " + uri.getHost() + " could not be found.");
        }
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int x = b[0] & 0xff, y = b[1] & 0xff;
            if (x == 0 || x == 10 || x == 127 || x >= 224) return false;
            if (x == 100 && y >= 64 && y <= 127) return false;        // carrier-grade NAT
            if (x == 169 && y == 254) return false;                    // link local, cloud metadata
            if (x == 192 && y == 0 && (b[2] & 0xff) == 0) return false; // IETF protocol assignments
            if (x == 198 && (y == 18 || y == 19)) return false;        // benchmarking
        }
        if (a instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) return false;                    // unique local fc00::/7
            boolean mapped = true;                                      // ::ffff:a.b.c.d
            for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return isPublic(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
        }
        return true;
    }

    private JsonNode parse(String body) {
        try {
            return body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
        } catch (IOException e) {
            return json.createObjectNode();
        }
    }

    private static String session(Connection c) {
        return c.instance() == null || c.instance().isBlank() ? "default" : c.instance();
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String stripSlash(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }
}
