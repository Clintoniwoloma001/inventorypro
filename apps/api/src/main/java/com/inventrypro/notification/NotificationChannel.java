package com.inventrypro.notification;

import com.inventrypro.common.Row;

/**
 * A delivery route. Implementations run inside the caller's transaction and must only write to the database; slow
 * delivery (SMTP, and web push if it is added later) happens afterwards from an outbox.
 */
public interface NotificationChannel {
    boolean wants(Row recipient);

    void deliver(Row recipient, Message message);

    record Message(NotificationEvent event, String severity, String title, String body, String link, String dedupeKey) {}
}
