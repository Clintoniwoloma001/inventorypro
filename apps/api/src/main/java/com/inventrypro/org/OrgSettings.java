package com.inventrypro.org;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

import static com.inventrypro.common.SqlRows.map;

/** Organisation settings and location checks shared by every posting service. */
@Component
@RequiredArgsConstructor
public class OrgSettings {
    private final OrganisationRepository organisations;
    private final TenantDb db;

    public Organisation current() {
        return organisations.current().orElseThrow(() -> ApiException.notFound("Business profile"));
    }

    /** Whether the current tenant uses Hospital OS. */
    public boolean hospital() {
        return db.count("SELECT COUNT(*) FROM tenants WHERE id = :tenantId AND product = 'HOSPITAL'", map()) > 0;
    }

    public LocalDate today() {
        return Clock.today(current().getTimezone());
    }

    /** Defaults to today in the business time zone and refuses future dates. */
    public LocalDate postingDate(LocalDate requested) {
        LocalDate today = today();
        if (requested == null) return today;
        if (requested.isAfter(today)) throw ApiException.rule("FUTURE_DATE", "The date cannot be in the future.");
        return requested;
    }

    /**
     * An active store (shop or warehouse) in an active branch that the current user may work in. Warehouses are the owner's
     * alone. Returns id, name, kind, branchId, branchName.
     */
    public Row tradingWarehouse(long warehouseId) {
        Row w = db.require("Warehouse", """
                SELECT w.id, w.name, w.kind, w.status, w.branch_id, b.name AS branch_name, b.status AS branch_status
                  FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE w.tenant_id = :tenantId AND w.id = :id""", map("id", warehouseId));
        if (com.inventrypro.inventory.Locations.WAREHOUSE.equals(w.str("kind")) && !com.inventrypro.inventory.Locations.seesWarehouses()) {
            throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner works with the warehouse.");
        }
        if (!"ACTIVE".equals(w.str("status"))) throw ApiException.rule("WAREHOUSE_INACTIVE", w.str("name") + " is not active.");
        requireTrading(w.str("branchStatus"), w.str("branchName"));
        Principals.requireBranch(w.lng("branchId"));
        return w;
    }

    /** A shop that can sell: as {@link #tradingWarehouse}, but not a warehouse. */
    public Row shop(long warehouseId) {
        Row w = tradingWarehouse(warehouseId);
        if (!com.inventrypro.inventory.Locations.SHOP.equals(w.str("kind"))) {
            throw ApiException.rule("NOT_A_SHOP", w.str("name") + " is a warehouse. Send the goods to a shop before selling them.");
        }
        return w;
    }

    /** The signed-in user's default branch, or the head office for system work and users without one. */
    public long defaultBranchId() {
        Long user = Principals.userIdOrNull();
        if (user != null) {
            Row u = db.one("SELECT default_branch_id FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", user)).orElse(null);
            if (u != null && u.lng("defaultBranchId") != null) return u.lng("defaultBranchId");
        }
        return db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId ORDER BY is_head_office DESC, id LIMIT 1", map()).lng("id");
    }

    public void requireTradingBranch(long branchId) {
        Row b = db.require("Branch", "SELECT name, status FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", branchId));
        requireTrading(b.str("status"), b.str("name"));
        Principals.requireBranch(branchId);
    }

    private static void requireTrading(String status, String name) {
        if (!"ACTIVE".equals(status)) {
            throw ApiException.rule("BRANCH_INACTIVE", name + " is not active. Activate the branch before recording transactions there.");
        }
    }
}
