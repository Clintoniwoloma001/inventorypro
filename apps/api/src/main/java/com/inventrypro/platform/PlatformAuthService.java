package com.inventrypro.platform;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.org.AuthService;
import com.inventrypro.org.PasswordPolicy;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SessionService;
import com.inventrypro.security.Tokens;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.inventrypro.common.SqlRows.map;

/** Sign-in and account management for InventryPro staff. Entirely separate from business users. */
@Service
@RequiredArgsConstructor
public class PlatformAuthService {
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(15);
    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final SessionService sessions;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private volatile String decoy;

    private Optional<Row> byEmail(String email) {
        return jdbc.query("SELECT * FROM platform_admins WHERE email = :e", Map.of("e", AuthService.normalise(email)), SqlRows.MAPPER).stream().findFirst();
    }

    public SessionService.Issued login(String email, String password) {
        Optional<Row> found = byEmail(email);
        if (found.isEmpty()) {
            if (decoy == null) decoy = encoder.encode(Tokens.random());
            encoder.matches(password, decoy);
            throw bad();
        }
        Row a = found.get();
        Instant locked = a.instant("lockedUntil");
        if (locked != null && locked.isAfter(Instant.now())) {
            throw ApiException.unauthorized("ACCOUNT_LOCKED", "Too many wrong passwords. Wait 15 minutes and try again.");
        }
        if (!encoder.matches(password, a.str("passwordHash"))) {
            tx.executeWithoutResult(s -> jdbc.update("""
                    UPDATE platform_admins SET locked_until = CASE WHEN failed_attempts + 1 >= :max THEN :until ELSE locked_until END,
                           failed_attempts = CASE WHEN failed_attempts + 1 >= :max THEN 0 ELSE failed_attempts + 1 END WHERE id = :id""",
                    SqlRows.bind(map("max", MAX_FAILURES, "until", Clock.now().plus(LOCK), "id", a.lng("id")))));
            throw bad();
        }
        if (!"ACTIVE".equals(a.str("status"))) throw ApiException.unauthorized("ACCOUNT_DISABLED", "This administrator account is disabled.");
        return tx.execute(s -> {
            jdbc.update("UPDATE platform_admins SET failed_attempts = 0, locked_until = NULL, last_login_at = :now WHERE id = :id",
                    SqlRows.bind(map("now", Clock.now(), "id", a.lng("id"))));
            var issued = sessions.openAdmin(a.lng("id"));
            jdbc.update("""
                    INSERT INTO platform_audit_logs (admin_id, actor_name, action, summary, ip_address, created_at)
                    VALUES (:a, :n, 'ADMIN_LOGIN', :s, :ip, :now)""", SqlRows.bind(map("a", a.lng("id"), "n", a.str("fullName"),
                    "s", a.str("fullName") + " signed in", "ip", com.inventrypro.security.RequestInfo.current().ip(), "now", Clock.now())));
            return issued;
        });
    }

    private static ApiException bad() {
        return ApiException.unauthorized("INVALID_CREDENTIALS", "The email address or password is not correct.");
    }

    @Transactional
    public void changePassword(String current, String next) {
        AuthPrincipal p = Principals.require();
        Row a = jdbc.query("SELECT * FROM platform_admins WHERE id = :id FOR UPDATE", Map.of("id", p.adminId()), SqlRows.MAPPER).getFirst();
        if (!encoder.matches(current, a.str("passwordHash"))) throw ApiException.badRequest("WRONG_PASSWORD", "Your current password is not correct.");
        if (encoder.matches(next, a.str("passwordHash"))) throw ApiException.badRequest("WEAK_PASSWORD", "Choose a new password.");
        PasswordPolicy.check(next, a.str("email"));
        if (next.length() < 12) throw ApiException.badRequest("WEAK_PASSWORD", "Administrator passwords need at least 12 characters.");
        jdbc.update("UPDATE platform_admins SET password_hash = :h, must_change_password = FALSE, updated_at = :now WHERE id = :id",
                SqlRows.bind(map("h", encoder.encode(next), "now", Clock.now(), "id", p.adminId())));
        sessions.revokeAllForAdmin(p.adminId(), p.sessionId());
        audit.platform("ADMIN_PASSWORD_CHANGED", null, "ADMIN", p.adminId(), p.name() + " changed their password", null);
    }

    public List<Row> list() {
        return jdbc.query("SELECT id, email, full_name, role, status, must_change_password, last_login_at, created_at FROM platform_admins ORDER BY id", SqlRows.MAPPER);
    }

    /** New administrators get a temporary password that they must change at first sign-in. */
    @Transactional
    public long create(String email, String fullName, String role, String temporaryPassword) {
        String e = AuthService.normalise(email);
        if (byEmail(e).isPresent()) throw ApiException.conflict("EMAIL_IN_USE", "An administrator with that email already exists.");
        PasswordPolicy.check(temporaryPassword, e);
        if (temporaryPassword.length() < 12) throw ApiException.badRequest("WEAK_PASSWORD", "Administrator passwords need at least 12 characters.");
        jdbc.update("""
                INSERT INTO platform_admins (email, password_hash, full_name, role, status, must_change_password, created_at, updated_at)
                VALUES (:e, :h, :n, :r, 'ACTIVE', TRUE, :now, :now)""", SqlRows.bind(map("e", e, "h", encoder.encode(temporaryPassword), "n", fullName.trim(), "r", role, "now", Clock.now())));
        long id = jdbc.queryForObject("SELECT id FROM platform_admins WHERE email = :e", Map.of("e", e), Long.class);
        audit.platform("ADMIN_CREATED", null, "ADMIN", id, "Added administrator " + fullName + " (" + role + ")", null);
        return id;
    }

    @Transactional
    public void setStatus(long id, String status) {
        AuthPrincipal p = Principals.require();
        if (p.adminId() == id) throw ApiException.rule("OWN_ACCOUNT", "You cannot disable your own account.");
        if ("DISABLED".equals(status) && jdbc.queryForObject("""
                SELECT COUNT(*) FROM platform_admins WHERE role = 'SUPER_ADMIN' AND status = 'ACTIVE' AND id <> :id""", Map.of("id", id), Long.class) == 0) {
            throw ApiException.rule("LAST_SUPER_ADMIN", "At least one active super administrator must remain.");
        }
        if (jdbc.update("UPDATE platform_admins SET status = :s, updated_at = :now WHERE id = :id", SqlRows.bind(map("s", status, "now", Clock.now(), "id", id))) != 1) {
            throw ApiException.notFound("Administrator");
        }
        if ("DISABLED".equals(status)) sessions.revokeAllForAdmin(id, null);
        audit.platform("ADMIN_" + status, null, "ADMIN", id, "Administrator " + id + " " + status.toLowerCase(), null);
    }
}
