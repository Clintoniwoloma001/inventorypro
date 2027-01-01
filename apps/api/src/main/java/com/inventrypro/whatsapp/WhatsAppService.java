package com.inventrypro.whatsapp;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SecretBox;
import com.inventrypro.tenancy.TenantDb;
import com.inventrypro.whatsapp.WhatsAppGateway.Connection;
import com.inventrypro.whatsapp.WhatsAppGateway.Provider;
import com.inventrypro.whatsapp.WhatsAppGateway.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

/**
 * WhatsApp messages from a business to its customers: one at a time from a customer's page, or a bulk message to all
 * customers, to those who owe money, or to a chosen list. See V15__whatsapp_messaging.sql for the two ways of sending.
 */
@Service
@RequiredArgsConstructor
public class WhatsAppService {
    static final int MAX_RECIPIENTS = 2000;
    static final int PAUSE_AFTER_FAILURES = 5;
    /** Well past the gateway's own timeouts: a message still "sending" after this was cut off by a restart. */
    static final Duration INTERRUPTED_AFTER = Duration.ofMinutes(2);
    private static final String BALANCE = """
            COALESCE((SELECT SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END) FROM open_items o
                       WHERE o.tenant_id = c.tenant_id AND o.customer_id = c.id), 0)""";

    private final TenantDb db;
    private final WhatsAppGateway gateway;
    private final SecretBox secrets;
    private final AuditService audit;
    private final com.inventrypro.orders.OnlineOrderService orders;

    public record SettingsForm(Provider provider, String baseUrl, String apiKey, String instanceName, String defaultCountryCode, Integer delaySeconds) {}

    public record SendForm(Long customerId, String phone, String message, List<Long> productIds, Long warehouseId) {}

    public record CampaignForm(String name, String message, String audience, List<Long> customerIds, List<Long> productIds, Long warehouseId) {}

    // ------------------------------------------------------------------ settings

    @Transactional(readOnly = true)
    public Row settings() {
        Row s = stored();
        return new Row().with("provider", s.str("provider")).with("baseUrl", s.str("baseUrl")).with("instanceName", s.str("instanceName"))
                .with("hasApiKey", s.str("apiKeySealed") != null).with("defaultCountryCode", s.str("defaultCountryCode"))
                .with("delaySeconds", s.integer("delaySeconds")).with("lastCheckedAt", s.get("lastCheckedAt"))
                .with("lastCheckOk", s.get("lastCheckOk")).with("lastCheckMessage", s.str("lastCheckMessage"))
                .with("businessName", businessName());
    }

    @Transactional
    public Row saveSettings(SettingsForm f) {
        Provider provider = f.provider() == null ? Provider.CLICK_TO_CHAT : f.provider();
        String cc = f.defaultCountryCode() == null || f.defaultCountryCode().isBlank() ? "234" : f.defaultCountryCode().replaceAll("[^0-9]", "");
        if (cc.isEmpty() || cc.length() > 4) throw ApiException.badRequest("COUNTRY_CODE", "The country code is 1 to 4 digits, for example 234 for Nigeria.");
        int delay = f.delaySeconds() == null ? 8 : f.delaySeconds();
        if (delay < 3 || delay > 120) throw ApiException.badRequest("DELAY", "Wait between 3 and 120 seconds between bulk messages.");
        Row current = stored();
        String url = blank(f.baseUrl()) ? null : WhatsAppGateway.stripSlash(f.baseUrl());
        String instance = blank(f.instanceName()) ? null : f.instanceName().trim();
        String sealed = blank(f.apiKey()) ? current.str("apiKeySealed") : secrets.seal(f.apiKey().trim());
        if (provider != Provider.CLICK_TO_CHAT) {
            if (url == null) throw ApiException.badRequest("GATEWAY_URL", "Enter the address of your WhatsApp gateway.");
            try {
                gateway.checkAddress(URI.create(url));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("GATEWAY_URL", "That gateway address is not valid.");
            }
            if (provider == Provider.EVOLUTION && instance == null) throw ApiException.badRequest("INSTANCE", "Enter the Evolution API instance name.");
        }
        Map<String, Object> cols = map("provider", provider, "base_url", url, "api_key_sealed", sealed, "instance_name", instance,
                "default_country_code", cc, "delay_seconds", delay, "updated_by", Principals.userIdOrNull(), "updated_at", Clock.now());
        if (current.get("createdAt") == null) {
            cols.put("created_at", Clock.now());
            db.insert("whatsapp_settings", cols);
        } else {
            StringBuilder set = new StringBuilder();
            cols.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
            db.update("UPDATE whatsapp_settings SET " + set.substring(0, set.length() - 2) + " WHERE tenant_id = :tenantId", cols);
        }
        audit.record("WHATSAPP_SETTINGS_SAVED", "ORGANISATION", null, "WhatsApp sending set to " + label(provider));
        return settings();
    }

