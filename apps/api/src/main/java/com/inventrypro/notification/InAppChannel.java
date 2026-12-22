package com.inventrypro.notification;

import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import static com.inventrypro.common.SqlRows.map;

@Component
@Order(2)
@RequiredArgsConstructor
class InAppChannel implements NotificationChannel {
    private final TenantDb db;

    @Override
    public boolean wants(Row r) {
        return r.bool("inApp");
    }

    @Override
    public void deliver(Row r, Message m) {
        db.update("""
                INSERT INTO notifications (tenant_id, user_id, event_type, severity, title, body, link, dedupe_key, created_at, push_due_at)
                VALUES (:tenantId, :u, :e, :s, :t, :b, :l, :d, :now, :push) ON CONFLICT DO NOTHING""",
                map("u", r.lng("id"), "e", m.event(), "s", m.severity(), "t", m.title(), "b", m.body(), "l", m.link(),
                        "d", m.dedupeKey(), "now", Clock.now(), "push", r.bool("push") ? Clock.now() : null));
    }
}
