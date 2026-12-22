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
    LOSS_PREVENTION("Possible theft or cash problems (below-cost sales, price overrides, voids, reprints, short tills, goods missing on arrival, lock-outs)", "audit.view", true, true);

    public final String label;
    public final String permission;
    public final boolean inAppDefault;
    public final boolean emailDefault;

    NotificationEvent(String label, String permission, boolean inAppDefault, boolean emailDefault) {
        this.label = label;
        this.permission = permission;
        this.inAppDefault = inAppDefault;
        this.emailDefault = emailDefault;
    }
}
