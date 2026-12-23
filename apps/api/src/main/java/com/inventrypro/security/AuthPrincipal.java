package com.inventrypro.security;

import com.inventrypro.billing.Product;
import java.util.Set;

/** Who is making the request. Built from the database on every request, never from token claims or request input. */
public record AuthPrincipal(
        Type type, String sessionId, Long tenantId, Long userId, Long adminId, Long supportGrantId,
        String name, String email, boolean owner, boolean allBranches, Set<Long> branchIds, Set<String> permissions,
        String adminRole, boolean mustChangePassword, String tenantStatus, String subscriptionStatus, Product product) {

    public enum Type { USER, PLATFORM_ADMIN, SUPPORT }

    public boolean can(String permission) {
        return permissions.contains(permission);
    }

    public boolean hospital() {
        return product == Product.HOSPITAL;
    }

    public boolean isTenantScoped() {
        return type != Type.PLATFORM_ADMIN;
    }
}
