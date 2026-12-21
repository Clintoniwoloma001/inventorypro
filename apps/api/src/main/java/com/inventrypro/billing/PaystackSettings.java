package com.inventrypro.billing;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.SecretBox;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.inventrypro.common.SqlRows.map;

/**
 * Paystack credentials, entered by a super administrator in the platform settings panel. Secret keys are sealed with
 * AES-256-GCM before they reach the database and are never sent back to a browser; the panel only sees the last four
 * characters. Read on every use, so a change takes effect on the next payment without a restart.
 *
 * <p>A secret key in the PAYSTACK_SECRET_KEY environment variable is used only while no key has been saved here.
 */
@Component
@RequiredArgsConstructor
public class PaystackSettings {
    public static final String PROVIDER = "PAYSTACK";

    public enum Mode { TEST, LIVE }

    public record Keys(Mode mode, String publicKey, String secretKey, boolean fromEnvironment) {}

    /** Blank key fields leave the stored key unchanged; the clear flags remove a mode's keys. */
    public record Form(boolean enabled, @NotNull Mode mode,
                       @Size(max = 200) String testPublicKey, @Size(max = 200) String testSecretKey,
                       @Size(max = 200) String livePublicKey, @Size(max = 200) String liveSecretKey,
                       boolean clearTestKeys, boolean clearLiveKeys) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final SecretBox box;
    private final AppProperties props;

