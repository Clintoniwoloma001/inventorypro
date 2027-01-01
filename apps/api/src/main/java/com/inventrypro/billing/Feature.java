package com.inventrypro.billing;

/** Plan features that can be switched on or off per plan. Enum names are the entitlement keys in the database. */
public enum Feature {
    ACCOUNTING("Full double-entry accounting and financial statements", null),
    ADVANCED_REPORTS("Advanced stock, sales and branch analytics", Product.BUSINESS),
    ADVANCED_CONTROLS("Purchase requisitions and custom roles", null),
    HOSPITAL_STAFF("Staff and HR records", Product.HOSPITAL),
    HOSPITAL_ATTENDANCE("GPS attendance", Product.HOSPITAL),
    HOSPITAL_SHIFTS("Shift scheduling", Product.HOSPITAL),
    HOSPITAL_LEAVE("Leave management", Product.HOSPITAL),
    HOSPITAL_STORES("Inventory and stores", Product.HOSPITAL),
    HOSPITAL_DISPENSING("Patient drug dispensing", Product.HOSPITAL),
    HOSPITAL_PROCUREMENT("Procurement and approval workflows", Product.HOSPITAL),
    HOSPITAL_EXPENSES("Expense requests", Product.HOSPITAL),
    HOSPITAL_REPORTS("Hospital reports and exports", Product.HOSPITAL),
    HOSPITAL_BRANDING("Hospital branding", Product.HOSPITAL),
    HOSPITAL_CLINICAL("Medical records, wards, laboratory and appointments", Product.HOSPITAL),
    HOSPITAL_ACCOUNTABILITY("End-of-day stock accountability", Product.HOSPITAL),
    HOSPITAL_BILLING("Patient bills, invoices and receipts", Product.HOSPITAL),
    HOSPITAL_PAYROLL("Payroll and staff loans", Product.HOSPITAL),
    HOSPITAL_ASSETS("Asset register", Product.HOSPITAL),
    HOSPITAL_WORKSPACE("Document library and tasks", Product.HOSPITAL);

    public final String label;
    /** The product that offers it, or null when both do. */
    public final Product product;

    Feature(String label, Product product) {
        this.label = label;
        this.product = product;
    }

    public boolean in(Product p) {
        return product == null || product == p;
    }
}
