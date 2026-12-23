package com.inventrypro.audit;

import com.inventrypro.common.Clock;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.security.RequestInfo;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Append-only audit trail, written in the same transaction as the change it describes. */
@Service
@RequiredArgsConstructor
public class AuditService {
    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    /** Published inside the transaction of the change, so an alert never tells of something that was rolled back. */
    public record Recorded(String action, String actorName, String summary, Long branchId, boolean system) {}

    public void record(String action, String entityType, Object entityId, String summary) {
        record(action, entityType, entityId, summary, null, null);
    }

    public void record(String action, String entityType, Object entityId, String summary, Long branchId, Map<String, ?> details) {
        AuthPrincipal p = Principals.current().orElse(null);
        // Work by someone who only works in one branch belongs to that branch, so the owner sees it under the branch.
        if (branchId == null && p != null && !p.allBranches() && p.branchIds().size() == 1) branchId = p.branchIds().iterator().next();
        insert(branchId, p == null ? null : p.userId(),
                p == null ? "SYSTEM" : p.type() == AuthPrincipal.Type.SUPPORT ? "PLATFORM_SUPPORT" : p.type().name(),
                p == null ? "InventryPro" : p.name(), action, entityType, entityId, summary, details);
    }

    /** For events before anyone is signed in (sign-in itself), credited to the person concerned and their home branch. */
    public void recordFor(long userId, String name, Long branchId, String action, String summary) {
        insert(branchId, userId, "USER", name, action, "USER", userId, summary, null);
    }

    private void insert(Long branchId, Long userId, String actorType, String actorName, String action, String entityType, Object entityId,
                        String summary, Map<String, ?> details) {
        RequestInfo info = RequestInfo.current();
        db.insert("audit_logs", map(
                "branch_id", branchId, "user_id", userId, "actor_type", actorType, "actor_name", actorName,
                "action", action, "entity_type", entityType, "entity_id", entityId == null ? null : entityId.toString(),
                "summary", clip(summary), "details", SqlRows.json(details),
                "ip_address", info.ip(), "user_agent", info.userAgent(), "created_at", Clock.now()));
        events.publishEvent(new Recorded(action, actorName, summary, branchId, "SYSTEM".equals(actorType)));
    }

    /** Platform staff activity. When a tenant is affected, the tenant sees the same event in its own trail. */
    public void platform(String action, Long tenantId, String entityType, Object entityId, String summary, Map<String, ?> details) {
        AuthPrincipal p = Principals.current().orElse(null);
        jdbc.update("""
                INSERT INTO platform_audit_logs (admin_id, actor_name, action, tenant_id, entity_type, entity_id, summary, details, ip_address, created_at)
                VALUES (:admin, :actor, :action, :tenant, :etype, :eid, :summary, :details, :ip, :now)""",
                SqlRows.bind(map("admin", p == null ? null : p.adminId(), "actor", p == null ? "InventryPro" : p.name(), "action", action,
                        "tenant", tenantId, "etype", entityType, "eid", entityId == null ? null : entityId.toString(),
                        "summary", clip(summary), "details", SqlRows.json(details), "ip", RequestInfo.current().ip(), "now", Clock.now())));
    }

    private static String clip(String s) {
        return s.length() > 500 ? s.substring(0, 497) + "..." : s;
    }
}
