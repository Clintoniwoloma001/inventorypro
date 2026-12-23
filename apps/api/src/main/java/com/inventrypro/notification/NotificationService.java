package com.inventrypro.notification;

import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private final TenantDb db;
    private final List<NotificationChannel> channels;

    /** Notifies every active user who may act on the event, honouring branch access and personal preferences. */
    public void send(NotificationEvent event, String severity, String title, String body, String link, String dedupeKey, Long branchId) {
        send(event, severity, title, body, link, dedupeKey, branchId, null);
    }

    /** As {@link #send}, but skips {@code exceptUser}: people are not told about what they did themselves. */
    public void sendToOthers(NotificationEvent event, String severity, String title, String body, String link, Long branchId) {
        send(event, severity, title, body, link, null, branchId, Principals.userIdOrNull());
    }

    /** As {@link #sendToOthers}, at most once per dedupe key and person. */
    public void sendToOthers(NotificationEvent event, String severity, String title, String body, String link, String dedupeKey, Long branchId) {
        send(event, severity, title, body, link, dedupeKey, branchId, Principals.userIdOrNull());
    }

    private void send(NotificationEvent event, String severity, String title, String body, String link, String dedupeKey, Long branchId, Long exceptUser) {
        List<Row> recipients = db.list("""
                SELECT u.id, u.email AS email_address, COALESCE(p.in_app, :inApp) AS in_app, COALESCE(p.email, :email) AS email,
                       COALESCE(p.push, p.in_app, :inApp) AS push
                  FROM users u
                  LEFT JOIN notification_preferences p ON p.tenant_id = u.tenant_id AND p.user_id = u.id AND p.event_type = :event
                 WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND (CAST(:except AS bigint) IS NULL OR u.id <> :except)
                   AND (u.is_owner OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp
                          ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                         WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND rp.permission_code = :perm))
                   AND (CAST(:branch AS bigint) IS NULL OR u.is_owner OR u.all_branches OR EXISTS (
                         SELECT 1 FROM user_branches b WHERE b.tenant_id = u.tenant_id AND b.user_id = u.id AND b.branch_id = :branch))""",
                map("inApp", event.inAppDefault, "email", event.emailDefault, "event", event, "perm", event.permission, "branch", branchId, "except", exceptUser));
        deliver(recipients, event, severity, title, body, link, dedupeKey);
    }

    /** Notifies named people about their own work, honouring their preferences. People who have left are skipped. */
    public void sendTo(java.util.Collection<Long> userIds, NotificationEvent event, String severity, String title, String body, String link, String dedupeKey) {
        if (userIds.isEmpty()) return;
        deliver(db.list("""
                SELECT u.id, u.email AS email_address, COALESCE(p.in_app, :inApp) AS in_app, COALESCE(p.email, :email) AS email, COALESCE(p.push, p.in_app, :inApp) AS push
                  FROM users u LEFT JOIN notification_preferences p ON p.tenant_id = u.tenant_id AND p.user_id = u.id AND p.event_type = :event
                 WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND u.id IN (:ids)""",
                map("inApp", event.inAppDefault, "email", event.emailDefault, "event", event, "ids", List.copyOf(userIds))), event, severity, title, body, link, dedupeKey);
    }

    /** In the app and on their devices only, for something that reaches them by email in a form of its own. */
    public void sendInAppTo(java.util.Collection<Long> userIds, NotificationEvent event, String severity, String title, String body, String link) {
        if (userIds.isEmpty()) return;
        deliver(db.list("""
                SELECT u.id, u.email AS email_address, COALESCE(p.in_app, :inApp) AS in_app, FALSE AS email, COALESCE(p.push, p.in_app, :inApp) AS push
                  FROM users u LEFT JOIN notification_preferences p ON p.tenant_id = u.tenant_id AND p.user_id = u.id AND p.event_type = :event
                 WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND u.id IN (:ids)""",
                map("inApp", event.inAppDefault, "event", event, "ids", List.copyOf(userIds))), event, severity, title, body, link, null);
    }

    private boolean hospital() {
        return db.count("SELECT COUNT(*) FROM tenants WHERE id = :tenantId AND product = 'HOSPITAL'", map()) > 0;
    }

    private void deliver(List<Row> recipients, NotificationEvent event, String severity, String title, String body, String link, String dedupeKey) {
        if (recipients.isEmpty()) return;
        boolean hospital = hospital();
        var message = new NotificationChannel.Message(event, severity, title, hospital ? HospitalWording.body(body) : body, hospital ? HospitalWording.link(link) : link, dedupeKey);
        for (Row r : recipients) channels.stream().filter(c -> c.wants(r)).forEach(c -> c.deliver(r, message));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> inbox(int page, int size) {
        Long user = Principals.userIdOrNull();
        var items = db.page("id, event_type, severity, title, body, link, read_at, created_at",
                "FROM notifications WHERE tenant_id = :tenantId AND user_id = :u", "id DESC", map("u", user), page, size);
        long unread = db.count("SELECT COUNT(*) FROM notifications WHERE tenant_id = :tenantId AND user_id = :u AND read_at IS NULL", map("u", user));
        return Map.of("unread", unread, "page", items);
    }

    @Transactional
    public void markRead(Long id) {
        db.update("UPDATE notifications SET read_at = :now, push_due_at = NULL WHERE tenant_id = :tenantId AND user_id = :u AND read_at IS NULL AND (CAST(:id AS bigint) IS NULL OR id = :id)",
                map("now", Clock.now(), "u", Principals.userIdOrNull(), "id", id));
    }

    @Transactional(readOnly = true)
    public List<Row> preferences() {
        Map<String, Row> saved = db.list("SELECT event_type, in_app, email, push FROM notification_preferences WHERE tenant_id = :tenantId AND user_id = :u",
                map("u", Principals.userIdOrNull())).stream().collect(Collectors.toMap(r -> r.str("eventType"), Function.identity()));
        List<Row> out = new ArrayList<>();
        boolean hospital = hospital();
        for (NotificationEvent e : NotificationEvent.values()) {
            if (!e.appliesTo(hospital) || !Principals.can(e.permission)) continue;
            Row s = saved.get(e.name());
            out.add(new Row().with("eventType", e.name()).with("label", e.label)
                    .with("inApp", s == null ? e.inAppDefault : s.bool("inApp")).with("email", s == null ? e.emailDefault : s.bool("email"))
                    .with("push", s == null ? e.inAppDefault : s.get("push") == null ? s.bool("inApp") : s.bool("push")));
        }
        return out;
    }

    @Transactional
    public void savePreference(NotificationEvent event, boolean inApp, boolean email, Boolean push) {
        db.update("""
                INSERT INTO notification_preferences (tenant_id, user_id, event_type, in_app, email, push) VALUES (:tenantId, :u, :e, :i, :m, :p)
                ON CONFLICT (tenant_id, user_id, event_type) DO UPDATE SET in_app = :i, email = :m, push = :p""",
                map("u", Principals.userIdOrNull(), "e", event, "i", inApp, "m", email, "p", push));
    }
}
