package com.inventrypro.common;

import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;

import java.util.List;
import java.util.Map;

/** Restricts lists and totals to the branches the signed-in user may see. Users with all-branch access see everything. */
public final class BranchScope {
    private BranchScope() {}

    /** An SQL fragment such as {@code " AND s.branch_id IN (:scopeBranches)"}, or nothing for all-branch users. */
    public static String clause(String column) {
        AuthPrincipal p = Principals.current().orElse(null);
        if (p == null || p.allBranches()) return "";
        return " AND " + column + " IN (:scopeBranches)";
    }

    /** Adds the parameter that {@link #clause} refers to. Unused parameters are ignored by the driver. */
    public static Map<String, Object> params(Map<String, Object> params) {
        AuthPrincipal p = Principals.current().orElse(null);
        params.put("scopeBranches", p == null || p.branchIds().isEmpty() ? List.of(0L) : List.copyOf(p.branchIds()));
        return params;
    }
}
