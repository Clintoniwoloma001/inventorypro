package com.inventrypro.platform;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.BillingCycle;
import com.inventrypro.billing.SubscriptionService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Cross-tenant views and actions for platform staff: accounts and subscriptions. A business's own records (sales, stock,
 * customers, messages) are read through {@link TenantDataService}, which records each visit.
 */
@Service
@RequiredArgsConstructor
public class TenantAdminService {
    private static final String MRR = """
            SUM(CASE WHEN s.status IN ('ACTIVE','PAST_DUE') AND s.billing_cycle = 'MONTHLY' THEN s.price_amount
                     WHEN s.status IN ('ACTIVE','PAST_DUE') AND s.billing_cycle = 'ANNUAL' THEN ROUND(s.price_amount / 12, 2) ELSE 0 END)""";
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SubscriptionService subscriptions;
    private final ProvisioningService provisioning;
    private final AuditService audit;
    private final com.inventrypro.notification.NotificationService notifications;

    private List<Row> q(String sql, Map<String, ?> params) {
        return jdbc.query(sql, SqlRows.bind(params), SqlRows.MAPPER);
    }

    private Row one(String sql, Map<String, ?> params) {
        return q(sql, params).stream().findFirst().orElse(new Row());
    }

    public Map<String, Object> dashboard() {
        Instant now = Clock.now();
        Instant monthAgo = now.minus(Duration.ofDays(30));
        Map<String, Object> out = new LinkedHashMap<>();
        Row t = one("""
                SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE t.status = 'ACTIVE') AS active, COUNT(*) FILTER (WHERE t.status = 'SUSPENDED') AS suspended,
                       COUNT(*) FILTER (WHERE t.created_at >= :since) AS new_last30_days FROM tenants t WHERE NOT t.is_demo""", map("since", monthAgo));
        Row s = one("SELECT COUNT(*) FILTER (WHERE s.status = 'TRIALING') AS trialing, COUNT(*) FILTER (WHERE s.status = 'ACTIVE' AND s.billing_cycle <> 'LIFETIME') AS paying, "
                + "COUNT(*) FILTER (WHERE s.status = 'PAST_DUE') AS past_due, COUNT(*) FILTER (WHERE s.status = 'EXPIRED') AS expired, COUNT(*) FILTER (WHERE s.status = 'CANCELLED') AS cancelled, "
                + "COUNT(*) FILTER (WHERE s.status = 'PENDING_PAYMENT') AS pending_payment, COUNT(*) FILTER (WHERE s.billing_cycle = 'LIFETIME') AS lifetime, "
                + MRR + " AS mrr FROM subscriptions s JOIN tenants t ON t.id = s.tenant_id WHERE NOT t.is_demo", Map.of());
        BigDecimal mrr = s.get("mrr") == null ? BigDecimal.ZERO : s.dec("mrr");
        long churned = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT tenant_id) FROM subscription_events WHERE event_type IN ('CANCELLED','EXPIRED') AND from_status IN ('ACTIVE','PAST_DUE') AND created_at >= :since
                   AND tenant_id NOT IN (SELECT id FROM tenants WHERE is_demo)""",
                SqlRows.bind(map("since", monthAgo)), Long.class);
        long paying = s.get("paying") == null ? 0 : s.lng("paying") + (s.get("pastDue") == null ? 0 : s.lng("pastDue"));
        out.put("tenants", t);
        out.put("subscriptions", s);
        out.put("mrr", mrr);
        out.put("arr", mrr.multiply(BigDecimal.valueOf(12)));
        out.put("churnedLast30Days", churned);
        out.put("churnRatePercent", paying + churned == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(churned * 100).divide(BigDecimal.valueOf(paying + churned), 1, java.math.RoundingMode.HALF_UP));
        out.put("revenueLast30Days", one("""
                SELECT COALESCE(SUM(CASE WHEN test_mode THEN 0 ELSE amount END), 0) AS live, COALESCE(SUM(CASE WHEN test_mode THEN amount ELSE 0 END), 0) AS test
                  FROM payment_transactions WHERE status = 'SUCCESS' AND verified_at >= :since""", map("since", monthAgo)));
        out.put("growth", q("""
                SELECT to_char(created_at, 'YYYY-MM') AS month, COUNT(*) AS new_tenants FROM tenants
                 WHERE NOT is_demo AND created_at >= :since GROUP BY month ORDER BY month""", map("since", now.minus(Duration.ofDays(365)))));
        out.put("products", q("""
                SELECT t.product, COUNT(*) AS total, COUNT(*) FILTER (WHERE t.status = 'ACTIVE') AS active, COUNT(*) FILTER (WHERE t.status = 'SUSPENDED') AS suspended,
                       COUNT(*) FILTER (WHERE t.status = 'CLOSED') AS deactivated,
                       COUNT(*) FILTER (WHERE s.status = 'TRIALING') AS trialing, COUNT(*) FILTER (WHERE s.status IN ('ACTIVE', 'PAST_DUE')) AS subscribed,
                       COUNT(*) FILTER (WHERE s.status = 'EXPIRED') AS expired, COUNT(*) FILTER (WHERE s.status = 'PENDING_PAYMENT') AS pending_activation,
                       (SELECT COUNT(*) FROM users u JOIN tenants x ON x.id = u.tenant_id WHERE x.product = t.product AND u.status <> 'DISABLED' AND NOT x.is_demo) AS users,
                       (SELECT COUNT(*) FROM users u JOIN tenants x ON x.id = u.tenant_id WHERE x.product = t.product AND u.last_login_at >= :since AND NOT x.is_demo) AS active_users,
                       COALESCE(""" + MRR + """
                , 0) AS mrr FROM tenants t LEFT JOIN subscriptions s ON s.tenant_id = t.id WHERE NOT t.is_demo GROUP BY t.product ORDER BY t.product""", map("since", monthAgo)));
        out.put("recentActivity", q("SELECT l.id, l.actor_name, l.action, l.summary, l.created_at, l.tenant_id, t.name AS tenant_name, t.product FROM platform_audit_logs l "
                + "LEFT JOIN tenants t ON t.id = l.tenant_id ORDER BY l.id DESC LIMIT 10", Map.of()));
        out.put("recentPayments", payments("SUCCESS", 8));
        out.put("failedPayments", payments("FAILED", 8));
        out.put("upcomingRenewals", q("""
                SELECT t.id AS tenant_id, t.name AS tenant_name, p.name AS plan_name, s.billing_cycle, s.price_amount, s.current_period_end, s.auto_renew, s.card_last4
                  FROM subscriptions s JOIN tenants t ON t.id = s.tenant_id JOIN subscription_plans p ON p.id = s.plan_id
                 WHERE s.status = 'ACTIVE' AND s.billing_cycle <> 'LIFETIME' AND s.current_period_end BETWEEN :now AND :until
                 ORDER BY s.current_period_end LIMIT 10""", map("now", now, "until", now.plus(Duration.ofDays(14)))));
        out.put("recentTenants", q("""
                SELECT t.id, t.name, t.status, t.created_at, s.status AS subscription_status, p.name AS plan_name
                  FROM tenants t LEFT JOIN subscriptions s ON s.tenant_id = t.id LEFT JOIN subscription_plans p ON p.id = s.plan_id
                 ORDER BY t.created_at DESC LIMIT 8""", Map.of()));
        return out;
    }

    private List<Row> payments(String status, int limit) {
        return q("""
                SELECT pt.reference, pt.provider, pt.test_mode, pt.amount, pt.currency, pt.status, pt.failure_reason, pt.created_at, pt.verified_at,
                       t.id AS tenant_id, t.name AS tenant_name
                  FROM payment_transactions pt JOIN tenants t ON t.id = pt.tenant_id
                 WHERE pt.status IN (:s) ORDER BY pt.id DESC LIMIT :limit""",
                map("s", "FAILED".equals(status) ? List.of("FAILED", "MISMATCH") : List.of(status), "limit", limit));
    }

    public PageResult paymentList(String status, String q, int page, int size) {
        int s = Math.min(Math.max(size, 1), 100);
        String where = """
                FROM payment_transactions pt JOIN tenants t ON t.id = pt.tenant_id JOIN subscription_invoices i ON i.tenant_id = pt.tenant_id AND i.id = pt.invoice_id
                WHERE (:status = '' OR pt.status = :status) AND (:q = '' OR pt.reference ILIKE :like OR t.name ILIKE :like)""";
        Map<String, Object> p = map("status", nz(status), "q", nz(q), "like", "%" + nz(q) + "%", "limit", s, "offset", Math.max(page, 0) * s);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + where, SqlRows.bind(p), Long.class);
        return new PageResult(q("""
                SELECT pt.reference, pt.provider, pt.test_mode, pt.amount, pt.currency, pt.status, pt.channel, pt.initiated_by, pt.failure_reason,
                       pt.created_at, pt.verified_at, i.invoice_no, i.purpose, t.id AS tenant_id, t.name AS tenant_name
                """ + where
                + " ORDER BY pt.id DESC LIMIT :limit OFFSET :offset", p), total, Math.max(page, 0), s);
    }

    public List<Row> webhookEvents() {
        return q("SELECT id, provider, event_type, reference, status, error, received_at, processed_at FROM payment_webhook_events ORDER BY id DESC LIMIT 100", Map.of());
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    public PageResult tenants(String q, String status, String product, int page, int size) {
        int s = Math.min(Math.max(size, 1), 100);
        String where = """
                FROM tenants t LEFT JOIN organisations o ON o.tenant_id = t.id LEFT JOIN subscriptions s ON s.tenant_id = t.id
                LEFT JOIN subscription_plans p ON p.id = s.plan_id
                WHERE (:q = '' OR t.name ILIKE :like OR o.email ILIKE :like OR o.phone ILIKE :like OR CAST(t.id AS TEXT) = :q)
                  AND (:product = '' OR t.product = :product)
                  AND (:status = '' OR t.status = :status OR s.status = :status OR (:status = 'LIFETIME' AND s.billing_cycle = 'LIFETIME'))""";
        Map<String, Object> p = map("q", nz(q), "like", "%" + nz(q) + "%", "status", nz(status), "product", nz(product), "limit", s, "offset", Math.max(page, 0) * s);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + where, SqlRows.bind(p), Long.class);
        return new PageResult(q("""
                SELECT t.id, t.name, t.product, t.is_demo, t.status, t.created_via, t.created_at, o.email, o.phone, o.city, o.state, o.industry,
                       s.status AS subscription_status, s.billing_cycle, s.current_period_end, s.trial_ends_at, p.name AS plan_name, p.code AS plan_code,
                       (SELECT u.email FROM users u WHERE u.tenant_id = t.id AND u.is_owner ORDER BY u.id LIMIT 1) AS owner_email
                """ + where
                + " ORDER BY t.id DESC LIMIT :limit OFFSET :offset", p), total, Math.max(page, 0), s);
    }

    // ------------------------------------------------------------------ owners

    /** Everyone with an account in a business, with their roles and branches, for choosing its owners. */
    public List<Row> people(long tenantId) {
        requireTenant(tenantId);
        List<Row> users = q("""
                SELECT u.id, u.full_name, u.email, u.phone, u.status, u.is_owner AS owner, u.all_branches, u.last_login_at, u.created_at,
                       (SELECT string_agg(r.name, ', ' ORDER BY r.name) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
                         WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id) AS roles,
                       (SELECT string_agg(b.name, ', ' ORDER BY b.name) FROM user_branches ub JOIN branches b ON b.tenant_id = ub.tenant_id AND b.id = ub.branch_id
                         WHERE ub.tenant_id = u.tenant_id AND ub.user_id = u.id) AS branches
                  FROM users u WHERE u.tenant_id = :t ORDER BY u.is_owner DESC, u.full_name""", map("t", tenantId));
        return users;
    }

    /**
     * Makes a person a business owner (full access to every branch and the warehouse, and the Business Owner role), or
     * removes that. A business always keeps at least one active owner.
     */
    public void setOwner(long tenantId, long userId, boolean owner, String reason) {
        requireTenant(tenantId);
        tx.executeWithoutResult(s -> TenantContext.runAs(tenantId, () -> {
            List<Row> all = q("SELECT id, full_name, email, status, is_owner FROM users WHERE tenant_id = :t FOR UPDATE", map("t", tenantId));
            Row u = all.stream().filter(x -> x.lng("id") == userId).findFirst().orElseThrow(() -> ApiException.notFound("User"));
            if (owner == u.bool("isOwner")) {
                throw ApiException.rule("NO_CHANGE", u.str("fullName") + (owner ? " is already a business owner." : " is not a business owner."));
            }
            Long ownerRole = q("SELECT id FROM roles WHERE tenant_id = :t AND code = 'BUSINESS_OWNER'", map("t", tenantId)).stream()
                    .findFirst().map(r -> r.lng("id")).orElse(null);
            if (owner) {
                if ("DISABLED".equals(u.str("status"))) throw ApiException.rule("USER_DISABLED", u.str("fullName") + "'s account is disabled. Ask the business to re-enable it first.");
                jdbc.update("UPDATE users SET is_owner = TRUE, all_branches = TRUE, updated_at = :now WHERE tenant_id = :t AND id = :u",
                        SqlRows.bind(map("now", Clock.now(), "t", tenantId, "u", userId)));
                if (ownerRole != null) {
                    jdbc.update("INSERT INTO user_roles (tenant_id, user_id, role_id) VALUES (:t, :u, :r) ON CONFLICT DO NOTHING", SqlRows.bind(map("t", tenantId, "u", userId, "r", ownerRole)));
                }
            } else {
                long others = all.stream().filter(x -> x.lng("id") != userId && x.bool("isOwner") && !"DISABLED".equals(x.str("status"))).count();
                if (others == 0) throw ApiException.rule("LAST_OWNER", "A business needs at least one active owner. Make someone else an owner first.");
                // Someone who was limited to some branches before becoming an owner goes back to those branches.
                jdbc.update("""
                        UPDATE users SET is_owner = FALSE, updated_at = :now,
                               all_branches = NOT EXISTS (SELECT 1 FROM user_branches ub WHERE ub.tenant_id = :t AND ub.user_id = :u)
                         WHERE tenant_id = :t AND id = :u""", SqlRows.bind(map("now", Clock.now(), "t", tenantId, "u", userId)));
                if (ownerRole != null) {
                    jdbc.update("DELETE FROM user_roles WHERE tenant_id = :t AND user_id = :u AND role_id = :r", SqlRows.bind(map("t", tenantId, "u", userId, "r", ownerRole)));
                }
                // Nobody is left without any access: someone with no other role becomes a Business Administrator.
                Long remaining = jdbc.queryForObject("SELECT COUNT(*) FROM user_roles WHERE tenant_id = :t AND user_id = :u", SqlRows.bind(map("t", tenantId, "u", userId)), Long.class);
                if (remaining != null && remaining == 0) {
                    jdbc.update("""
                            INSERT INTO user_roles (tenant_id, user_id, role_id) SELECT :t, :u, id FROM roles WHERE tenant_id = :t AND code IN ('BUSINESS_ADMINISTRATOR', 'HOSPITAL_ADMINISTRATOR')""",
                            SqlRows.bind(map("t", tenantId, "u", userId)));
                }
            }
            String what = (owner ? "Made " : "Removed ") + u.str("fullName") + " (" + u.str("email") + ")" + (owner ? " a business owner" : " as a business owner");
            audit.platform(owner ? "TENANT_OWNER_ADDED" : "TENANT_OWNER_REMOVED", tenantId, "USER", userId, what + ": " + reason, map("userId", userId, "reason", reason));
            audit.record(owner ? "OWNER_ADDED" : "OWNER_REMOVED", "USER", userId, what + " (by InventryPro support: " + reason + ")");
            notifications.send(com.inventrypro.notification.NotificationEvent.ACCOUNT_CHANGE, "WARNING", owner ? u.str("fullName") + " is now a business owner"
                    : u.str("fullName") + " is no longer a business owner", what + ". Reason given: " + reason, "/app/team", null, null);
        }));
    }

    public Map<String, Object> tenant(long id) {
        Row t = q("SELECT * FROM tenants WHERE id = :id", map("id", id)).stream().findFirst().orElseThrow(() -> ApiException.notFound("Business"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tenant", t);
        out.put("organisation", one("""
                SELECT name, legal_name, business_type, industry, email, phone, address_line, city, state, country, currency, registration_number,
                       tax_identification_number, vat_registered, vat_registration_number FROM organisations WHERE tenant_id = :id""", map("id", id)));
        out.put("owner", one("SELECT id, full_name, email, phone, status, email_verified_at, last_login_at FROM users WHERE tenant_id = :id AND is_owner ORDER BY id LIMIT 1", map("id", id)));
        out.put("owners", q("SELECT id, full_name, email FROM users WHERE tenant_id = :id AND is_owner ORDER BY id", map("id", id)));
        out.put("usage", one("""
                SELECT (SELECT COUNT(*) FROM users WHERE tenant_id = :id AND status <> 'DISABLED') AS users,
                       (SELECT COUNT(*) FROM branches WHERE tenant_id = :id AND status <> 'INACTIVE') AS branches,
                       (SELECT COUNT(*) FROM products WHERE tenant_id = :id) AS products,
                       (SELECT MAX(last_login_at) FROM users WHERE tenant_id = :id) AS last_activity""", map("id", id)));
        Row sub = one("""
                SELECT s.id, s.status, s.billing_cycle, s.price_amount, s.currency, s.trial_ends_at, s.current_period_start, s.current_period_end,
                       s.grace_ends_at, s.activated_at, s.auto_renew, s.cancel_at_period_end, s.card_last4, s.card_brand, s.plan_id,
                       p.name AS plan_name, p.code AS plan_code, p.billing_type, pp.name AS pending_plan_name, s.pending_cycle
                  FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id LEFT JOIN subscription_plans pp ON pp.id = s.pending_plan_id
                 WHERE s.tenant_id = :id""", map("id", id));
        out.put("subscription", sub);
        out.put("invoices", q("""
                SELECT i.id, i.invoice_no, i.purpose, i.billing_cycle, i.total, i.currency, i.status, i.issued_at, i.due_at, i.paid_at, p.name AS plan_name
                  FROM subscription_invoices i JOIN subscription_plans p ON p.id = i.plan_id WHERE i.tenant_id = :id ORDER BY i.id DESC LIMIT 20""", map("id", id)));
        out.put("payments", q("""
                SELECT reference, provider, test_mode, amount, currency, status, channel, failure_reason, created_at, verified_at
                  FROM payment_transactions WHERE tenant_id = :id ORDER BY id DESC LIMIT 20""", map("id", id)));
        out.put("events", q("SELECT event_type, from_status, to_status, mrr_delta, details, actor, created_at FROM subscription_events WHERE tenant_id = :id ORDER BY id DESC LIMIT 30", map("id", id)));
        out.put("audit", q("SELECT actor_name, action, summary, created_at FROM platform_audit_logs WHERE tenant_id = :id ORDER BY id DESC LIMIT 20", map("id", id)));
        return out;
    }

    private void requireTenant(long id) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM tenants WHERE id = :id", Map.of("id", id), Long.class) == 0) throw ApiException.notFound("Business");
    }

    public void setStatus(long id, boolean suspend, String reason) {
        requireTenant(id);
        tx.executeWithoutResult(s -> {
            int n = jdbc.update("""
                    UPDATE tenants SET status = :to, status_reason = :r, suspended_at = CASE WHEN :to = 'SUSPENDED' THEN :now ELSE NULL END, updated_at = :now
                     WHERE id = :id AND status = :from""", SqlRows.bind(map("to", suspend ? "SUSPENDED" : "ACTIVE", "from", suspend ? "ACTIVE" : "SUSPENDED",
                    "r", reason, "now", Clock.now(), "id", id)));
            if (n != 1) throw ApiException.conflict("STATUS_UNCHANGED", suspend ? "That business is not active." : "That business is not suspended.");
            if (suspend) {
                jdbc.update("UPDATE auth_sessions SET revoked_at = :now, revoked_reason = 'TENANT_SUSPENDED' WHERE tenant_id = :id AND revoked_at IS NULL",
                        SqlRows.bind(map("now", Clock.now(), "id", id)));
            }
            audit.platform(suspend ? "TENANT_SUSPENDED" : "TENANT_REACTIVATED", id, "TENANT", id, (suspend ? "Suspended" : "Reactivated") + " business " + id + ": " + reason,
                    Map.of("reason", reason));
            TenantContext.runAs(id, () -> audit.record(suspend ? "TENANT_SUSPENDED" : "TENANT_REACTIVATED", "TENANT", id,
                    "InventryPro " + (suspend ? "suspended" : "reactivated") + " this account: " + reason));
        });
    }

    /** Closes an account that is no longer used, or brings it back. Nothing is deleted: a closed account can always be restored. */
    public void setClosed(long id, boolean close, String reason) {
        requireTenant(id);
        tx.executeWithoutResult(s -> {
            int n = jdbc.update("UPDATE tenants SET status = :to, status_reason = :r, suspended_at = CASE WHEN :to = 'CLOSED' THEN :now ELSE NULL END, updated_at = :now "
                    + "WHERE id = :id AND " + (close ? "status <> 'CLOSED'" : "status = 'CLOSED'"), SqlRows.bind(map("to", close ? "CLOSED" : "ACTIVE", "r", reason, "now", Clock.now(), "id", id)));
            if (n != 1) throw ApiException.conflict("STATUS_UNCHANGED", close ? "That account is already deactivated." : "That account is not deactivated.");
            if (close) {
                jdbc.update("UPDATE auth_sessions SET revoked_at = :now, revoked_reason = 'TENANT_CLOSED' WHERE tenant_id = :id AND revoked_at IS NULL",
                        SqlRows.bind(map("now", Clock.now(), "id", id)));
            }
            String action = close ? "TENANT_DEACTIVATED" : "TENANT_RESTORED";
            audit.platform(action, id, "TENANT", id, (close ? "Deactivated" : "Restored") + " account " + id + ": " + reason, Map.of("reason", reason));
            TenantContext.runAs(id, () -> audit.record(action, "TENANT", id, "InventryPro " + (close ? "deactivated" : "restored") + " this account: " + reason));
        });
    }

    public Row manualPayment(long tenantId, BigDecimal amount, String reference, String channel, String note) {
        requireTenant(tenantId);
        Row done = TenantContext.callAs(tenantId, () -> subscriptions.recordManualPayment(amount, reference, channel, note));
        audit.platform("MANUAL_PAYMENT", tenantId, "PAYMENT", done.str("reference"), "Recorded a payment of NGN " + amount + " received by " + channel.toLowerCase().replace('_', ' ')
                + ", reference " + reference, map("amount", amount, "channel", channel, "note", note, "invoice", done.str("invoiceNo")));
        return done;
    }

    public void extend(long tenantId, boolean trial, java.time.LocalDate endsOn, String reason) {
        requireTenant(tenantId);
        String zone = one("SELECT timezone FROM organisations WHERE tenant_id = :id", map("id", tenantId)).str("timezone");
        Instant end = endsOn.plusDays(1).atStartOfDay(java.time.ZoneId.of(zone)).toInstant();
        TenantContext.runAs(tenantId, () -> subscriptions.setEndByPlatform(trial, end, reason));
        audit.platform("SUBSCRIPTION_EXTENDED", tenantId, "SUBSCRIPTION", tenantId, (trial ? "Trial" : "Subscription") + " of account " + tenantId + " set to run to " + endsOn + ": " + reason,
                map("trial", trial, "endsOn", endsOn.toString(), "reason", reason));
    }

    /** The hospital lifetime plan is a Super Admin's to give; billing staff can use every other plan. */
    public void requireMayGrant(long planId) {
        Row p = one("SELECT product, billing_type FROM subscription_plans WHERE id = :id", map("id", planId));
        if ("HOSPITAL".equals(p.str("product")) && "LIFETIME".equals(p.str("billingType")) && !com.inventrypro.security.Principals.isSystem()
                && !"SUPER_ADMIN".equals(com.inventrypro.security.Principals.require().adminRole())) {
            throw ApiException.forbidden("SUPER_ADMIN_ONLY", "Only a Super Admin can give a hospital the lifetime plan.");
        }
    }

    public void assignPlan(long tenantId, long planId, BillingCycle cycle, String reason) {
        requireTenant(tenantId);
        requireMayGrant(planId);
        String before = one("SELECT p.name FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id WHERE s.tenant_id = :id", map("id", tenantId)).str("name");
        TenantContext.runAs(tenantId, () -> subscriptions.assignByPlatform(planId, cycle, reason));
        String after = one("SELECT p.name FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id WHERE s.tenant_id = :id", map("id", tenantId)).str("name");
        audit.platform("TENANT_PLAN_SET", tenantId, "SUBSCRIPTION", tenantId, "Moved business " + tenantId + " from " + before + " to " + after
                + (cycle == null ? "" : " (" + cycle + ")") + ": " + reason, map("planId", planId, "cycle", cycle, "reason", reason));
    }

    public ProvisioningService.Provisioned create(ProvisioningService.Registration r) {
        var p = provisioning.provision(r, "PLATFORM", true);
        audit.platform("TENANT_CREATED", p.tenantId(), "TENANT", p.tenantId(), "Created business " + r.business().name() + "; owner invited at "
                + r.administrator().email(), null);
        return p;
    }
}
