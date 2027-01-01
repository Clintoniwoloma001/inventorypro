package com.inventrypro.notification;

/** Events a user can subscribe to. {@code permission} decides who may receive them at all. */
public enum NotificationEvent {
    LOW_STOCK("Low stock", "inventory.view", true, true),
    OUT_OF_STOCK("Out of stock", "inventory.view", true, true),
    BATCH_EXPIRY("Batch nearing expiry", "inventory.view", true, true),
    STOCK_ADJUSTED("Stock adjusted or written off", "inventory.adjust", true, false),
    SALE_COMPLETED("Successful sale", "sales.view_all", true, false),
    ONLINE_ORDER("Online order with a payment receipt", "sales.create", true, true),
    SALE_CANCELLED("Sale cancelled", "sales.view_all", true, true),
    INVOICE_ISSUED("Credit invoice issued", "customers.balances", true, false),
    CUSTOMER_PAYMENT("Customer payment received", "customers.balances", true, false),
    CREDIT_LIMIT("Customer near credit limit", "customers.balances", true, false),
    CUSTOMER_OVERDUE("Customer payment overdue", "receipts.create", true, true),
    RETURN_REQUESTED("Refund awaiting approval", "returns.approve", true, true),
    PURCHASE_APPROVAL("Purchase order awaiting approval", "purchases.approve", true, true),
    PURCHASE_RECEIVED("Purchase received", "purchases.view", true, false),
    PURCHASE_OVERDUE("Purchase delivery overdue", "purchases.view", true, false),
    SUPPLIER_BILL("Supplier invoice recorded", "suppliers.view", true, false),
    SUPPLIER_PAYMENT_DUE("Supplier payment due", "supplier_payments.create", true, true),
    EXPENSE_RECORDED("Expense recorded", "expenses.view", true, false),
    JOURNAL_POSTED("Manual journal posted", "accounting.view", true, false),
    SUBSCRIPTION_RENEWAL("Subscription renewal", "billing.manage", true, true),
    SUBSCRIPTION_EXPIRY("Subscription expiry", "billing.manage", true, true),
    SUBSCRIPTION_PAYMENT_FAILED("Failed subscription payment", "billing.manage", true, true),
    PAYMENT_CONFIRMED("Subscription payment confirmed", "billing.manage", true, true),
    SUPPORT_ACCESS("Support access request", "support.manage", true, true),
    ACCOUNT_CHANGE("Important account changes", "users.manage", true, true),
    WAREHOUSE_LOW("Warehouse stock at its reorder level", "warehouse.manage", true, true),
    TRANSFER_REQUESTED("A shop asked the warehouse for stock", "warehouse.manage", true, true),
    TRANSFER_DISPATCHED("Stock sent to your shop from the warehouse", "inventory.transfer", true, false),
    TRANSFER_RECEIVED("A shop confirmed goods from the warehouse", "warehouse.manage", true, false),
    LOSS_PREVENTION("Possible theft or cash problems (below-cost sales, price overrides, voids, reprints, short tills, goods missing on arrival, lock-outs)", "audit.view", true, true),
    DAILY_REPORT("The daily report", "audit.view", true, true),
    AUDIT_ALERT("Sensitive changes in the audit trail (roles, access, settings, corrections, reversals)", "audit.view", true, true),
    GREETING_READY("WhatsApp greetings ready or going out (birthdays and special days)", "whatsapp.bulk", true, false),
    // Hospital OS. Those about one person's own work are sent to that person by name; the permission is one all staff hold.
    APPROVAL_NEEDED("An approval is waiting for you", "hospital.attendance.self", true, true),
    APPROVAL_UPDATE("Progress of your requisitions and expense requests", "hospital.attendance.self", true, true),
    LEAVE_REQUESTED("Leave request awaiting a decision", "hospital.leave.approve", true, true),
    LEAVE_DECIDED("Decision on your leave", "hospital.leave.self", true, true),
    ATTENDANCE_CORRECTION("Attendance correction awaiting a decision", "hospital.attendance.approve", true, false),
    ATTENDANCE_DECIDED("Decision on your attendance correction, or a missing clock-out", "hospital.attendance.self", true, false),
    ROSTER_PUBLISHED("Your roster changed", "hospital.attendance.self", true, false),
    EARLY_REFILL("A drug was dispensed before its refill date", "audit.view", true, true),
    EXPENSE_TO_PAY("An approved expense is ready to pay", "hospital.expenses.pay", true, true),
    REFILL_DUE("Patients due or late for a refill", "hospital.dispensing.create", true, true),
    RECEIPT_TO_CONFIRM("Goods are waiting for you to confirm you received them", "hospital.attendance.self", true, true),
    RECEIPT_CONFIRMED("Goods you handed over were confirmed", "hospital.attendance.self", true, false),
    // Clinical. Emails never carry a patient's name, a medicine or a result: those stay behind the sign-in.
    PRESCRIPTION_NEW("A prescription is waiting in the pharmacy", "hospital.dispensing.create", true, false),
    PRESCRIPTION_UPDATE("Progress of prescriptions you wrote or give", "hospital.attendance.self", true, false),
    LAB_ORDER_NEW("A laboratory request arrived", "lab.work", true, false),
    LAB_TO_VERIFY("Laboratory results are waiting for verification", "lab.verify", true, false),
    RESULT_READY("A result you asked for is ready", "hospital.attendance.self", true, true),
    SERVICE_ORDER_NEW("An imaging or other service was requested", "clinical.reports", true, false),
    PATIENT_ESCALATION("A nurse asked for a patient to be seen", "clinical.consult", true, true),
    HANDOVER_WAITING("A ward handover is waiting for you", "hospital.attendance.self", true, true),
    CHART_EMERGENCY_ACCESS("Emergency access to a patient chart", "clinical.access_review", true, true),
    APPOINTMENT_BOOKED("Appointments booked, moved or cancelled", "appointments.manage", true, false),
    APPOINTMENT_MINE("Your own appointments", "hospital.attendance.self", true, false),
    REPORT_OVERDUE("End-of-day reports not filed, and clock-outs without one", "accountability.review", true, true),
    TASK_GIVEN("A task was given to you or your department", "hospital.attendance.self", true, true),
    PAY_UPDATE("Your payslips and staff loans", "hospital.attendance.self", true, true),
    LOAN_REQUESTED("A member of staff asked for a loan", "loans.manage", true, true),
    PAYROLL_TO_APPROVE("Payroll is waiting for approval", "payroll.approve", true, true),
    BLOOD_REQUESTED("Blood was requested", "blood.manage", true, true),
    JOB_APPLICATION("Somebody applied for a job", "recruitment.manage", true, false),
    STOCK_VARIANCE("A stock count did not agree", "accountability.review", true, true),
    EXPLANATION_REQUESTED("You are asked to explain a stock variance", "hospital.attendance.self", true, true),
    EXPLANATION_ANSWERED("A stock variance was explained", "accountability.review", true, true);

    /** Selling belongs to Business OS and people's work to Hospital OS; the rest is shared. */
    private static final java.util.Set<NotificationEvent> BUSINESS_ONLY = java.util.EnumSet.of(SALE_COMPLETED, ONLINE_ORDER, SALE_CANCELLED, INVOICE_ISSUED, CUSTOMER_PAYMENT, CREDIT_LIMIT, CUSTOMER_OVERDUE,
            RETURN_REQUESTED, WAREHOUSE_LOW, TRANSFER_REQUESTED, TRANSFER_DISPATCHED, TRANSFER_RECEIVED, GREETING_READY);

    public final String label;
    public final String permission;
    public final boolean inAppDefault;
    public final boolean emailDefault;

    public boolean appliesTo(boolean hospital) {
        return hospital ? !BUSINESS_ONLY.contains(this) : ordinal() < APPROVAL_NEEDED.ordinal();
    }

    NotificationEvent(String label, String permission, boolean inAppDefault, boolean emailDefault) {
        this.label = label;
        this.permission = permission;
        this.inAppDefault = inAppDefault;
        this.emailDefault = emailDefault;
    }
}
