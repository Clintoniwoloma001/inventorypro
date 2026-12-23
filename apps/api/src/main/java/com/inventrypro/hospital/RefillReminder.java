package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.TenantDb;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The daily refill reminder. (Items running low or out are announced by the stock ledger itself.) */
@Component
@RequiredArgsConstructor
public class RefillReminder {
    private final TenantDb db;
    private final OrgSettings settings;
    private final NotificationService notifications;

    /** Once a day. No names or drugs: this also goes out by email. */
    public void send() {
        LocalDate today = settings.today();
        Row n = db.require("Refills", """
                SELECT COUNT(DISTINCT patient_id) FILTER (WHERE next_refill_date = :today) AS due, COUNT(DISTINCT patient_id) FILTER (WHERE next_refill_date < :today) AS missed FROM (
                  SELECT DISTINCT ON (l.patient_id, l.product_id) l.patient_id, l.next_refill_date FROM dispensing_lines l
                    JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id AND d.kind = 'PATIENT' JOIN patients p ON p.tenant_id = l.tenant_id AND p.id = l.patient_id AND p.status = 'ACTIVE'
                   WHERE l.tenant_id = :tenantId AND l.next_refill_date IS NOT NULL ORDER BY l.patient_id, l.product_id, l.id DESC) x WHERE next_refill_date BETWEEN :from AND :today""", map("today", today, "from", today.minusDays(14)));
        long due = n.lng("due"), missed = n.lng("missed");
        if (due + missed == 0) return;
        notifications.send(NotificationEvent.REFILL_DUE, missed > 0 ? "WARNING" : "INFO", due > 0 ? due + (due == 1 ? " patient is" : " patients are") + " due a refill today" : missed + (missed == 1 ? " patient has" : " patients have") + " missed a refill",
                (missed > 0 ? missed + (missed == 1 ? " has" : " have") + " missed a refill in the last 14 days. " : "") + "Open the list to see who and call them.", "/hospital/dispensing?tab=refills", "refills:" + today, null);
    }
}
