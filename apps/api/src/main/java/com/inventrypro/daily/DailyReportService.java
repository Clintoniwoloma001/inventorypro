package com.inventrypro.daily;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.platform.ActingFor;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Sends the daily report on time, or when somebody asks for it. */
@Service
@RequiredArgsConstructor
public class DailyReportService {
    /** The hours the live server is woken for (see vercel.json). The morning report covers the day before. */
    static final List<Integer> HOURS = List.of(7, 18, 21);
    private static final int MANUAL_A_DAY = 10;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK);

    private final TenantDb db;
    private final OrgSettings settings;
    private final DailyReportBuilder builder;
    private final ActingFor acting;
    private final EmailOutbox outbox;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AppProperties props;

    record Schedule(boolean enabled, int sendHour) {}

    @Transactional(readOnly = true)
    public Schedule schedule() {
        return db.one("SELECT enabled, send_hour FROM daily_report_settings WHERE tenant_id = :tenantId", map()).map(r -> new Schedule(r.bool("enabled"), r.integer("sendHour"))).orElseGet(() -> new Schedule(settings.hospital(), 18));
    }

    @Transactional
    public Schedule save(boolean enabled, int hour) {
        if (!HOURS.contains(hour)) throw ApiException.badRequest("HOUR", "Choose 07:00, 18:00 or 21:00.");
        db.update("""
                INSERT INTO daily_report_settings (tenant_id, enabled, send_hour, updated_at) VALUES (:tenantId, :e, :h, :now)
                ON CONFLICT (tenant_id) DO UPDATE SET enabled = :e, send_hour = :h, updated_at = :now""", map("e", enabled, "h", hour, "now", Clock.now()));
        audit.record("SETTINGS_UPDATED", "DAILY_REPORT", null, enabled ? "The daily report is sent at %02d:00".formatted(hour) : "The daily report was turned off");
        return schedule();
    }

    private DailyReport build(LocalDate day) {
        return acting.visitor(TenantContext.require(), () -> builder.build(day));
    }

    /** It covers every branch and its money, so it is only for people who may see both. */
    private void mayRead() {
        AuthPrincipal p = Principals.require();
        boolean everywhere = p.allBranches() || db.count("SELECT COUNT(*) FROM branches WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND id NOT IN (:mine)", map("mine", p.branchIds().isEmpty() ? List.of(0L) : List.copyOf(p.branchIds()))) == 0;
        if (!everywhere || !p.can("dashboard.financial")) throw ApiException.forbidden("NOT_PERMITTED", "The daily report covers the whole organisation, so only people who see all of it can open it.");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> view(LocalDate day) {
        mayRead();
        LocalDate today = settings.today(), d = day == null ? today : day;
        if (d.isAfter(today)) throw ApiException.badRequest("DATE", "That day has not come yet.");
        return map("report", build(d), "schedule", schedule(), "hours", HOURS,
                "recipients", readers().stream().map(r -> map("name", r.str("fullName"), "emailAddress", r.str("emailAddress"), "email", r.bool("email"))).toList(),
                "sends", db.list("SELECT id, report_date, scheduled, sent_by_name, recipients, created_at FROM daily_report_sends WHERE tenant_id = :tenantId ORDER BY id DESC LIMIT 10"),
                "emailOn", props.mail().enabled() && db.count("SELECT COUNT(*) FROM tenants WHERE id = :tenantId AND is_demo", map()) == 0);
    }

    /** Owners, and people who watch the audit trail, see the money and work across every branch. */
    private List<Row> readers() {
        return db.list("""
                SELECT u.id, u.full_name, u.email AS email_address, COALESCE(p.email, TRUE) AS email FROM users u
                  LEFT JOIN notification_preferences p ON p.tenant_id = u.tenant_id AND p.user_id = u.id AND p.event_type = 'DAILY_REPORT'
                 WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND (u.is_owner OR ((u.all_branches OR NOT EXISTS (SELECT 1 FROM branches b WHERE b.tenant_id = u.tenant_id AND b.status = 'ACTIVE'
                         AND NOT EXISTS (SELECT 1 FROM user_branches ub WHERE ub.tenant_id = b.tenant_id AND ub.branch_id = b.id AND ub.user_id = u.id))) AND (SELECT COUNT(DISTINCT rp.permission_code) FROM user_roles ur
                         JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                        WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND rp.permission_code IN ('audit.view', 'dashboard.financial')) = 2)) ORDER BY u.is_owner DESC, u.full_name""", map());
    }

    /** Sent now by hand: to everybody who gets it, or only to the person asking. */
    @Transactional
    public Map<String, Object> send(LocalDate day, boolean onlyMe) {
        mayRead();
        LocalDate today = settings.today(), d = day == null ? today : day;
        if (d.isAfter(today) || d.isBefore(today.minusDays(92))) throw ApiException.badRequest("DATE", "Choose a day in the last three months.");
        if (db.count("SELECT COUNT(*) FROM daily_report_sends WHERE tenant_id = :tenantId AND NOT scheduled AND created_at > :since", map("since", Clock.now().minus(Duration.ofDays(1)))) >= MANUAL_A_DAY) {
            throw ApiException.rule("TOO_MANY_REPORTS", "The report has been sent by hand " + MANUAL_A_DAY + " times in the last 24 hours. Open it here instead.");
        }
        List<Row> to = onlyMe ? db.list("SELECT id, email AS email_address, TRUE AS email FROM users WHERE tenant_id = :tenantId AND id = :u", map("u", Principals.userIdOrNull())) : readers();
        int n = deliver(d, to);
        String by = Principals.current().map(AuthPrincipal::name).orElse(null);
        log(d, false, by, n);
        audit.record("DAILY_REPORT_SENT", "DAILY_REPORT", null, by + " sent the daily report for " + d + " to " + n + (n == 1 ? " person" : " people"));
        return map("emails", n);
    }

    /** Called often; sends once a day. If the server was asleep at the hour, the report goes out as soon as it wakes. */
    @Transactional
    public void sendIfDue() {
        Schedule s = schedule();
        if (!s.enabled()) return;
        ZonedDateTime now = Clock.now().atZone(ZoneId.of(settings.current().getTimezone()));
        LocalDate due = now.getHour() >= s.sendHour() ? now.toLocalDate() : now.toLocalDate().minusDays(1), day = s.sendHour() < 12 ? due.minusDays(1) : due;
        // Nothing for the days before the organisation joined or before the schedule was last changed.
        if (db.count("""
                SELECT COUNT(*) FROM tenants t LEFT JOIN daily_report_settings x ON x.tenant_id = t.id
                 WHERE t.id = :tenantId AND GREATEST(t.created_at, COALESCE(x.updated_at, t.created_at)) <= :at""", map("at", due.atTime(s.sendHour(), 0).atZone(now.getZone()).toInstant())) == 0) return;
        List<Row> to = readers();
        if (db.update("INSERT INTO daily_report_sends (tenant_id, report_date, scheduled, recipients, created_at) VALUES (:tenantId, :d, TRUE, :n, :now) ON CONFLICT (tenant_id, report_date) WHERE scheduled DO NOTHING",
                map("d", day, "n", to.stream().filter(r -> r.bool("email")).count(), "now", Clock.now())) == 0) return;
        deliver(day, to);
    }

    private void log(LocalDate day, boolean scheduled, String by, int recipients) {
        db.insert("daily_report_sends", map("report_date", day, "scheduled", scheduled, "sent_by_name", by, "recipients", recipients, "created_at", Clock.now()));
    }

    private int deliver(LocalDate day, List<Row> to) {
        DailyReport r = build(day);
        String link = (settings.hospital() ? "/hospital" : "/app") + "/daily-report?date=" + day, title = r.organisation() + ": " + DAY.format(day);
        int emails = 0;
        for (Row u : to) {
            if (!u.bool("email")) continue;
            outbox.queueHtml(TenantContext.require(), u.str("emailAddress"), "Daily report, " + title, title, r.html(), "Open the report", link);
            emails++;
        }
        List<String> act = r.sections().stream().flatMap(s -> s.figures().stream()).filter(DailyReport.Figure::attention).map(f -> f.label() + ": " + f.value()).limit(4).toList();
        notifications.sendInAppTo(to.stream().map(u -> u.lng("id")).toList(), NotificationEvent.DAILY_REPORT, "INFO", "Daily report for " + DAY.format(day), act.isEmpty() ? "Nothing needs attention." : String.join(". ", act) + ".", link);
        return emails;
    }
}