    /** Checks the gateway and remembers the result, so the settings page can show whether WhatsApp is linked. */
    public Row test() {
        Row s = stored();
        Provider p = Provider.valueOf(s.str("provider"));
        if (p == Provider.CLICK_TO_CHAT) return new Row().with("ok", true).with("message", "Click to chat needs no setup.");
        Result r = gateway.check(connection(s));
        String message = r.ok() ? "Connected. WhatsApp is linked and ready to send." : r.error();
        db.update("""
                UPDATE whatsapp_settings SET last_checked_at = :now, last_check_ok = :ok, last_check_message = :m
                 WHERE tenant_id = :tenantId""", map("now", Clock.now(), "ok", r.ok(), "m", message));
        return new Row().with("ok", r.ok()).with("message", message);
    }

    // ------------------------------------------------------------------ one message

    /**
     * Sends one message. With a gateway it is sent now; with click to chat the answer carries the wa.me link the
     * person's device opens, and the message is logged as handed over.
     */
    public Row send(SendForm f) {
        String text = text(f.message()).replace("{business}", businessName());
        Row s = stored();
        Provider provider = Provider.valueOf(s.str("provider"));
        Row customer = f.customerId() == null ? null
                : db.require("Customer", "SELECT id, name, phone FROM customers WHERE tenant_id = :tenantId AND id = :id", map("id", f.customerId()));
        String raw = !blank(f.phone()) ? f.phone() : customer == null ? null : customer.str("phone");
        String phone = PhoneNumbers.normalise(raw, s.str("defaultCountryCode"));
        if (phone == null) throw ApiException.badRequest("PHONE", blank(raw) ? "This customer has no phone number." : "\"" + raw + "\" is not a phone number WhatsApp can use.");
        if (customer != null) text = personalise(text, customer.str("name"), text.contains("{balance}") ? balance(customer.lng("id")) : null);
        text = withProducts(text, f.productIds(), f.warehouseId());
        long id = db.insertDoc("whatsapp_messages", map("customer_id", f.customerId(), "recipient_name", customer == null ? null : customer.str("name"),
                "phone", phone, "body", text, "provider", provider, "status", provider == Provider.CLICK_TO_CHAT ? "OPENED" : "SENDING"));
        Row out = new Row().with("id", id).with("provider", provider).with("phone", phone).with("link", link(phone, text));
        if (provider == Provider.CLICK_TO_CHAT) {
            db.update("UPDATE whatsapp_messages SET sent_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
            return out.with("status", "OPENED");
        }
        Result r = gateway.sendText(connection(s), phone, text);
        record(id, r);
        if (!r.ok()) throw ApiException.rule("WHATSAPP_FAILED", "WhatsApp message not sent: " + r.error());
        return out.with("status", "SENT");
    }

    @Transactional(readOnly = true)
    public PageResult messages(Long customerId, int page, int size) {
        return db.page("m.id, m.campaign_id, m.customer_id, m.recipient_name, m.phone, m.body, m.provider, m.status, m.error, m.sent_at, m.created_at, u.full_name AS sent_by",
                "FROM whatsapp_messages m LEFT JOIN users u ON u.tenant_id = m.tenant_id AND u.id = m.created_by WHERE m.tenant_id = :tenantId"
                        + " AND (CAST(:c AS bigint) IS NULL OR m.customer_id = :c) AND m.campaign_id IS NULL",
                "m.id DESC", map("c", customerId), page, size);
    }

    // ------------------------------------------------------------------ bulk

    /** How many customers a bulk message would reach, and how many of them have a usable number. */
    @Transactional(readOnly = true)
    public Row audience(String audience, List<Long> ids) {
        Row s = stored();
        List<Row> people = recipients(audience, ids, false);
        long usable = people.stream().filter(r -> PhoneNumbers.normalise(r.str("phone"), s.str("defaultCountryCode")) != null).count();
        return new Row().with("customers", people.size()).with("withPhone", usable);
    }

    @Transactional
    public Row createCampaign(CampaignForm f) {
        String text = text(f.message()).replace("{business}", businessName());
        String audience = f.audience() == null ? "ALL" : f.audience().toUpperCase(Locale.ROOT);
        if (!List.of("ALL", "OWING", "SELECTED").contains(audience)) throw ApiException.badRequest("AUDIENCE", "Choose who receives the message.");
        String name = blank(f.name()) ? "Message of " + Clock.today("Africa/Lagos") : f.name().trim();
        if (name.length() > 120) name = name.substring(0, 120);
        Row s = stored();
        Provider provider = Provider.valueOf(s.str("provider"));
        List<Row> people = recipients(audience, f.customerIds(), text.contains("{balance}"));
        if (people.isEmpty()) throw ApiException.rule("NO_RECIPIENTS", "No customers match. Add customers with phone numbers first.");
        if (people.size() > MAX_RECIPIENTS) throw ApiException.rule("TOO_MANY", "A bulk message can go to at most " + MAX_RECIPIENTS + " customers at a time.");
        text = withProducts(text, f.productIds(), f.warehouseId());
        Instant now = Clock.now();
        long id = db.insertDoc("whatsapp_campaigns", map("name", name, "message", text, "audience", audience, "provider", provider, "status", "SENDING",
                "total", people.size(), "next_send_at", now));
        Set<String> seen = new HashSet<>();
        int skipped = 0;
        for (Row c : people) {
            String phone = PhoneNumbers.normalise(c.str("phone"), s.str("defaultCountryCode"));
            String reason = phone == null ? (blank(c.str("phone")) ? "No phone number" : "Not a usable phone number") : !seen.add(phone) ? "Same number as another customer" : null;
            String body = personalise(text, c.str("name"), c.get("balance") == null ? null : c.dec("balance"));
            db.insertDoc("whatsapp_messages", map("campaign_id", id, "customer_id", c.lng("id"), "recipient_name", c.str("name"),
                    "phone", phone == null ? (c.str("phone") == null ? "" : c.str("phone").length() > 20 ? c.str("phone").substring(0, 20) : c.str("phone")) : phone,
                    "body", body, "provider", provider, "status", reason == null ? "QUEUED" : "SKIPPED", "error", reason));
            if (reason != null) skipped++;
        }
        db.update("UPDATE whatsapp_campaigns SET skipped = :s WHERE tenant_id = :tenantId AND id = :id", map("s", skipped, "id", id));
        if (skipped == people.size()) finish(id, "COMPLETED", "None of these customers has a usable phone number.");
        audit.record("WHATSAPP_BULK_CREATED", "WHATSAPP_CAMPAIGN", id, "Bulk WhatsApp \"" + name + "\" to " + (people.size() - skipped) + " customer(s)");
        return campaign(id);
    }

    @Transactional(readOnly = true)
    public PageResult campaigns(int page, int size) {
        return db.page("c.id, c.name, c.audience, c.provider, c.status, c.status_reason, c.total, c.sent, c.failed, c.skipped, c.created_at, c.completed_at, u.full_name AS created_by_name",
                "FROM whatsapp_campaigns c LEFT JOIN users u ON u.tenant_id = c.tenant_id AND u.id = c.created_by WHERE c.tenant_id = :tenantId",
                "c.id DESC", map(), page, size);
    }

    @Transactional(readOnly = true)
    public Row campaign(long id) {
        Row c = db.require("Bulk message", """
                SELECT id, name, message, audience, provider, status, status_reason, total, sent, failed, skipped, next_send_at, created_at, completed_at
                  FROM whatsapp_campaigns WHERE tenant_id = :tenantId AND id = :id""", map("id", id));
        List<Row> messages = db.list("""
                SELECT id, customer_id, recipient_name, phone, body, status, error, sent_at FROM whatsapp_messages
                 WHERE tenant_id = :tenantId AND campaign_id = :id ORDER BY id""", map("id", id));
        for (Row m : messages) if (!"SKIPPED".equals(m.str("status"))) m.with("link", link(m.str("phone"), m.str("body")));
        int delay = stored().integer("delaySeconds");
        long wait = Math.max(0, Duration.between(Clock.now(), c.instant("nextSendAt")).toSeconds());
        return c.with("queued", messages.stream().filter(m -> "QUEUED".equals(m.str("status"))).count())
                .with("delaySeconds", delay).with("waitSeconds", wait).with("messages", messages);
    }

    /**
     * Sends the next queued message of a gateway campaign, if its turn has come. Called by the screen while it is open
     * and by the background job, so the spacing is enforced here: whoever claims the slot sends, the other waits.
     */
    public Row sendNext(long id) {
        Row s = stored();
        Instant now = Clock.now();
        List<Row> slot = db.list("""
                UPDATE whatsapp_campaigns SET next_send_at = :next, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id AND status = 'SENDING' AND provider <> 'CLICK_TO_CHAT' AND next_send_at <= :now
                RETURNING id""", map("id", id, "now", now, "next", now.plusSeconds(s.integer("delaySeconds"))));
        if (slot.isEmpty()) return progress(id);
        failInterrupted(id, now);
        List<Row> next = db.list("""
                UPDATE whatsapp_messages SET status = 'SENDING', updated_at = :now
                 WHERE id = (SELECT id FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :c AND status = 'QUEUED'
                              ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED)
                   AND tenant_id = :tenantId
                RETURNING id, phone, body""", map("c", id, "now", now));
        if (next.isEmpty()) {
            if (db.count("SELECT COUNT(*) FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :c AND status = 'SENDING'", map("c", id)) == 0) {
                finish(id, "COMPLETED", null);
            }
            return progress(id);
        }
        Row m = next.getFirst();
        Result r = gateway.sendText(connection(s), m.str("phone"), m.str("body"));
        record(m.lng("id"), r);
        db.update("UPDATE whatsapp_campaigns SET sent = sent + :ok, failed = failed + :bad, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("ok", r.ok() ? 1 : 0, "bad", r.ok() ? 0 : 1, "now", Clock.now(), "id", id));
        if (!r.ok() && failuresInARow(id) >= PAUSE_AFTER_FAILURES) {
            db.update("UPDATE whatsapp_campaigns SET status = 'PAUSED', status_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'SENDING'",
                    map("r", "Paused after " + PAUSE_AFTER_FAILURES + " failures in a row. Last error: " + r.error(), "now", Clock.now(), "id", id));
        } else if (db.count("SELECT COUNT(*) FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :c AND status IN ('QUEUED','SENDING')", map("c", id)) == 0) {
            finish(id, "COMPLETED", null);
        }
        return progress(id);
    }

    /**
     * Closes messages the server was sending when it stopped (Vercel stops idle containers), which would otherwise keep the
     * campaign open for ever. They may have gone out, so they are marked failed for a person to retry, never resent here.
     */
    private void failInterrupted(long campaignId, Instant now) {
        int n = db.update("""
                UPDATE whatsapp_messages SET status = 'FAILED', error = 'Interrupted by a restart: it may have been sent. Check WhatsApp before retrying.', updated_at = :now
                 WHERE tenant_id = :tenantId AND campaign_id = :c AND status = 'SENDING' AND updated_at < :cutoff""",
                map("c", campaignId, "now", now, "cutoff", now.minus(INTERRUPTED_AFTER)));
        if (n > 0) db.update("UPDATE whatsapp_campaigns SET failed = failed + :n WHERE tenant_id = :tenantId AND id = :id", map("n", n, "id", campaignId));
    }

    /** Click to chat: the person opened this message in WhatsApp on their device. */
    @Transactional
    public Row opened(long campaignId, long messageId) {
        int n = db.update("""
                UPDATE whatsapp_messages SET status = 'OPENED', sent_at = :now, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :m AND campaign_id = :c AND status = 'QUEUED'""", map("now", Clock.now(), "m", messageId, "c", campaignId));
        if (n == 1) {
            db.update("UPDATE whatsapp_campaigns SET sent = sent + 1, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", campaignId));
            if (db.count("SELECT COUNT(*) FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :c AND status = 'QUEUED'", map("c", campaignId)) == 0) {
                finish(campaignId, "COMPLETED", null);
            }
        }
        return progress(campaignId);
    }

    @Transactional
    public Row pause(long id, boolean pause) {
        if (pause) {
            db.updateOne("UPDATE whatsapp_campaigns SET status = 'PAUSED', status_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'SENDING'",
                    map("r", "Paused by " + Principals.current().map(p -> p.name()).orElse("staff"), "now", Clock.now(), "id", id), "NOT_SENDING", "This bulk message is not sending.");
        } else {
            db.updateOne("UPDATE whatsapp_campaigns SET status = 'SENDING', status_reason = NULL, next_send_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'PAUSED'",
                    map("now", Clock.now(), "id", id), "NOT_PAUSED", "This bulk message is not paused.");
        }
        return campaign(id);
    }

    @Transactional
    public Row cancel(long id) {
        db.updateOne("UPDATE whatsapp_campaigns SET status = 'CANCELLED', completed_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('SENDING','PAUSED')",
                map("now", Clock.now(), "id", id), "FINISHED", "This bulk message has already finished.");
        db.update("UPDATE whatsapp_messages SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND campaign_id = :id AND status = 'QUEUED'",
                map("now", Clock.now(), "id", id));
        audit.record("WHATSAPP_BULK_CANCELLED", "WHATSAPP_CAMPAIGN", id, "Cancelled a bulk WhatsApp message");
        return campaign(id);
    }

    /** Puts failed messages back in the queue (after fixing the gateway, for example). */
    @Transactional
    public Row retryFailed(long id) {
        int n = db.update("UPDATE whatsapp_messages SET status = 'QUEUED', error = NULL, updated_at = :now WHERE tenant_id = :tenantId AND campaign_id = :id AND status = 'FAILED'",
                map("now", Clock.now(), "id", id));
        if (n > 0) {
            db.update("""
                    UPDATE whatsapp_campaigns SET failed = failed - :n, status = 'SENDING', status_reason = NULL, completed_at = NULL, next_send_at = :now, updated_at = :now
                     WHERE tenant_id = :tenantId AND id = :id AND status <> 'CANCELLED'""", map("n", n, "now", Clock.now(), "id", id));
        }
        return campaign(id);
    }

    /** Gateway campaigns whose next message is due, across all businesses, for the background job. */
    public static final String DUE_CAMPAIGNS = """
            SELECT c.tenant_id, c.id FROM whatsapp_campaigns c JOIN tenants t ON t.id = c.tenant_id
             WHERE c.status = 'SENDING' AND c.provider <> 'CLICK_TO_CHAT' AND c.next_send_at <= :now AND t.status = 'ACTIVE'
             ORDER BY c.next_send_at LIMIT 50""";

    // ------------------------------------------------------------------ helpers

    private Row progress(long id) {
        Row c = db.require("Bulk message", "SELECT id, status, status_reason, total, sent, failed, skipped, next_send_at FROM whatsapp_campaigns WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        long queued = db.count("SELECT COUNT(*) FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :id AND status = 'QUEUED'", map("id", id));
        long wait = Math.max(0, Duration.between(Clock.now(), c.instant("nextSendAt")).toSeconds());
        return c.with("queued", queued).with("waitSeconds", wait);
    }

    private void finish(long id, String status, String reason) {
        db.update("UPDATE whatsapp_campaigns SET status = :s, status_reason = :r, completed_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('SENDING','PAUSED')",
                map("s", status, "r", reason, "now", Clock.now(), "id", id));
    }

    private long failuresInARow(long campaignId) {
        List<Row> last = db.list("""
                SELECT status FROM whatsapp_messages WHERE tenant_id = :tenantId AND campaign_id = :c AND status IN ('SENT','FAILED')
                 ORDER BY updated_at DESC, id DESC LIMIT :n""", map("c", campaignId, "n", PAUSE_AFTER_FAILURES));
        return last.stream().takeWhile(r -> "FAILED".equals(r.str("status"))).count();
    }

    private void record(long messageId, Result r) {
        db.update("""
                UPDATE whatsapp_messages SET status = :s, error = :e, provider_message_id = :pid, sent_at = :sent, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id""",
                map("s", r.ok() ? "SENT" : "FAILED", "e", r.error(), "pid", r.messageId() == null ? null : r.messageId().length() > 160 ? r.messageId().substring(0, 160) : r.messageId(),
                        "sent", r.ok() ? Clock.now() : null, "now", Clock.now(), "id", messageId));
    }

    private List<Row> recipients(String audience, List<Long> ids, boolean withBalance) {
        String balance = withBalance || "OWING".equals(audience) ? ", " + BALANCE + " AS balance" : "";
        String base = "SELECT c.id, c.name, c.phone" + balance + " FROM customers c WHERE c.tenant_id = :tenantId AND c.status = 'ACTIVE'";
        return switch (audience == null ? "ALL" : audience) {
            case "OWING" -> db.list(base + " AND " + BALANCE + " > 0 ORDER BY c.name, c.id LIMIT :max", map("max", MAX_RECIPIENTS + 1));
            case "SELECTED" -> {
                if (ids == null || ids.isEmpty()) yield List.of();
                yield db.list(base + " AND c.id IN (:ids) ORDER BY c.name, c.id", map("ids", ids.stream().distinct().limit(MAX_RECIPIENTS + 1).toList()));
            }
            default -> db.list(base + " AND c.phone IS NOT NULL AND TRIM(c.phone) <> '' ORDER BY c.name, c.id LIMIT :max", map("max", MAX_RECIPIENTS + 1));
        };
    }

    private BigDecimal balance(long customerId) {
        return db.decimal("SELECT " + BALANCE + " FROM customers c WHERE c.tenant_id = :tenantId AND c.id = :id", map("id", customerId));
    }

    private String personalise(String text, String name, BigDecimal balance) {
        String full = name == null ? "" : name.trim();
        String first = full.contains(" ") ? full.substring(0, full.indexOf(' ')) : full;
        String out = text.replace("{name}", full).replace("{first_name}", first);
        if (balance != null) out = out.replace("{balance}", money(balance));
        return out;
    }

    private String money(BigDecimal amount) {
        Row org = db.one("SELECT currency FROM organisations WHERE tenant_id = :tenantId", map()).orElse(new Row());
        String currency = org.str("currency") == null ? "NGN" : org.str("currency");
        String symbol = "NGN".equals(currency) ? "₦" : currency + " ";
        return symbol + String.format(Locale.ROOT, "%,.2f", amount);
    }

    private String businessName() {
        return db.one("SELECT name FROM organisations WHERE tenant_id = :tenantId", map()).map(r -> r.str("name")).orElse("");
    }

    private Row stored() {
        return db.one("SELECT * FROM whatsapp_settings WHERE tenant_id = :tenantId", map()).orElseGet(() -> new Row()
                .with("provider", "CLICK_TO_CHAT").with("defaultCountryCode", "234").with("delaySeconds", 8));
    }

    private Connection connection(Row s) {
        String sealed = s.str("apiKeySealed");
        return new Connection(Provider.valueOf(s.str("provider")), s.str("baseUrl"), sealed == null ? null : secrets.open(sealed), s.str("instanceName"));
    }

    /** The gateway, or null when messages are sent from the person's own device. */
    public Connection connected() {
        Row s = stored();
        return Provider.valueOf(s.str("provider")) == Provider.CLICK_TO_CHAT ? null : connection(s);
    }

    /** As WhatsApp writes it, or null when it is not a usable number. */
    public String number(String raw) {
        return PhoneNumbers.normalise(raw, stored().str("defaultCountryCode"));
    }

    public static String link(String phone, String text) {
        return "https://wa.me/" + phone + "?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The message with a link to each chosen product under it. */
    private String withProducts(String text, List<Long> productIds, Long warehouseId) {
        return productIds == null || productIds.isEmpty() ? text : text(text + "\n\n" + orders.messageLines(productIds, warehouseId));
    }

    private static String text(String message) {
        String t = message == null ? "" : message.strip();
        if (t.isEmpty()) throw ApiException.badRequest("MESSAGE", "Type the message.");
        if (t.length() > 4000) throw ApiException.badRequest("MESSAGE", "Keep the message under 4,000 characters.");
        return t;
    }

    private static String label(Provider p) {
        return switch (p) {
            case CLICK_TO_CHAT -> "click to chat";
            case WAHA -> "WAHA gateway";
            case EVOLUTION -> "Evolution API gateway";
        };
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
