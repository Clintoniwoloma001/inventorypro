package com.inventrypro.inventory;

import com.inventrypro.security.Principals;

/**
 * Stores are shops (they sell; their branch's staff see them) or warehouses (they hold stock for the shops; only the business
 * owner sees them). System work, such as the hourly scan, sees both.
 */
public final class Locations {
    public static final String SHOP = "SHOP";
    public static final String WAREHOUSE = "WAREHOUSE";

    private Locations() {}

    /** The owner, and work started by the system. */
    public static boolean seesWarehouses() {
        return Principals.current().map(p -> p.owner()).orElse(true);
    }

    /** SQL condition limiting a {@code warehouses} alias to shops for everyone but the owner. Starts with " AND" or is empty. */
    public static String visible(String alias) {
        return seesWarehouses() ? "" : " AND " + alias + ".kind = 'SHOP'";
    }

    /** SQL condition limiting a {@code warehouses} alias to shops, for everyone (what can be sold, shop stock alerts). */
    public static String shopsOnly(String alias) {
        return " AND " + alias + ".kind = 'SHOP'";
    }
}
