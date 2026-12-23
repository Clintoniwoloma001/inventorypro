package com.inventrypro.billing;

/** The products on the platform. A tenant belongs to exactly one, and so does every plan. */
public enum Product {
    BUSINESS("Business OS"), HOSPITAL("Hospital OS");

    public final String label;

    Product(String label) {
        this.label = label;
    }
}
