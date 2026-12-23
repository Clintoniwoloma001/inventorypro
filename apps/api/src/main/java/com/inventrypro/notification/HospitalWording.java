package com.inventrypro.notification;

import java.util.Map;

/** Stock, purchasing and billing notifications are shared by both products; in a hospital they open its own screens. */
final class HospitalWording {
    private static final Map<String, String> SCREENS = Map.of("/app/billing", "/hospital/billing", "/app/team", "/hospital/team",
            "/app/stock", "/hospital/inventory", "/app/suppliers", "/hospital/suppliers", "/app/activity", "/hospital/audit", "/app/accounting", "/hospital/expenses",
            "/app/purchasing", "/hospital/procurement?tab=orders", "/app/warehouse", "/hospital/inventory");

    private HospitalWording() {}

    static String link(String link) {
        if (link == null || !link.startsWith("/app")) return link;
        if (link.matches("/app/purchasing/\\d+")) return link.replace("/app/purchasing/", "/hospital/procurement/orders/");
        if (link.matches("/app/stock\\?filter=(out|low)")) return link.replace("/app/stock", "/hospital/inventory");
        String path = link.contains("?") ? link.substring(0, link.indexOf('?')) : link;
        return SCREENS.getOrDefault(path, "/hospital/dashboard");
    }

    static String body(String body) {
        return body.replace(" Re-order to keep selling.", " Raise a requisition to replace them.").replace(" Re-order it to keep selling.", " Raise a requisition to replace it.").replace("Sell or write off", "Use or write off")
                .replace("your business account", "your hospital's account");
    }
}
