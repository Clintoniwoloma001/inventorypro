package com.inventrypro.notification;

import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import static com.inventrypro.common.SqlRows.map;

@Component
@Order(1)
@RequiredArgsConstructor
class EmailChannel implements NotificationChannel {
    private final EmailOutbox outbox;
    private final TenantDb db;

    @Override
    public boolean wants(Row r) {
        return r.bool("email");
    }

    @Override
    public void deliver(Row r, Message m) {
        // Runs before the in-app channel: if the deduplicated notice already exists, the email went out with it.
        if (m.dedupeKey() != null && db.count("""
                SELECT COUNT(*) FROM notifications WHERE tenant_id = :tenantId AND user_id = :u AND dedupe_key = :d""",
                map("u", r.lng("id"), "d", m.dedupeKey())) > 0) return;
        // What a patient was given stays inside the application, where only people allowed to see it can open it.
        boolean patient = m.link() != null && m.link().startsWith("/hospital/dispensing?view=");
        outbox.queue(TenantContext.require(), r.str("emailAddress"), m.title(), m.title(), patient ? "Sign in to see the details. Patient information is not sent by email." : m.body(),
                m.link() == null ? null : "Open in InventryPro", m.link());
    }
}
