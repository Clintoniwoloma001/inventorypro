package com.inventrypro.org;

import com.inventrypro.billing.Product;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

@Service
@RequiredArgsConstructor
public class RoleService {
    private final RoleRepository roles;
    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final AuditService audit;

    public record RoleForm(@NotBlank @Size(max = 100) String name, @Size(max = 255) String description, @NotEmpty Set<String> permissions) {}

    public Map<RoleTemplate, Long> installTemplates(Product product) {
        Map<RoleTemplate, Long> ids = new EnumMap<>(RoleTemplate.class);
        for (RoleTemplate t : RoleTemplate.values()) {
            if (t.product() != product) continue;
            Role r = new Role();
            r.setCode(t.code());
            r.setName(t.label);
            r.setDescription(t.description);
            r.setSystemRole(true);
            roles.save(r);
            grant(r.getId(), t.permissions.contains("*") ? allPermissions(product) : Set.copyOf(t.permissions));
            ids.put(t, r.getId());
        }
        return ids;
    }

    private Set<String> allPermissions(Product product) {
        return new HashSet<>(jdbc.queryForList("SELECT code FROM permissions WHERE product IN ('SHARED', :p)", Map.of("p", product.name()), String.class));
    }

    private void grant(long roleId, Set<String> permissions) {
        db.update("DELETE FROM role_permissions WHERE tenant_id = :tenantId AND role_id = :r", map("r", roleId));
        db.update("INSERT INTO role_permissions (tenant_id, role_id, permission_code) SELECT :tenantId, :r, code FROM permissions WHERE code IN (:p)",
                map("r", roleId, "p", permissions));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list() {
        List<Row> list = db.list("""
                SELECT r.id, r.code, r.name, r.description, r.is_system AS system_role,
                       (SELECT COUNT(*) FROM user_roles ur WHERE ur.tenant_id = r.tenant_id AND ur.role_id = r.id) AS users
                  FROM roles r WHERE r.tenant_id = :tenantId ORDER BY r.is_system DESC, r.id""");
        for (Row r : list) {
            r.put("permissions", db.list("SELECT permission_code FROM role_permissions WHERE tenant_id = :tenantId AND role_id = :r", map("r", r.lng("id")))
                    .stream().map(x -> x.str("permissionCode")).toList());
        }
        return Map.of("roles", list, "permissions", db.list("""
                SELECT p.code, p.module, p.description FROM permissions p JOIN tenants t ON t.id = :tenantId AND p.product IN ('SHARED', t.product)
                 WHERE p.code <> 'warehouse.manage' ORDER BY p.sort_order"""));
    }

    /** Permissions only the business owner holds; they are never part of a role. */
    static final java.util.Set<String> OWNER_ONLY = java.util.Set.of("warehouse.manage");

    @Transactional
    public long save(Long id, RoleForm f) {
        // Nobody can create a role more powerful than themselves.
        for (String p : f.permissions()) {
            if (!Principals.can(p)) throw ApiException.forbidden("NOT_PERMITTED", "You cannot grant a permission you do not hold: " + p);
            if (OWNER_ONLY.contains(p)) throw ApiException.rule("OWNER_ONLY", "The warehouse is the business owner's alone and cannot be given to a role.");
        }
        Role r;
        if (id == null) {
            r = new Role();
            r.setCode("CUSTOM_" + f.name().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_"));
        } else {
            r = roles.findById(id).orElseThrow(() -> ApiException.notFound("Role"));
            if (RoleTemplate.BUSINESS_OWNER.name().equals(r.getCode())) throw ApiException.rule("OWNER_ROLE", "The owner role always has full access and cannot be changed.");
        }
        r.setName(f.name().trim());
        r.setDescription(f.description());
        roles.save(r);
        grant(r.getId(), f.permissions());
        audit.record("ROLE_SAVED", "ROLE", r.getId(), "Saved role " + r.getName(), null, Map.of("permissions", f.permissions()));
        return r.getId();
    }
}
