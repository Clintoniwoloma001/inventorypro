package com.inventrypro.org;

import com.inventrypro.common.BranchScope;

import com.inventrypro.audit.AuditService;
import com.inventrypro.banking.MoneyAccountService;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Limit;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.inventrypro.common.SqlRows.map;

@Service
@RequiredArgsConstructor
public class BranchService {
    private final BranchRepository branches;
    private final WarehouseRepository warehouses;
    private final EntitlementService entitlements;
    private final MoneyAccountService moneyAccounts;
    private final AuditService audit;
    private final TenantDb db;

    public record BranchForm(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}", message = "Use 2 to 20 capital letters, digits or hyphens") String code,
                             @NotBlank @Size(max = 120) String name, @Size(max = 255) String addressLine, @Size(max = 80) String city,
                             @Size(max = 80) String state, @Size(max = 40) String phone, @Email @Size(max = 190) String email,
                             @NotNull @Pattern(regexp = "ACTIVE|RESERVED|INACTIVE") String status) {}

    public record WarehouseForm(@NotNull Long branchId, @NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}", message = "Use 2 to 20 capital letters, digits or hyphens") String code,
                                @NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "ACTIVE|INACTIVE") String status,
                                @Pattern(regexp = "SHOP|WAREHOUSE") String kind) {}

    @Transactional(readOnly = true)
    public List<Row> list() {
        // People limited to some branches see only those branches and their stores.
        List<Row> out = db.list("SELECT id, code, name, address_line, city, state, phone, email, is_head_office AS head_office, status FROM branches WHERE tenant_id = :tenantId"
                + BranchScope.clause("id") + " ORDER BY is_head_office DESC, name", BranchScope.params(new java.util.HashMap<>()));
        // Warehouses are listed for the owner only.
        List<Row> stores = db.list("SELECT id, branch_id, code, name, kind, is_default AS default_warehouse, status FROM warehouses WHERE tenant_id = :tenantId"
                + BranchScope.clause("branch_id") + (com.inventrypro.inventory.Locations.seesWarehouses() ? "" : " AND kind = 'SHOP'")
                + " ORDER BY kind = 'WAREHOUSE', name", BranchScope.params(new java.util.HashMap<>()));
        out.forEach(b -> b.put("warehouses", stores.stream().filter(w -> w.lng("branchId").equals(b.lng("id"))).toList()));
        return out;
    }

    @Transactional
    public long save(Long id, BranchForm f) {
        Branch b = id == null ? new Branch() : branches.findById(id).orElseThrow(() -> ApiException.notFound("Branch"));
        String before = id == null ? "INACTIVE" : b.getStatus();
        if ("INACTIVE".equals(before) && !"INACTIVE".equals(f.status())) entitlements.requireCapacity(Limit.MAX_BRANCHES);
        if (b.isHeadOffice() && !"ACTIVE".equals(f.status())) throw ApiException.rule("HEAD_OFFICE", "The head office must stay active.");
        if ("ACTIVE".equals(before) && !"ACTIVE".equals(f.status()) && db.count("""
                SELECT COUNT(*) FROM stock_balances s JOIN warehouses w ON w.tenant_id = s.tenant_id AND w.id = s.warehouse_id
                 WHERE s.tenant_id = :tenantId AND w.branch_id = :b AND s.quantity > 0""", map("b", id)) > 0) {
            throw ApiException.rule("BRANCH_HAS_STOCK", "Transfer this branch's stock elsewhere before closing it.");
        }
        b.setCode(f.code());
        b.setName(f.name().trim());
        b.setAddressLine(f.addressLine());
        b.setCity(f.city());
        b.setState(f.state());
        b.setPhone(f.phone());
        b.setEmail(f.email());
        b.setStatus(f.status());
        branches.saveAndFlush(b);
        // A branch gets its own store and cash account the first time it starts trading.
        if ("ACTIVE".equals(f.status()) && db.count("SELECT COUNT(*) FROM warehouses WHERE tenant_id = :tenantId AND branch_id = :b", map("b", b.getId())) == 0) {
            Warehouse w = new Warehouse();
            w.setBranchId(b.getId());
            w.setCode(b.getCode() + "-01");
            w.setName(b.getName() + " Store");
            w.setDefaultWarehouse(true);
            warehouses.save(w);
            moneyAccounts.createDefault("CASH", "Cash at " + b.getName(), b.getId());
        }
        audit.record(id == null ? "BRANCH_CREATED" : "BRANCH_UPDATED", "BRANCH", b.getId(), "Saved branch " + b.getName() + " (" + b.getStatus().toLowerCase() + ")", b.getId(), null);
        return b.getId();
    }

    @Transactional
    public long saveWarehouse(Long id, WarehouseForm f) {
        Warehouse w = id == null ? new Warehouse() : warehouses.findById(id).orElseThrow(() -> ApiException.notFound("Warehouse"));
        if (id != null && !w.getBranchId().equals(f.branchId())) throw ApiException.rule("WAREHOUSE_BRANCH", "A warehouse cannot move to another branch. Create a new one and transfer the stock.");
        if (id != null && "INACTIVE".equals(f.status()) && db.count("SELECT COUNT(*) FROM stock_balances WHERE tenant_id = :tenantId AND warehouse_id = :w AND quantity > 0", map("w", id)) > 0) {
            throw ApiException.rule("WAREHOUSE_HAS_STOCK", "Transfer the stock out before closing this warehouse.");
        }
        branches.findById(f.branchId()).orElseThrow(() -> ApiException.notFound("Branch"));
        String kind = f.kind() == null ? (id == null ? "SHOP" : w.getKind()) : f.kind();
        boolean owner = com.inventrypro.inventory.Locations.seesWarehouses();
        if (("WAREHOUSE".equals(kind) || "WAREHOUSE".equals(w.getKind())) && !owner) {
            throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner sets up warehouses.");
        }
        if (w.isDefaultWarehouse() && "WAREHOUSE".equals(kind)) {
            throw ApiException.rule("MAIN_STORE_IS_A_SHOP", "A branch's main store sells, so it stays a shop. Add a separate warehouse.");
        }
        w.setKind(kind);
        w.setBranchId(f.branchId());
        w.setCode(f.code());
        w.setName(f.name().trim());
        w.setStatus(f.status());
        warehouses.save(w);
        audit.record("WAREHOUSE_SAVED", "WAREHOUSE", w.getId(), "Saved " + ("WAREHOUSE".equals(kind) ? "warehouse " : "store ") + w.getName(), f.branchId(), null);
        return w.getId();
    }
}
