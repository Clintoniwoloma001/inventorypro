package com.inventrypro.security;

import com.inventrypro.billing.Product;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.inventrypro.common.SqlRows.map;

/**
 * Server-side sessions. This class works across tenants by design: it is what establishes the tenant.
 * Refresh tokens rotate on every use; replaying an old one outside a short grace window revokes the session.
 */
@Service
@RequiredArgsConstructor
public class SessionService {
    /** Two tabs may refresh at the same moment; the loser presents the token that was just rotated. */
    private static final Duration ROTATION_GRACE = Duration.ofSeconds(30);

    /** What an approved support session can see. Ledgers, banking, tax and profit figures are deliberately absent. */
    static final Set<String> SUPPORT_PERMISSIONS = Set.of("dashboard.view", "products.view", "inventory.view",
            "inventory.movements", "sales.view_all", "customers.view", "suppliers.view", "purchases.view", "audit.view");

    private final NamedParameterJdbcTemplate jdbc;
    private final JwtService jwt;
    private final AppProperties props;

    public record Issued(String accessToken, long expiresInSeconds, String refreshToken, String sessionId) {}

    @Transactional
    public Issued openUser(long tenantId, long userId) {
        return open(AuthPrincipal.Type.USER, tenantId, userId, null, null, Clock.now().plus(props.security().refreshTokenTtl()));
    }

    @Transactional
    public Issued openAdmin(long adminId) {
        return open(AuthPrincipal.Type.PLATFORM_ADMIN, null, null, adminId, null, Clock.now().plus(props.security().refreshTokenTtl()));
    }

    /** Support sessions get no refresh token: they end with the access token or the grant, whichever is first. */
    @Transactional
    public Issued openSupport(long tenantId, long adminId, long grantId, Instant grantExpiry) {
        return open(AuthPrincipal.Type.SUPPORT, tenantId, null, adminId, grantId, grantExpiry);
    }

