package com.inventrypro.audit;

import com.inventrypro.common.BranchScope;
import com.inventrypro.common.PageResult;
import com.inventrypro.security.Can;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * The business's activity log: who did what, where and when. People limited to some branches see only those branches'
 * activity (including sign-ins of the staff based there), not business-wide changes.
 */
@RestController
@RequestMapping("/api/audit-logs")
@RequiredArgsConstructor
public class AuditController {
    private final TenantDb db;

    /** Groups of actions, as the filter in the activity screen offers them. */
    static final Map<String, List<String>> AREAS = Map.ofEntries(
            Map.entry("SALES", List.of("SALE", "PAYMENT", "CUSTOMER", "TILL")),
            Map.entry("STOCK", List.of("ADJUSTMENT", "PRODUCT", "TRANSFER", "STOCKTAKE")),
            Map.entry("PURCHASING", List.of("PURCHASE_ORDER", "GOODS_RECEIPT", "SUPPLIER_INVOICE", "SUPPLIER", "REQUISITION")),
            Map.entry("MONEY", List.of("EXPENSE", "EXPENSE_REQUEST", "JOURNAL", "ACCOUNT", "MONEY_ACCOUNT", "PERIOD")),
            Map.entry("TEAM", List.of("USER", "ROLE", "EMPLOYEE", "BRANCH", "WAREHOUSE", "DEPARTMENT")),
            Map.entry("TIME", List.of("ATTENDANCE", "SHIFT", "ROSTER", "LEAVE", "LEAVE_TYPE")),
            Map.entry("DISPENSING", List.of("DISPENSING", "PATIENT")),
            Map.entry("SETTINGS", List.of("ORGANISATION", "SUBSCRIPTION", "TENANT", "WORKFLOW", "REPORT")));

    /** Everyone who appears in the activity the reader may see, for the "who" filter. */
    @GetMapping("/people")
    @Can("audit.view")
    List<com.inventrypro.common.Row> people() {
        return db.list("""
                SELECT a.user_id, MAX(a.actor_name) AS name, MAX(a.created_at) AS last_at FROM audit_logs a
                 WHERE a.tenant_id = :tenantId AND a.user_id IS NOT NULL""" + BranchScope.clause("a.branch_id")
                + " GROUP BY a.user_id ORDER BY name", BranchScope.params(map()));
    }

    @GetMapping
    @Can("audit.view")
    PageResult list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String entityType,
                    @RequestParam(defaultValue = "") String area, @RequestParam(required = false) Long userId,
                    @RequestParam(required = false) Long branchId, @RequestParam(defaultValue = "false") boolean signIns,
                    @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        LocalDate end = to == null ? LocalDate.now(ZoneOffset.UTC).plusDays(1) : to.plusDays(1);
        LocalDate start = from == null ? end.minusYears(10) : from;
        List<String> types = AREAS.getOrDefault(area, List.of("-"));
        String where = """
                FROM audit_logs a LEFT JOIN branches b ON b.tenant_id = a.tenant_id AND b.id = a.branch_id
                 WHERE a.tenant_id = :tenantId AND a.created_at >= :from AND a.created_at < :to
                   AND (:type = '' OR a.entity_type = :type) AND (:area = '' OR a.entity_type IN (:types))
                   AND (CAST(:user AS bigint) IS NULL OR a.user_id = :user) AND (CAST(:branch AS bigint) IS NULL OR a.branch_id = :branch)
                   AND (:signIns OR a.action NOT IN ('LOGIN', 'LOGIN_FAILED', 'PASSWORD_CHANGED', 'PASSWORD_SET'))
                   AND (:q = '' OR a.summary ILIKE CONCAT('%', :q, '%') OR a.actor_name ILIKE CONCAT('%', :q, '%') OR a.action ILIKE CONCAT('%', :q, '%'))"""
                + BranchScope.clause("a.branch_id");
        return db.page("a.id, a.action, a.entity_type, a.entity_id, a.summary, a.details, a.actor_type, a.actor_name, a.user_id, a.branch_id, "
                        + "b.name AS branch_name, a.ip_address, a.user_agent, a.created_at", where, "a.id DESC",
                BranchScope.params(map("from", start, "to", end, "type", entityType, "area", area, "types", types, "user", userId,
                        "branch", branchId, "signIns", signIns, "q", q.trim())), page, size);
    }
}
