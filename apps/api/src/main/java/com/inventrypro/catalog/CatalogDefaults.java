package com.inventrypro.catalog;

import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/** Starting units and categories for a new business. No products, quantities or prices are ever invented. */
@Component
@RequiredArgsConstructor
public class CatalogDefaults {
    private final TenantDb db;

    public void install(String industry) {
        unit("PCS", "Pieces", false);
        unit("UNIT", "Units", false);
        unit("BOX", "Boxes", false);
        unit("CTN", "Cartons", false);
        unit("M", "Metres", true);
        unit("ROLL", "Rolls", false);
        unit("KG", "Kilograms", true);
        unit("L", "Litres", true);
        unit("SET", "Sets", false);
        db.insertDoc("customer_categories", map("name", "Retail", "price_tier", "RETAIL"));
        db.insertDoc("customer_categories", map("name", "Wholesale", "price_tier", "WHOLESALE"));
        if ("SOLAR_ELECTRICAL".equals(industry)) {
            for (String c : List.of("Solar Panels", "Inverters", "Batteries", "Charge Controllers", "Cables", "Protection and Switchgear", "Mounting and Accessories", "Lighting")) {
                db.insertDoc("product_categories", map("name", c));
            }
        }
    }

    private void unit(String code, String name, boolean fraction) {
        db.insertDoc("units", map("code", code, "name", name, "allows_fraction", fraction));
    }
}
