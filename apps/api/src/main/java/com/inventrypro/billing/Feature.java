package com.inventrypro.billing;

/** Plan features that can be switched on or off per plan. Enum names are the entitlement keys in the database. */
public enum Feature {
    ACCOUNTING("Full double-entry accounting and financial statements"),
    ADVANCED_REPORTS("Advanced stock, sales and branch analytics"),
    ADVANCED_CONTROLS("Purchase requisitions and custom roles");

    public final String label;

    Feature(String label) {
        this.label = label;
    }
}
