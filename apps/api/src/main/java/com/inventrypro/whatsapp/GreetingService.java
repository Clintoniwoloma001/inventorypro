package com.inventrypro.whatsapp;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Birthday wishes and seasonal greetings, prepared by themselves on the day. With a gateway they are sent for the business;
 * with click to chat they wait as a bulk message and staff are told to open it and press send.
 */
@Service
@RequiredArgsConstructor
public class GreetingService {
    /** The hours the live server is woken for (see vercel.json). */
    static final List<Integer> HOURS = List.of(7, 13, 18);
    /** Nobody is messaged at night, even if the server only woke up then. */
    private static final int LATEST = 21;
    private static final int MAX_CUSTOM = 20;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

    private final TenantDb db;
    private final OrgSettings settings;
    private final WhatsAppService whatsapp;
    private final NotificationService notifications;
    private final AuditService audit;

    public record Item(@NotNull Greeting kind, @Size(max = 100) String name, @NotBlank @Size(max = 2000) String message, boolean enabled, LocalDate onDate) {}

    public record Form(@NotNull Integer sendHour, @NotNull @Size(max = 40) List<@Valid Item> items) {}

    @Transactional(readOnly = true)
    public Map<String, Object> view() {
        LocalDate today = settings.today();
        List<Row> saved = saved();
        Map<Greeting, Row> byKind = saved.stream().filter(r -> kind(r) != Greeting.CUSTOM).collect(Collectors.toMap(GreetingService::kind, Function.identity()));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Greeting g : Greeting.values()) {
            if (g == Greeting.CUSTOM) continue;
            Row r = byKind.get(g);
            items.add(item(g, g.label, r == null ? g.message : r.str("message"), r != null && r.bool("enabled"), r == null ? null : r.date("onDate"), today));
        }
        saved.stream().filter(r -> kind(r) == Greeting.CUSTOM).forEach(r -> items.add(item(Greeting.CUSTOM, r.str("name"), r.str("message"), r.bool("enabled"), r.date("onDate"), today)));
        Row reach = db.require("Customers", """
                SELECT COUNT(*) FILTER (WHERE phone IS NOT NULL AND TRIM(phone) <> '' AND NOT greetings_opt_out) AS reachable,
                       COUNT(*) FILTER (WHERE birth_month IS NOT NULL) AS with_birthday, COUNT(*) FILTER (WHERE greetings_opt_out) AS opted_out, COUNT(*) AS customers
                  FROM customers WHERE tenant_id = :tenantId AND status = 'ACTIVE'""", map());
        List<Row> birthdays = new ArrayList<>(db.list("SELECT id, name, phone, birth_month, birth_day FROM customers WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND birth_month IS NOT NULL AND NOT greetings_opt_out LIMIT 5000"));
        birthdays.forEach(b -> b.with("next", nextBirthday(today, b.integer("birthMonth"), b.integer("birthDay"))));
        birthdays.removeIf(b -> b.date("next").isAfter(today.plusDays(30)));
        birthdays.sort(Comparator.comparing((Row b) -> b.date("next")).thenComparing(b -> b.str("name")));
        return map("sendHour", hour(), "hours", HOURS, "items", items, "reach", reach, "birthdays", birthdays.subList(0, Math.min(50, birthdays.size())),
                "runs", db.list("SELECT greeting_key, run_date, recipients FROM whatsapp_greeting_runs WHERE tenant_id = :tenantId ORDER BY id DESC LIMIT 10"));
    }

    private static Map<String, Object> item(Greeting g, String name, String message, boolean enabled, LocalDate onDate, LocalDate today) {
        return map("kind", g, "name", name, "message", message, "enabled", enabled, "onDate", onDate, "needsDate", g.needsDate(), "nextDate", g.next(today, onDate));
    }

    @Transactional
    public Map<String, Object> save(Form f) {
        if (!HOURS.contains(f.sendHour())) throw ApiException.badRequest("HOUR", "Choose 07:00, 13:00 or 18:00.");
        if (f.items().stream().filter(i -> i.kind() == Greeting.CUSTOM).count() > MAX_CUSTOM) throw ApiException.badRequest("TOO_MANY", "Keep at most " + MAX_CUSTOM + " days of your own.");
        if (f.items().stream().filter(i -> i.kind() != Greeting.CUSTOM).map(Item::kind).distinct().count() != f.items().stream().filter(i -> i.kind() != Greeting.CUSTOM).count()) {
            throw ApiException.badRequest("REPEATED", "A greeting is listed twice.");
        }
        LocalDate today = settings.today();
        for (Item i : f.items()) {
            String name = i.kind() == Greeting.CUSTOM ? i.name() : i.kind().label;
            if (name == null || name.isBlank()) throw ApiException.badRequest("NAME", "Give each of your own days a name.");
            if (i.enabled() && i.kind().needsDate() && i.onDate() == null) throw ApiException.badRequest("DATE", "Choose the date of " + name.trim() + " before turning it on.");
        }
        List<String> before = saved().stream().filter(r -> r.bool("enabled")).map(r -> r.str("name")).toList();
        Instant now = Clock.now();
        db.update("""
                INSERT INTO whatsapp_greeting_settings (tenant_id, send_hour, updated_by, updated_at) VALUES (:tenantId, :h, :u, :now)
                ON CONFLICT (tenant_id) DO UPDATE SET send_hour = :h, updated_by = :u, updated_at = :now""", map("h", f.sendHour(), "u", Principals.userIdOrNull(), "now", now));
        db.update("DELETE FROM whatsapp_greetings WHERE tenant_id = :tenantId", map());
        for (Item i : f.items()) {
            db.insertDoc("whatsapp_greetings", map("kind", i.kind(), "name", i.kind() == Greeting.CUSTOM ? i.name().trim() : i.kind().label, "message", i.message().strip(),
                    "enabled", i.enabled(), "on_date", i.kind().needsDate() ? i.onDate() : null));
        }
        List<String> after = saved().stream().filter(r -> r.bool("enabled")).map(r -> r.str("name")).toList();
        audit.record("WHATSAPP_GREETINGS_SAVED", "ORGANISATION", null, after.isEmpty() ? "Turned off automatic WhatsApp greetings" : "Automatic WhatsApp greetings at %02d:00: ".formatted(f.sendHour()) + String.join(", ", after),
                null, map("before", before, "after", after));
        return view();
    }

    /** Businesses with a greeting turned on, for the background job. */
    public static final String BUSINESSES = """
            SELECT t.id FROM tenants t JOIN subscriptions s ON s.tenant_id = t.id
             WHERE t.status = 'ACTIVE' AND s.status IN ('TRIALING','ACTIVE','PAST_DUE')
               AND EXISTS (SELECT 1 FROM whatsapp_greetings g WHERE g.tenant_id = t.id AND g.enabled)""";

    /** Called often; each greeting goes out once on its day. If the server was asleep at the hour, it goes out when it wakes, but not at night or the day after. */
    @Transactional
    public void sendDue(Instant at) {
        ZonedDateTime now = at.atZone(ZoneId.of(settings.current().getTimezone()));
        if (now.getHour() < hour() || now.getHour() >= LATEST) return;
        LocalDate today = now.toLocalDate();
        List<Row> due = new ArrayList<>(saved().stream().filter(r -> r.bool("enabled") && kind(r).on(today, r.date("onDate"))).toList());
        // One good wish a day is enough: New Year and Independence Day also fall on the first.
        if (due.stream().anyMatch(r -> kind(r) != Greeting.BIRTHDAY && kind(r) != Greeting.NEW_MONTH)) due.removeIf(r -> kind(r) == Greeting.NEW_MONTH);
        for (Row g : due) send(g, today);
    }

    private void send(Row g, LocalDate today) {
        Greeting kind = kind(g);
        boolean birthday = kind == Greeting.BIRTHDAY;
        // People born on 29 February are wished on the 28th in other years.
        boolean leapToo = today.getMonthValue() == 2 && today.getDayOfMonth() == 28 && !today.isLeapYear();
        List<Long> people = db.list("SELECT id FROM customers WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND NOT greetings_opt_out AND phone IS NOT NULL AND TRIM(phone) <> ''"
                        + (birthday ? " AND birth_month = :m AND (birth_day = :d OR (:leap AND birth_day = 29))" : "") + " ORDER BY id",
                birthday ? map("m", today.getMonthValue(), "d", today.getDayOfMonth(), "leap", leapToo) : map()).stream().map(r -> r.lng("id")).toList();
        if (people.isEmpty()) return;
        String key = kind == Greeting.CUSTOM ? "CUSTOM:" + Integer.toHexString(g.str("name").toLowerCase(Locale.ROOT).hashCode()) : kind.name();
        if (db.update("INSERT INTO whatsapp_greeting_runs (tenant_id, greeting_key, run_date, recipients, created_at) VALUES (:tenantId, :k, :d, :n, :now) ON CONFLICT DO NOTHING",
                map("k", key, "d", today, "n", people.size(), "now", Clock.now())) == 0) return;
        String name = (birthday ? "Birthday wishes" : g.str("name")) + ", " + today.format(DAY);
        String text = g.str("message").replace("{month}", today.getMonth().getDisplayName(TextStyle.FULL, Locale.UK));
        Row first = null;
        for (int i = 0; i < people.size(); i += WhatsAppService.MAX_RECIPIENTS) {
            Row c = whatsapp.createCampaign(new WhatsAppService.CampaignForm(name, text, "SELECTED", people.subList(i, Math.min(people.size(), i + WhatsAppService.MAX_RECIPIENTS)), null, null));
            if (first == null) first = c;
        }
        int ready = first.integer("total") - first.integer("skipped");
        if (ready == 0) return;
        boolean byHand = "CLICK_TO_CHAT".equals(first.str("provider"));
        notifications.send(NotificationEvent.GREETING_READY, "INFO", byHand ? name + ": ready to send" : name + ": being sent",
                byHand ? "Open it and press send for each of " + people.size() + (people.size() == 1 ? " customer." : " customers.") : "WhatsApp messages are going out to " + people.size() + (people.size() == 1 ? " customer." : " customers."),
                "/app/whatsapp?campaign=" + first.lng("id"), null, null);
    }

    private static LocalDate nextBirthday(LocalDate today, int month, int day) {
        for (int y = today.getYear(); ; y++) {
            LocalDate d = month == 2 && day == 29 && !java.time.Year.isLeap(y) ? LocalDate.of(y, 2, 28) : LocalDate.of(y, month, day);
            if (!d.isBefore(today)) return d;
        }
    }

    private int hour() {
        return db.one("SELECT send_hour FROM whatsapp_greeting_settings WHERE tenant_id = :tenantId", map()).map(r -> r.integer("sendHour")).orElse(HOURS.getFirst());
    }

    private List<Row> saved() {
        return db.list("SELECT id, kind, name, message, enabled, on_date FROM whatsapp_greetings WHERE tenant_id = :tenantId ORDER BY id");
    }

    private static Greeting kind(Row r) {
        return Greeting.valueOf(r.str("kind"));
    }
}
