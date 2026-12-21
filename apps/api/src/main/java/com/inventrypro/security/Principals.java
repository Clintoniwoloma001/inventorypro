package com.inventrypro.security;

import com.inventrypro.common.ApiException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

/** Access to the current principal from services. */
public final class Principals {
    private Principals() {}

    public static Optional<AuthPrincipal> current() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.getPrincipal() instanceof AuthPrincipal p ? Optional.of(p) : Optional.empty();
    }

    public static AuthPrincipal require() {
        return current().orElseThrow(() -> ApiException.unauthorized("NOT_SIGNED_IN", "Sign in to continue."));
    }

    public static Long userIdOrNull() {
        return current().map(AuthPrincipal::userId).orElse(null);
    }

    public static boolean can(String permission) {
        return current().map(p -> p.can(permission)).orElse(false);
    }

    /** Work started by the system itself (jobs, registration) has no principal and is trusted. */
    public static boolean isSystem() {
        return current().isEmpty();
    }

    public static void requirePermission(String permission, String message) {
        if (!isSystem() && !can(permission)) throw ApiException.forbidden("NOT_PERMITTED", message);
    }

    public static void requireBranch(Long branchId) {
        AuthPrincipal p = current().orElse(null);
        if (p == null || p.allBranches()) return;
        if (branchId == null || !p.branchIds().contains(branchId)) {
            throw ApiException.forbidden("BRANCH_NOT_PERMITTED", "You do not have access to that branch.");
        }
    }
}
