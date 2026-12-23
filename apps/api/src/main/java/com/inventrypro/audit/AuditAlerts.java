package com.inventrypro.audit;

import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Tells the people who watch the audit trail about changes that could hide a loss or open a door. Everything else is in the
 * trail and the daily report. Actions with an alert of their own (write-offs, early refills, new users) are not repeated.
 */
@Component
@RequiredArgsConstructor
class AuditAlerts {
    private static final Map<String, String> WATCHED = Map.ofEntries(
            Map.entry("USER_UPDATED", "changed a user's access"), Map.entry("ROLE_SAVED", "changed a role"), Map.entry("PASSWORD_RESET_BY_MANAGER", "reset somebody's password"),
            Map.entry("SETTINGS_UPDATED", "changed settings"), Map.entry("PAYMENT_ACCOUNT_SAVED", "changed the account customers pay into"), Map.entry("MONEY_ACCOUNT_CREATED", "added a money account"),
            Map.entry("PERIOD_REOPENED", "reopened a closed accounting period"), Map.entry("JOURNAL_REVERSED", "reversed a journal"), Map.entry("EXPENSE_REVERSED", "reversed an expense"),
            Map.entry("WORKFLOW_ACTIVATED", "activated an approval workflow"), Map.entry("WORKFLOW_DEACTIVATED", "stopped an approval workflow"),
            Map.entry("ATTENDANCE_RULES", "changed the attendance rules"), Map.entry("ATTENDANCE_LOCATION", "changed an attendance area"), Map.entry("ATTENDANCE_CORRECTED", "corrected an attendance record"),
            Map.entry("LEAVE_ADJUSTED", "adjusted a leave balance"), Map.entry("STAFF_STATUS", "changed a staff member's status"),
            Map.entry("DISPENSING_RETURNED", "took dispensed items back"), Map.entry("EARLY_REFILL_REFUSED", "was stopped from dispensing before a refill date"));

    private final NotificationService notifications;

    @EventListener
    void recorded(AuditService.Recorded e) {
        String what = WATCHED.get(e.action());
        if (what == null || e.system()) return;
        // These two name the patient, so the notice points to the trail instead of repeating it.
        boolean patient = "DISPENSING_RETURNED".equals(e.action()) || "EARLY_REFILL_REFUSED".equals(e.action());
        notifications.sendToOthers(NotificationEvent.AUDIT_ALERT, "WARNING", e.actorName() + " " + what, patient ? "Open the audit trail for the details." : e.summary(), "/app/activity", e.branchId());
    }
}
