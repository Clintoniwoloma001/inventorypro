package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.billing.Product;
import com.inventrypro.branding.BrandingService;
import com.inventrypro.common.Clock;
import com.inventrypro.org.ProductSetup;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.tenancy.TenantDb;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * What a new hospital starts with: its rules, common leave types, three shifts, supply categories and units. Everything here
 * can be edited or switched off. No staff, stock, prices or approval chain are invented.
 */
@Component
@RequiredArgsConstructor
public class HospitalSetup implements ProductSetup {
    private final TenantDb db;
    private final BrandingService branding;

    /** Kinds of supply a category can hold. */
    public static final List<String> SUPPLY_TYPES = List.of("PHARMACEUTICALS", "LAB_REAGENTS", "MEDICAL_CONSUMABLES", "PPE", "CLEANING", "SURGICAL", "EQUIPMENT", "GENERAL");

    @Override
    public Product product() {
        return Product.HOSPITAL;
    }

    @Override
    public void install(ProvisioningService.Provisioned workspace, long headOfficeId) {
        db.insert("hospital_profiles", map("updated_at", Clock.now()));
        branding.ensure();
        leave("ANNUAL", "Annual leave", 21, true, false);
        leave("SICK", "Sick leave", 14, true, true);
        leave("CASUAL", "Casual leave", 5, true, false);
        leave("MATERNITY", "Maternity leave", 112, true, false);
        leave("PATERNITY", "Paternity leave", 14, true, false);
        leave("COMPASSIONATE", "Compassionate leave", 5, true, false);
        leave("STUDY", "Study leave", null, true, true);
        leave("UNPAID", "Unpaid leave", null, false, false);
        shift("Morning", "MORNING", "08:00", "16:00", "#0E7C86");
        shift("Afternoon", "AFTERNOON", "16:00", "22:00", "#B7791F");
        shift("Night", "NIGHT", "22:00", "08:00", "#3B4B8C");
        category("Pharmaceuticals", "PHARMACEUTICALS");
        category("Laboratory reagents", "LAB_REAGENTS");
        category("Medical consumables", "MEDICAL_CONSUMABLES");
        category("Personal protective equipment", "PPE");
        category("Cleaning materials", "CLEANING");
        category("Surgical supplies", "SURGICAL");
        category("Equipment", "EQUIPMENT");
        category("General supplies", "GENERAL");
        for (String[] u : new String[][] {{"TAB", "Tablets"}, {"CAP", "Capsules"}, {"VIAL", "Vials"}, {"AMP", "Ampoules"}, {"BTL", "Bottles"}, {"PACK", "Packs"},
                {"TUBE", "Tubes"}, {"PAIR", "Pairs"}, {"TEST", "Tests"}, {"BAG", "Bags"}}) {
            db.insertDoc("units", map("code", u[0], "name", u[1], "allows_fraction", false));
        }
        // Note templates, observations, laboratory tests and appointment types (V20); lists to edit, nothing about any patient.
        db.list("SELECT 1 AS done FROM (SELECT clinical_defaults(:tenantId)) x");
        db.list("SELECT 1 AS done FROM (SELECT specialty_defaults(:tenantId)) x");
        // Every hospital store is an ordinary store that its staff can see.
        db.update("UPDATE warehouses SET kind = 'SHOP', updated_at = :now WHERE tenant_id = :tenantId", map("now", Clock.now()));
    }

    private void leave(String code, String name, Integer days, boolean paid, boolean attachment) {
        db.insertDoc("leave_types", map("code", code, "name", name, "days_per_year", days, "paid", paid, "requires_attachment", attachment));
    }

    private void shift(String name, String kind, String from, String to, String colour) {
        db.insertDoc("shifts", map("name", name, "kind", kind, "start_time", java.time.LocalTime.parse(from), "end_time", java.time.LocalTime.parse(to), "colour", colour));
    }

    private void category(String name, String type) {
        db.insertDoc("product_categories", map("name", name, "supply_type", type));
    }
}