    private Row row() {
        return jdbc.query("SELECT * FROM payment_gateway_settings WHERE provider = :p", Map.of("p", PROVIDER), SqlRows.MAPPER)
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("payment_gateway_settings row for PAYSTACK is missing"));
    }

    private static boolean saved(Row r) {
        return r.get("testSecretKey") != null || r.get("liveSecretKey") != null;
    }

    private Optional<Keys> environment() {
        var cfg = props.payments() == null ? null : props.payments().paystack();
        String key = cfg == null || cfg.secretKey() == null ? "" : cfg.secretKey().trim();
        if (key.startsWith("sk_test_")) return Optional.of(new Keys(Mode.TEST, null, key, true));
        if (key.startsWith("sk_live_")) return Optional.of(new Keys(Mode.LIVE, null, key, true));
        return Optional.empty();
    }

    private Optional<Keys> stored(Row r, Mode mode) {
        String prefix = mode == Mode.TEST ? "test" : "live";
        String secret = r.str(prefix + "SecretKey");
        return secret == null ? Optional.empty() : Optional.of(new Keys(mode, r.str(prefix + "PublicKey"), box.open(secret), false));
    }

    /** The keys new payments use, or empty when Paystack is switched off or has no secret key for its selected mode. */
    public Optional<Keys> active() {
        Row r = row();
        if (saved(r)) return r.bool("enabled") ? stored(r, Mode.valueOf(r.str("mode"))) : Optional.empty();
        return environment();
    }

    /**
     * The secret key for one mode, whether or not Paystack is currently switched on, so that a payment that was already
     * started can still be verified after an administrator turns payments off or changes mode.
     */
    public Optional<String> secret(Mode mode) {
        Row r = row();
        if (saved(r)) return stored(r, mode).map(Keys::secretKey);
        return environment().filter(k -> k.mode() == mode).map(Keys::secretKey);
    }

    /** Paystack signs each webhook with the secret key of the mode the event came from. */
    public List<String> signingKeys() {
        List<String> keys = new ArrayList<>();
        for (Mode m : Mode.values()) secret(m).ifPresent(keys::add);
        return keys;
    }

    /** What the settings panel shows. Secret keys appear only as their last four characters. */
    public Map<String, Object> view() {
        Row r = row();
        Optional<Keys> env = saved(r) ? Optional.empty() : environment();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", PROVIDER);
        out.put("enabled", saved(r) ? r.bool("enabled") : env.isPresent());
        out.put("mode", env.map(k -> k.mode().name()).orElse(r.str("mode")));
        out.put("active", active().isPresent());
        out.put("usingEnvironmentKey", env.isPresent());
        out.put("test", Map.of("publicKey", nz(r.str("testPublicKey")), "secretKeyHint", hint(r.str("testSecretKey")), "hasSecretKey", r.get("testSecretKey") != null));
        out.put("live", Map.of("publicKey", nz(r.str("livePublicKey")), "secretKeyHint", hint(r.str("liveSecretKey")), "hasSecretKey", r.get("liveSecretKey") != null));
        out.put("lastCheck", r.get("lastCheckedAt") == null ? null : map("at", r.instant("lastCheckedAt"), "mode", r.str("lastCheckMode"),
                "ok", r.bool("lastCheckOk"), "message", r.str("lastCheckMessage")));
        out.put("webhookUrl", trimSlash(props.apiUrl()) + "/api/webhooks/payments/paystack");
        out.put("callbackUrl", trimSlash(props.webUrl()) + "/app/billing/return");
        out.put("updatedAt", r.instant("updatedAt"));
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String trimSlash(String s) {
        return s == null ? "" : s.replaceAll("/+$", "");
    }

    private String hint(String sealed) {
        if (sealed == null) return "";
        String plain = box.open(sealed);
        return plain.substring(0, Math.min(8, plain.length())) + "••••••••" + plain.substring(Math.max(0, plain.length() - 4));
    }

    /** A validated form, not yet stored. {@code selectedSecret} is the plain key of the mode being switched on, for a connection check. */
    public record Pending(Form form, String testPublic, String testSecret, String livePublic, String liveSecret, String selectedSecret) {}

    /** Validates the form without storing anything, so a key Paystack rejects is never saved or switched on. */
    public Pending prepare(Form f) {
        Row r = row();
        String testPublic = keep(f.clearTestKeys(), f.testPublicKey(), r.str("testPublicKey"), "pk_test_", "test public key", false);
        String testSecret = keep(f.clearTestKeys(), f.testSecretKey(), r.str("testSecretKey"), "sk_test_", "test secret key", true);
        String livePublic = keep(f.clearLiveKeys(), f.livePublicKey(), r.str("livePublicKey"), "pk_live_", "live public key", false);
        String liveSecret = keep(f.clearLiveKeys(), f.liveSecretKey(), r.str("liveSecretKey"), "sk_live_", "live secret key", true);
        String selected = f.mode() == Mode.TEST ? testSecret : liveSecret;
        if (f.enabled() && selected == null) {
            throw ApiException.badRequest("SECRET_KEY_REQUIRED", "Enter the " + f.mode().name().toLowerCase() + " secret key before switching Paystack on in "
                    + f.mode().name().toLowerCase() + " mode.");
        }
        return new Pending(f, testPublic, testSecret, livePublic, liveSecret, f.enabled() ? box.open(selected) : null);
    }

    public void apply(Pending p, Long adminId) {
        jdbc.update("""
                UPDATE payment_gateway_settings SET enabled = :e, mode = :m, test_public_key = :tp, test_secret_key = :ts,
                       live_public_key = :lp, live_secret_key = :ls, updated_by = :a, updated_at = :now WHERE provider = :p""",
                SqlRows.bind(map("e", p.form().enabled(), "m", p.form().mode(), "tp", p.testPublic(), "ts", p.testSecret(), "lp", p.livePublic(),
                        "ls", p.liveSecret(), "a", adminId, "now", Clock.now(), "p", PROVIDER)));
    }

    /** New value if one was typed (checked and, for secrets, sealed); otherwise the stored value, unless the mode is being cleared. */
    private String keep(boolean clear, String typed, String stored, String prefix, String label, boolean secret) {
        if (clear) return null;
        String v = typed == null ? "" : typed.trim();
        if (v.isEmpty()) return stored;
        if (!v.startsWith(prefix) || v.length() < prefix.length() + 10 || !v.matches("[A-Za-z0-9_]+")) {
            throw ApiException.badRequest("INVALID_KEY", "The " + label + " should start with " + prefix + ". Copy it from Paystack: Settings > API Keys & Webhooks.");
        }
        return secret ? box.seal(v) : v;
    }

    public void recordCheck(Mode mode, boolean ok, String message) {
        jdbc.update("""
                UPDATE payment_gateway_settings SET last_checked_at = :now, last_check_mode = :m, last_check_ok = :ok, last_check_message = :msg
                 WHERE provider = :p""", SqlRows.bind(map("now", Clock.now(), "m", mode, "ok", ok,
                "msg", message != null && message.length() > 300 ? message.substring(0, 300) : message, "p", PROVIDER)));
    }
}