    private Issued open(AuthPrincipal.Type type, Long tenantId, Long userId, Long adminId, Long grantId, Instant expires) {
        String id = UUID.randomUUID().toString();
        String refresh = type == AuthPrincipal.Type.SUPPORT ? null : Tokens.random();
        RequestInfo info = RequestInfo.current();
        Instant now = Clock.now();
        jdbc.update("""
                INSERT INTO auth_sessions (id, principal_type, tenant_id, user_id, admin_id, support_grant_id, refresh_hash,
                                           ip_address, user_agent, created_at, last_used_at, expires_at)
                VALUES (:id, :type, :tenant, :user, :admin, :grant, :hash, :ip, :ua, :now, :now, :exp)""",
                SqlRows.bind(map("id", id, "type", type, "tenant", tenantId, "user", userId, "admin", adminId, "grant", grantId,
                        "hash", refresh == null ? null : Tokens.sha256(refresh), "ip", info.ip(), "ua", info.userAgent(),
                        "now", now, "exp", expires)));
        return new Issued(jwt.issue(id), jwt.ttlSeconds(), refresh, id);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Issued refresh(String rawToken, AuthPrincipal.Type expected) {
        String hash = Tokens.sha256(rawToken);
        Row s = jdbc.query("""
                SELECT * FROM auth_sessions
                 WHERE (refresh_hash = :h OR previous_refresh_hash = :h) AND principal_type = :type FOR UPDATE""",
                Map.of("h", hash, "type", expected.name()), SqlRows.MAPPER).stream().findFirst()
                .orElseThrow(SessionService::expired);
        Instant now = Clock.now();
        if (s.get("revokedAt") != null || s.instant("expiresAt").isBefore(now)) throw expired();

        if (!hash.equals(s.str("refreshHash"))) {
            if (s.instant("rotatedAt").plus(ROTATION_GRACE).isAfter(now)) {
                return new Issued(jwt.issue(s.str("id")), jwt.ttlSeconds(), null, s.str("id"));
            }
            revoke(s.str("id"), "REFRESH_REUSE");
            throw expired();
        }
        String next = Tokens.random();
        jdbc.update("""
                UPDATE auth_sessions SET previous_refresh_hash = refresh_hash, refresh_hash = :next, rotated_at = :now,
                       last_used_at = :now, expires_at = :exp WHERE id = :id""",
                SqlRows.bind(map("next", Tokens.sha256(next), "now", now, "exp", now.plus(props.security().refreshTokenTtl()), "id", s.str("id"))));
        return new Issued(jwt.issue(s.str("id")), jwt.ttlSeconds(), next, s.str("id"));
    }

    private static ApiException expired() {
        return ApiException.unauthorized("SESSION_EXPIRED", "Your session has ended. Sign in again.");
    }

    @Transactional
    public void revoke(String sessionId, String reason) {
        jdbc.update("UPDATE auth_sessions SET revoked_at = :now, revoked_reason = :r WHERE id = :id AND revoked_at IS NULL",
                SqlRows.bind(map("now", Clock.now(), "r", reason, "id", sessionId)));
    }

    @Transactional
    public void revokeAllForUser(long tenantId, long userId, String exceptSessionId, String reason) {
        jdbc.update("""
                UPDATE auth_sessions SET revoked_at = :now, revoked_reason = :r
                 WHERE tenant_id = :t AND user_id = :u AND revoked_at IS NULL AND id <> :keep""",
                SqlRows.bind(map("now", Clock.now(), "r", reason, "t", tenantId, "u", userId, "keep", exceptSessionId == null ? "" : exceptSessionId)));
    }

    @Transactional
    public void revokeAllForAdmin(long adminId, String exceptSessionId) {
        jdbc.update("UPDATE auth_sessions SET revoked_at = :now, revoked_reason = 'ADMIN_CHANGE' WHERE admin_id = :a AND revoked_at IS NULL AND id <> :keep",
                SqlRows.bind(map("now", Clock.now(), "a", adminId, "keep", exceptSessionId == null ? "" : exceptSessionId)));
    }

    /** Resolves the live principal for a session, or empty when anything about it is no longer valid. */
    @Transactional(readOnly = true)
    public Optional<AuthPrincipal> principal(String sessionId) {
        List<Row> rows = jdbc.query("""
                SELECT s.id, s.principal_type, s.tenant_id, s.user_id, s.admin_id, s.support_grant_id,
                       u.full_name, u.email, u.is_owner, u.all_branches, u.status AS user_status, u.must_change_password,
                       a.full_name AS admin_name, a.email AS admin_email, a.role AS admin_role, a.status AS admin_status,
                       a.must_change_password AS admin_must_change, t.status AS tenant_status, t.product, sub.status AS subscription_status,
                       g.status AS grant_status, g.expires_at AS grant_expires
                  FROM auth_sessions s
                  LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.user_id
                  LEFT JOIN platform_admins a ON a.id = s.admin_id
                  LEFT JOIN tenants t ON t.id = s.tenant_id
                  LEFT JOIN subscriptions sub ON sub.tenant_id = s.tenant_id
                  LEFT JOIN support_access_grants g ON g.tenant_id = s.tenant_id AND g.id = s.support_grant_id
                 WHERE s.id = :id AND s.revoked_at IS NULL AND s.expires_at > :now""",
                SqlRows.bind(map("id", sessionId, "now", Clock.now())), SqlRows.MAPPER);
        if (rows.isEmpty()) return Optional.empty();
        Row r = rows.getFirst();
        return switch (AuthPrincipal.Type.valueOf(r.str("principalType"))) {
            case USER -> {
                if (!"ACTIVE".equals(r.str("userStatus"))) yield Optional.empty();
                Map<String, Object> key = Map.of("t", r.lng("tenantId"), "u", r.lng("userId"));
                Set<String> permissions = new HashSet<>(jdbc.queryForList("""
                        SELECT DISTINCT rp.permission_code FROM user_roles ur
                          JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                         WHERE ur.tenant_id = :t AND ur.user_id = :u""", key, String.class));
                if (r.bool("isOwner")) permissions.addAll(jdbc.queryForList("SELECT code FROM permissions WHERE product IN ('SHARED', :product)",
                        Map.of("product", r.str("product")), String.class));
                boolean all = r.bool("allBranches") || r.bool("isOwner");
                Set<Long> branches = all ? Set.of() : new HashSet<>(jdbc.queryForList(
                        "SELECT branch_id FROM user_branches WHERE tenant_id = :t AND user_id = :u", key, Long.class));
                yield Optional.of(new AuthPrincipal(AuthPrincipal.Type.USER, sessionId, r.lng("tenantId"), r.lng("userId"), null, null,
                        r.str("fullName"), r.str("email"), r.bool("isOwner"), all, branches, Set.copyOf(permissions), null,
                        r.bool("mustChangePassword"), r.str("tenantStatus"), r.str("subscriptionStatus"), Product.valueOf(r.str("product"))));
            }
            case PLATFORM_ADMIN -> "ACTIVE".equals(r.str("adminStatus"))
                    ? Optional.of(new AuthPrincipal(AuthPrincipal.Type.PLATFORM_ADMIN, sessionId, null, null, r.lng("adminId"), null,
                        r.str("adminName"), r.str("adminEmail"), false, false, Set.of(), Set.of(), r.str("adminRole"),
                        r.bool("adminMustChange"), null, null, null))
                    : Optional.empty();
            case SUPPORT -> "ACTIVE".equals(r.str("adminStatus")) && "APPROVED".equals(r.str("grantStatus"))
                    && r.instant("grantExpires").isAfter(Instant.now())
                    ? Optional.of(new AuthPrincipal(AuthPrincipal.Type.SUPPORT, sessionId, r.lng("tenantId"), null, r.lng("adminId"),
                        r.lng("supportGrantId"), r.str("adminName") + " (InventryPro support)", r.str("adminEmail"), false, true,
                        Set.of(), SUPPORT_PERMISSIONS, null, false, r.str("tenantStatus"), r.str("subscriptionStatus"), Product.valueOf(r.str("product"))))
                    : Optional.empty();
        };
    }
}
