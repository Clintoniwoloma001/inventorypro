package com.inventrypro.billing;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Server-side enforcement of what the current plan includes. */
@Service
@RequiredArgsConstructor
public class EntitlementService {
    private final TenantDb db;

    public boolean has(Feature f) {
        return db.count("""
                SELECT COUNT(*) FROM subscriptions s JOIN plan_entitlements e ON e.plan_id = s.plan_id
                 WHERE s.tenant_id = :tenantId AND e.entitlement_key = :k AND e.enabled""", map("k", f)) > 0;
    }

    public void requireFeature(Feature f) {
        if (!has(f)) throw ApiException.paymentRequired("FEATURE_NOT_IN_PLAN", f.label + " is not part of your plan. Upgrade to use it.");
    }

    public long limit(Limit l) {
        return db.one("""
                SELECT e.limit_value FROM subscriptions s JOIN plan_entitlements e ON e.plan_id = s.plan_id
                 WHERE s.tenant_id = :tenantId AND e.entitlement_key = :k AND e.enabled""", map("k", l))
                .map(r -> r.lng("limitValue")).orElse(0L);
    }

    public long used(Limit l) {
        return switch (l) {
            case MAX_BRANCHES -> db.count("SELECT COUNT(*) FROM branches WHERE tenant_id = :tenantId AND status <> 'INACTIVE'", Map.of());
            case MAX_USERS -> db.count("SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId AND status <> 'DISABLED'", Map.of());
        };
    }

    /** Call inside the transaction that adds the record. The subscription row lock stops two requests sharing the last slot. */
    public void requireCapacity(Limit l) {
        db.list("SELECT id FROM subscriptions WHERE tenant_id = :tenantId FOR UPDATE");
        long max = limit(l);
        if (max >= 0 && used(l) >= max) {
            throw ApiException.paymentRequired("PLAN_LIMIT_REACHED",
                    "Your plan includes " + max + " " + l.noun + " and all are in use. Upgrade to add more.");
        }
    }

    public Map<String, Object> summary() {
        List<Row> rows = db.list("""
                SELECT e.entitlement_key, e.enabled, e.limit_value FROM subscriptions s JOIN plan_entitlements e ON e.plan_id = s.plan_id
                 WHERE s.tenant_id = :tenantId""");
        Map<String, Object> features = new LinkedHashMap<>();
        Map<String, Object> limits = new LinkedHashMap<>();
        for (Row r : rows) {
            if (r.get("limitValue") == null) features.put(r.str("entitlementKey"), r.bool("enabled"));
            else limits.put(r.str("entitlementKey"), Map.of("max", r.lng("limitValue"), "used", used(Limit.valueOf(r.str("entitlementKey")))));
        }
        return Map.of("features", features, "limits", limits);
    }
}
