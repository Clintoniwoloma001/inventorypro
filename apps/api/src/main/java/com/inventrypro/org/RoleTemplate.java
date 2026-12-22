package com.inventrypro.org;

import java.util.List;

/** Roles created for every new business. Owners can edit copies; the owner role itself always holds every permission. */
public enum RoleTemplate {
    BUSINESS_OWNER("Business Owner", "Full control of the business account.", List.of("*")),
    BUSINESS_ADMINISTRATOR("Business Administrator", "Runs daily operations, users and settings.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "products.manage", "inventory.view",
            "inventory.movements", "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve",
            "inventory.import", "inventory.import_approve", "sales.create", "sales.view_own", "sales.view_all", "sales.credit",
            "sales.discount_override", "sales.price_override", "sales.negotiate", "sales.backdate", "sales.cancel", "quotations.manage", "returns.create",
            "returns.approve", "customers.view", "customers.manage", "customers.credit_manage", "customers.balances", "receipts.create",
            "suppliers.view", "suppliers.manage", "requisitions.create", "requisitions.approve", "purchases.view", "purchases.create",
            "purchases.approve", "purchases.receive", "purchases.invoice", "purchases.return", "supplier_payments.create",
            "accounting.view", "tax.view", "banking.view", "expenses.view", "expenses.create", "reports.sales", "reports.inventory",
            "reports.procurement", "reports.accounting", "org.manage", "branches.manage", "users.manage", "audit.view", "support.manage", "whatsapp.send", "whatsapp.bulk")),
    STORE_MANAGER("Store Manager", "Runs a branch: sales, stock, ordering and the activity of the staff in the branches they are given.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve", "sales.create", "sales.view_own",
            "sales.view_all", "sales.credit", "sales.discount_override", "sales.negotiate", "sales.cancel", "quotations.manage", "returns.create", "returns.approve",
            "customers.view", "customers.manage", "customers.balances", "receipts.create", "suppliers.view", "requisitions.create",
            "requisitions.approve", "purchases.view", "purchases.create", "purchases.receive", "expenses.view", "expenses.create",
            "reports.sales", "reports.inventory", "reports.procurement", "audit.view", "whatsapp.send", "whatsapp.bulk")),
    INVENTORY_MANAGER("Inventory Manager", "Looks after products, prices, stock counts, transfers and re-ordering.", List.of(
            "dashboard.view", "products.view", "products.view_cost", "products.manage", "inventory.view", "inventory.movements",
            "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve", "inventory.import",
            "inventory.import_approve", "suppliers.view", "requisitions.create", "requisitions.approve", "purchases.view", "purchases.create",
            "purchases.receive", "reports.inventory", "reports.procurement")),
    ACCOUNTANT("Accountant", "Keeps the books, tax and bank reconciliations.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "sales.view_all", "customers.view", "customers.balances", "receipts.create", "suppliers.view", "purchases.view",
            "purchases.invoice", "supplier_payments.create", "accounting.view", "accounting.accounts", "accounting.journal",
            "accounting.reverse", "accounting.periods", "accounting.opening", "notes.create", "tax.view", "tax.manage", "banking.view",
            "banking.manage", "banking.reconcile", "expenses.view", "expenses.create", "reports.sales", "reports.inventory",
            "reports.procurement", "reports.accounting", "audit.view")),
    SALES_REPRESENTATIVE("Sales Representative", "Sells, quotes and registers customers.", List.of(
            "dashboard.view", "products.view", "inventory.view", "sales.create", "sales.view_own", "sales.negotiate", "quotations.manage",
            "returns.create", "customers.view", "customers.manage", "whatsapp.send")),
    CASHIER("Cashier", "Takes payment at the counter.", List.of(
            "dashboard.view", "products.view", "inventory.view", "sales.create", "sales.view_own", "sales.negotiate", "returns.create",
            "customers.view", "receipts.create", "whatsapp.send")),
    STOREKEEPER("Storekeeper", "Receives, moves and counts stock.", List.of(
            "products.view", "inventory.view", "inventory.movements", "inventory.transfer", "inventory.stocktake", "inventory.import",
            "purchases.view", "purchases.receive", "requisitions.create", "reports.inventory")),
    PURCHASING_OFFICER("Purchasing Officer", "Orders from suppliers.", List.of(
            "products.view", "products.view_cost", "inventory.view", "suppliers.view", "suppliers.manage", "requisitions.create",
            "purchases.view", "purchases.create", "purchases.receive", "purchases.invoice", "purchases.return", "reports.procurement",
            "reports.inventory")),
    AUDITOR("Auditor", "Read-only access to records, reports and the audit trail.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "sales.view_all", "customers.view", "customers.balances", "suppliers.view", "purchases.view", "accounting.view", "tax.view",
            "banking.view", "expenses.view", "reports.sales", "reports.inventory", "reports.procurement", "reports.accounting", "audit.view"));

    public final String label;
    public final String description;
    public final List<String> permissions;

    RoleTemplate(String label, String description, List<String> permissions) {
        this.label = label;
        this.description = description;
        this.permissions = permissions;
    }
}
