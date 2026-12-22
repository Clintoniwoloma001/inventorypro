package com.inventrypro.org;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SessionService;
import com.inventrypro.security.Tokens;
import com.inventrypro.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

import static com.inventrypro.common.SqlRows.map;

/** Sign-in and credential management for business users. Email addresses are unique across the platform. */
@Service
@RequiredArgsConstructor
public class AuthService {
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(15);

    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final SessionService sessions;
    private final AuditService audit;
    private final com.inventrypro.audit.LossPrevention flags;
    private final EmailOutbox outbox;
    private final TransactionTemplate tx;

    /** Used to spend the same time on unknown addresses as on real ones. */
    private volatile String decoyHash;

    public SessionService.Issued login(String email, String password) {
        Optional<Row> found = byEmail(email);
        if (found.isEmpty() || found.get().get("passwordHash") == null) {
            if (decoyHash == null) decoyHash = encoder.encode(Tokens.random());
            encoder.matches(password, decoyHash);
            throw bad();
        }
        Row u = found.get();
        Instant locked = u.instant("lockedUntil");
        if (locked != null && locked.isAfter(Instant.now())) {
            throw ApiException.unauthorized("ACCOUNT_LOCKED", "Too many wrong passwords. Wait 15 minutes or reset your password.");
        }
        long tenant = u.lng("tenantId");
        if (!encoder.matches(password, u.str("passwordHash"))) {
            TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> {
                jdbc.update("""
                        UPDATE users SET locked_until = CASE WHEN failed_attempts + 1 >= :max THEN :until ELSE locked_until END,
                               failed_attempts = CASE WHEN failed_attempts + 1 >= :max THEN 0 ELSE failed_attempts + 1 END WHERE tenant_id = :t AND id = :id""",
                        SqlRows.bind(map("max", MAX_FAILURES, "until", Clock.now().plus(LOCK), "t", tenant, "id", u.lng("id"))));
                audit.recordFor(u.lng("id"), u.str("fullName"), u.lng("defaultBranchId"), "LOGIN_FAILED", "Failed sign-in for " + u.str("email"));
                Boolean nowLocked = jdbc.queryForObject("SELECT locked_until IS NOT NULL AND locked_until > :now FROM users WHERE tenant_id = :t AND id = :id",
                        SqlRows.bind(map("now", Clock.now(), "t", tenant, "id", u.lng("id"))), Boolean.class);
                if (Boolean.TRUE.equals(nowLocked)) {
                    flags.flagAbout(u.lng("id"), u.str("fullName"), "ACCOUNT_LOCKED", "CRITICAL", u.str("fullName") + "'s account was locked after repeated wrong passwords",
                            "Someone may be trying to sign in as " + u.str("fullName") + ". It unlocks in 15 minutes; set a new temporary password if it was not them.",
                            "/app/activity?userId=" + u.lng("id") + "&signIns=1", u.lng("defaultBranchId"));
                }
            }));
            throw bad();
        }
        if (!"ACTIVE".equals(u.str("status"))) {
            throw ApiException.unauthorized("ACCOUNT_DISABLED", "This account is not active. Ask your business owner.");
        }
        return TenantContext.callAs(tenant, () -> tx.execute(s -> {
            jdbc.update("UPDATE users SET failed_attempts = 0, locked_until = NULL, last_login_at = :now WHERE tenant_id = :t AND id = :id",
                    SqlRows.bind(map("now", Clock.now(), "t", tenant, "id", u.lng("id"))));
            audit.recordFor(u.lng("id"), u.str("fullName"), u.lng("defaultBranchId"), "LOGIN", u.str("fullName") + " signed in");
            return sessions.openUser(tenant, u.lng("id"));
        }));
    }

    private static ApiException bad() {
        return ApiException.unauthorized("INVALID_CREDENTIALS", "The email address or password is not correct.");
    }

    private Optional<Row> byEmail(String email) {
        return jdbc.query("SELECT id, tenant_id, email, full_name, password_hash, status, locked_until, default_branch_id FROM users WHERE email = :e",
                map("e", normalise(email)), SqlRows.MAPPER).stream().findFirst();
    }

    public static String normalise(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /** Always succeeds from the caller's point of view, so it cannot be used to discover accounts. */
    public void forgotPassword(String email) {
        byEmail(email).filter(u -> "ACTIVE".equals(u.str("status"))).ifPresent(u -> TenantContext.runAs(u.lng("tenantId"), () ->
                tx.executeWithoutResult(s -> {
                    String token = issueToken(u.lng("tenantId"), u.lng("id"), "PASSWORD_RESET", Duration.ofMinutes(60));
                    outbox.queue(u.lng("tenantId"), u.str("email"), "Reset your InventryPro password", "Reset your password",
                            "Use the button below within 60 minutes. If you did not ask for this, ignore this email and your password stays the same.",
                            "Choose a new password", "/reset-password?token=" + token);
                    audit.record("PASSWORD_RESET_REQUESTED", "USER", u.lng("id"), "Password reset requested for " + u.str("email"));
                })));
    }

    public String issueToken(long tenantId, long userId, String purpose, Duration life) {
        String token = Tokens.random();
        jdbc.update("UPDATE auth_tokens SET used_at = :now WHERE tenant_id = :t AND user_id = :u AND purpose = :p AND used_at IS NULL",
                SqlRows.bind(map("now", Clock.now(), "t", tenantId, "u", userId, "p", purpose)));
        jdbc.update("INSERT INTO auth_tokens (tenant_id, user_id, purpose, token_hash, expires_at, created_at) VALUES (:t, :u, :p, :h, :e, :now)",
                SqlRows.bind(map("t", tenantId, "u", userId, "p", purpose, "h", Tokens.sha256(token), "e", Clock.now().plus(life), "now", Clock.now())));
        return token;
    }

    private Row consume(String token, String... purposes) {
        Row t = jdbc.query("""
                SELECT t.*, u.email, u.status AS user_status FROM auth_tokens t JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.user_id
                 WHERE t.token_hash = :h AND t.purpose IN (:p) AND t.used_at IS NULL AND t.expires_at > :now""",
                SqlRows.bind(map("h", Tokens.sha256(token), "p", java.util.List.of(purposes), "now", Clock.now())), SqlRows.MAPPER).stream().findFirst()
                .orElseThrow(() -> ApiException.badRequest("LINK_EXPIRED", "This link has expired or was already used. Ask for a new one."));
        int used = jdbc.update("UPDATE auth_tokens SET used_at = :now WHERE id = :id AND used_at IS NULL", SqlRows.bind(map("now", Clock.now(), "id", t.lng("id"))));
        if (used != 1) throw ApiException.badRequest("LINK_EXPIRED", "This link was already used.");
        return t;
    }

    /** Serves both password resets and accepting an invitation; either proves control of the mailbox. */
    public void resetPassword(String token, String password) {
        tx.executeWithoutResult(s -> {
            Row t = consume(token, "PASSWORD_RESET", "INVITE");
            PasswordPolicy.check(password, t.str("email"));
            jdbc.update("""
                    UPDATE users SET password_hash = :h, status = CASE WHEN status = 'INVITED' THEN 'ACTIVE' ELSE status END, must_change_password = FALSE,
                           failed_attempts = 0, locked_until = NULL, password_changed_at = :now,
                           email_verified_at = COALESCE(email_verified_at, :now), updated_at = :now WHERE tenant_id = :t AND id = :u""",
                    SqlRows.bind(map("h", encoder.encode(password), "now", Clock.now(), "t", t.lng("tenantId"), "u", t.lng("userId"))));
            sessions.revokeAllForUser(t.lng("tenantId"), t.lng("userId"), null, "PASSWORD_RESET");
            TenantContext.runAs(t.lng("tenantId"), () -> audit.record("PASSWORD_SET", "USER", t.lng("userId"), "Password set for " + t.str("email")));
        });
    }

    public void verifyEmail(String token) {
        tx.executeWithoutResult(s -> {
            Row t = consume(token, "EMAIL_VERIFY");
            jdbc.update("UPDATE users SET email_verified_at = :now WHERE tenant_id = :t AND id = :u",
                    SqlRows.bind(map("now", Clock.now(), "t", t.lng("tenantId"), "u", t.lng("userId"))));
        });
    }

    public void changePassword(String current, String next) {
        AuthPrincipal p = Principals.require();
        if (p.userId() == null) throw ApiException.forbidden("NOT_PERMITTED", "This session cannot change passwords.");
        tx.executeWithoutResult(s -> {
            Row u = byEmail(p.email()).orElseThrow(() -> ApiException.notFound("User"));
            if (!encoder.matches(current, u.str("passwordHash"))) throw ApiException.badRequest("WRONG_PASSWORD", "Your current password is not correct.");
            if (encoder.matches(next, u.str("passwordHash"))) throw ApiException.badRequest("WEAK_PASSWORD", "Choose a password you have not used here before.");
            PasswordPolicy.check(next, p.email());
            jdbc.update("UPDATE users SET password_hash = :h, must_change_password = FALSE, password_changed_at = :now, updated_at = :now WHERE tenant_id = :t AND id = :u",
                    SqlRows.bind(map("h", encoder.encode(next), "now", Clock.now(), "t", p.tenantId(), "u", p.userId())));
            sessions.revokeAllForUser(p.tenantId(), p.userId(), p.sessionId(), "PASSWORD_CHANGED");
            audit.record("PASSWORD_CHANGED", "USER", p.userId(), p.name() + " changed their password");
        });
    }
}
