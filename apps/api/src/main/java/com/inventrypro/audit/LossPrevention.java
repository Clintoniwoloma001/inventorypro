package com.inventrypro.audit;

import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Map;

/**
 * Raises a red flag: something staff can do to take money or stock without it showing (selling below cost, cutting prices
 * at the till, removing items before payment, reprinting receipts, a short till, a locked-out account). Every flag goes in
 * the activity log as {@code FLAG_<code>} and alerts the owner and anyone else who reviews activity for that branch,
 * except the person who did it.
 */
@Service
@RequiredArgsConstructor
public class LossPrevention {
    private final AuditService audit;
    private final NotificationService notifications;

    public void flag(String code, String severity, String title, String body, String link, Long branchId, String entityType, Object entityId,
                     Map<String, ?> details) {
        audit.record("FLAG_" + code, entityType, entityId, title + (body == null || body.isBlank() ? "" : ": " + body), branchId, details);
        notifications.sendToOthers(NotificationEvent.LOSS_PREVENTION, severity, title, body, link, branchId);
    }

    /** As {@link #flag}, but alerts at most once per key (for example once a day per cashier). Always logged. */
    public void flagOnce(String key, String code, String severity, String title, String body, String link, Long branchId, String entityType,
                         Object entityId, Map<String, ?> details) {
        audit.record("FLAG_" + code, entityType, entityId, title + (body == null || body.isBlank() ? "" : ": " + body), branchId, details);
        notifications.sendToOthers(NotificationEvent.LOSS_PREVENTION, severity, title, body, link, key, branchId);
    }

    /** A flag about a person's account raised when nobody is signed in (for example a lock-out), logged against that person. */
    public void flagAbout(long userId, String name, String code, String severity, String title, String body, String link, Long branchId) {
        audit.recordFor(userId, name, branchId, "FLAG_" + code, title + (body == null || body.isBlank() ? "" : ": " + body));
        notifications.sendToOthers(NotificationEvent.LOSS_PREVENTION, severity, title, body, link, branchId);
    }

    public static String naira(BigDecimal v) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.UK);
        f.setMinimumFractionDigits(2);
        f.setMaximumFractionDigits(2);
        return "₦" + f.format(v);
    }
}
