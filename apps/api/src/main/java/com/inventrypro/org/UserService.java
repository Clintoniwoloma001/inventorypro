package com.inventrypro.org;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Limit;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.security.SessionService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

@Service
@RequiredArgsConstructor
public class UserService {
    private final UserRepository users;
    private final EmployeeRepository employees;
    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final EntitlementService entitlements;
    private final AuthService auth;
    private final SessionService sessions;
    private final EmailOutbox outbox;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final NotificationService notifications;
    private final Numbers numbers;

    /** A temporary password is optional; without one the person receives an email invitation. */
    public record NewUser(@NotBlank @Size(max = 120) String fullName, @NotBlank @Email @Size(max = 190) String email, @Size(max = 40) String phone,
                          @NotEmpty Set<Long> roleIds, boolean allBranches, Set<Long> branchIds, @Size(max = 200) String temporaryPassword) {}

    public record EditUser(@NotBlank @Size(max = 120) String fullName, @Size(max = 40) String phone, @NotEmpty Set<Long> roleIds,
                           boolean allBranches, Set<Long> branchIds, @Pattern(regexp = "ACTIVE|DISABLED") String status) {}

    public record EmployeeForm(@NotBlank @Size(max = 120) String fullName, @Size(max = 100) String jobTitle, @Size(max = 40) String phone,
                               @Email @Size(max = 190) String email, Long branchId, Long userId, LocalDate hiredOn,
                               @Pattern(regexp = "ACTIVE|LEFT") String status) {}

    @Transactional(readOnly = true)
    public List<Row> list() {
        List<Row> out = db.list("""
                SELECT u.id, u.full_name, u.email, u.phone, u.status, u.is_owner AS owner, u.all_branches, u.default_branch_id, u.last_login_at,
                       u.locked_until, u.must_change_password, u.created_at,
                       (SELECT MAX(a.created_at) FROM audit_logs a WHERE a.tenant_id = u.tenant_id AND a.user_id = u.id) AS last_activity_at
                  FROM users u WHERE u.tenant_id = :tenantId ORDER BY u.is_owner DESC, u.full_name""");
        AuthPrincipal me = Principals.require();
        // Managers limited to some branches see only the staff of those branches.
        boolean every = everyBranch();
        if (!every) out.removeIf(u -> u.bool("allBranches") || u.bool("owner"));
        for (Row u : out) {
            u.put("roles", db.list("SELECT r.id, r.name FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id WHERE ur.tenant_id = :tenantId AND ur.user_id = :u", map("u", u.lng("id"))));
            u.put("branchIds", db.list("SELECT branch_id FROM user_branches WHERE tenant_id = :tenantId AND user_id = :u", map("u", u.lng("id"))).stream().map(r -> r.lng("branchId")).toList());
        }
        if (!every) out.removeIf(u -> !me.branchIds().containsAll((java.util.Collection<?>) u.get("branchIds")));
        return out;
    }

    @Transactional
    public long create(NewUser f) {
        long id = add(f);
        notifications.send(NotificationEvent.ACCOUNT_CHANGE, "INFO", "New user added", f.fullName().trim() + " can now access your business account.", "/app/team", null, null);
        return id;
    }

    /** An account for somebody already on the staff register. These are often made for a whole list at once, so the owner hears once a day, not once a person. */
    @Transactional
    public long createForStaff(NewUser f) {
        long id = add(f);
        notifications.send(NotificationEvent.ACCOUNT_CHANGE, "INFO", "Accounts created for staff", "Accounts were created for people on the staff register. See who has access under Users and roles.", "/hospital/team", "STAFF_ACCOUNTS:" + LocalDate.now(), null);
        return id;
    }

    private long add(NewUser f) {
        entitlements.requireCapacity(Limit.MAX_USERS);
        String email = AuthService.normalise(f.email());
        if (jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = :e", Map.of("e", email), Long.class) > 0) {
            throw ApiException.conflict("EMAIL_IN_USE", "That email address already has an InventryPro account.");
        }
        User u = new User();
        u.setEmail(email);
        u.setFullName(f.fullName().trim());
        u.setPhone(f.phone());
        boolean temporary = f.temporaryPassword() != null && !f.temporaryPassword().isBlank();
        if (temporary) {
            PasswordPolicy.check(f.temporaryPassword(), email);
            u.setPasswordHash(encoder.encode(f.temporaryPassword()));
            u.setMustChangePassword(true);
        }
        u.setStatus(temporary ? "ACTIVE" : "INVITED");
        users.save(u);
        assign(u, f.roleIds(), f.allBranches(), f.branchIds());
        if (!temporary) invite(u);
        audit.record("USER_CREATED", "USER", u.getId(), "Added user " + u.getFullName() + " (" + email + ")", null, Map.of("roleIds", f.roleIds()));
        return u.getId();
    }

    private void invite(User u) {
        String business = db.require("Business", "SELECT name FROM organisations WHERE tenant_id = :tenantId", Map.of()).str("name");
        long tenant = TenantContext.require();
        outbox.queue(tenant, u.getEmail(), "You have been invited to " + business + " on InventryPro", "Join " + business,
                Principals.current().map(AuthPrincipal::name).orElse("Your administrator") + " added you to InventryPro. Choose a password to get started. The link works for 7 days.",
                "Accept invitation", "/reset-password?token=" + auth.issueToken(tenant, u.getId(), "INVITE", Duration.ofDays(7)));
    }

    @Transactional
    public void resendInvite(long id) {
        User u = require(id);
        requireManageable(u);
        if (!"INVITED".equals(u.getStatus())) throw ApiException.rule("NOT_INVITED", "That user has already joined.");
        invite(u);
    }

    /** The owner (or a manager) sets a temporary password, for staff without email access. They choose their own at next sign-in. */
    @Transactional
    public void setTemporaryPassword(long id, String password) {
        User u = require(id);
        requireManageable(u);
        // InventryPro may start an owner off. Once they have joined, only they choose their password, through a link sent to their email.
        boolean starting = "INVITED".equals(u.getStatus()) && Principals.require().type() == AuthPrincipal.Type.SUPPORT;
        if (u.isOwner() && !starting) throw ApiException.forbidden("OWNER_ACCOUNT", "The owner chooses their own password.");
        if ("DISABLED".equals(u.getStatus())) throw ApiException.rule("ACCOUNT_STOPPED", "Restore this account's access first.");
        if (Objects.equals(u.getId(), Principals.userIdOrNull())) throw ApiException.rule("OWN_ACCOUNT", "Change your own password from your profile.");
        PasswordPolicy.check(password, u.getEmail());
        u.setPasswordHash(encoder.encode(password));
        u.setMustChangePassword(true);
        u.setFailedAttempts(0);
        u.setLockedUntil(null);
        if ("INVITED".equals(u.getStatus())) u.setStatus("ACTIVE");
        users.save(u);
        sessions.revokeAllForUser(TenantContext.require(), id, null, "PASSWORD_RESET_BY_MANAGER");
        audit.record("PASSWORD_RESET_BY_MANAGER", "USER", id, "Set a temporary password for " + u.getFullName(), u.getDefaultBranchId(), null);
    }

    /** Emails a link to choose a new password, for a member of staff or an owner who has lost theirs. */
    @Transactional
    public void sendPasswordLink(long id) {
        User u = require(id);
        requireManageable(u);
        if ("DISABLED".equals(u.getStatus())) throw ApiException.rule("ACCOUNT_STOPPED", "Restore this account's access first.");
        if ("INVITED".equals(u.getStatus())) {
            invite(u);
            return;
        }
        long tenant = TenantContext.require();
        outbox.queue(tenant, u.getEmail(), "Choose a new password", "Choose a new password", Principals.current().map(AuthPrincipal::name).orElse("Your administrator") + " sent you this link to choose a new password. It works for 24 hours. Your current password keeps working until you use it.",
                "Choose a new password", "/reset-password?token=" + auth.issueToken(tenant, u.getId(), "PASSWORD_RESET", Duration.ofHours(24)));
        audit.record("PASSWORD_LINK_SENT", "USER", id, "Sent " + u.getFullName() + " a link to choose a new password");
    }

    /** A hospital's owner and administrators look after the staff of every site, wherever they themselves work. */
    private static boolean everyBranch() {
        AuthPrincipal me = Principals.require();
        return me.allBranches() || (me.hospital() && me.can("users.manage"));
    }

    /** People limited to some branches can only manage staff who work entirely within those branches. */
    private void requireManageable(User u) {
        AuthPrincipal me = Principals.require();
        if (everyBranch()) return;
        Set<Long> theirs = new java.util.HashSet<>(db.list("SELECT branch_id FROM user_branches WHERE tenant_id = :tenantId AND user_id = :u", map("u", u.getId()))
                .stream().map(r -> r.lng("branchId")).toList());
        if (u.isOwner() || u.isAllBranches() || !me.branchIds().containsAll(theirs)) {
            throw ApiException.forbidden("NOT_PERMITTED", "That person works in branches you do not manage.");
        }
    }

    @Transactional
    public void update(long id, EditUser f) {
        User u = require(id);
        requireManageable(u);
        if (u.isOwner() && !Principals.require().owner()) throw ApiException.forbidden("OWNER_ACCOUNT", "Only the owner can change the owner's account.");
        if (u.isOwner() && "DISABLED".equals(f.status())) throw ApiException.rule("OWNER_ACCOUNT", "The owner's account cannot be disabled.");
        boolean enabling = "DISABLED".equals(u.getStatus()) && "ACTIVE".equals(f.status());
        if (enabling) entitlements.requireCapacity(Limit.MAX_USERS);
        u.setFullName(f.fullName().trim());
        u.setPhone(f.phone());
        if (f.status() != null && !("INVITED".equals(u.getStatus()) && "ACTIVE".equals(f.status()))) {
            u.setStatus(enabling && u.getPasswordHash() == null ? "INVITED" : f.status());
        }
        users.save(u);
        if (!u.isOwner()) assign(u, f.roleIds(), f.allBranches(), f.branchIds());
        if ("DISABLED".equals(u.getStatus())) sessions.revokeAllForUser(TenantContext.require(), id, null, "USER_DISABLED");
        audit.record("USER_UPDATED", "USER", id, "Updated user " + u.getFullName() + " (" + u.getStatus().toLowerCase() + ")", null,
                map("roleIds", f.roleIds(), "branchIds", f.branchIds(), "allBranches", f.allBranches()));
    }

    private void assign(User u, Set<Long> roleIds, boolean allBranches, Set<Long> branchIds) {
        db.update("DELETE FROM user_roles WHERE tenant_id = :tenantId AND user_id = :u", map("u", u.getId()));
        for (Long role : roleIds) {
            Row r = db.require("Role", "SELECT code, is_system FROM roles WHERE tenant_id = :tenantId AND id = :id", map("id", role));
            if (RoleTemplate.BUSINESS_OWNER.name().equals(r.str("code")) && !Principals.require().owner()) {
                throw ApiException.forbidden("NOT_PERMITTED", "Only the owner can assign the owner role.");
            }
            List<Row> excess = db.list("SELECT permission_code FROM role_permissions WHERE tenant_id = :tenantId AND role_id = :r", map("r", role))
                    .stream().filter(p -> !Principals.can(p.str("permissionCode"))).toList();
            // In a hospital the person who gives access need not hold it: an administrator appoints a pharmacist without being
            // able to dispense. That covers the ready-made roles only, and never one's own account.
            boolean appointing = Principals.require().hospital() && r.bool("isSystem") && !Objects.equals(u.getId(), Principals.userIdOrNull())
                    && !RoleTemplate.BUSINESS_OWNER.name().equals(r.str("code"));
            if (!excess.isEmpty() && !appointing) throw ApiException.forbidden("NOT_PERMITTED", "You cannot assign a role with more access than your own.");
            db.insert("user_roles", map("user_id", u.getId(), "role_id", role));
        }
        db.update("DELETE FROM user_branches WHERE tenant_id = :tenantId AND user_id = :u", map("u", u.getId()));
        Set<Long> chosen = branchIds == null ? Set.of() : branchIds;
        if (!allBranches && chosen.isEmpty()) throw ApiException.rule("BRANCH_REQUIRED", "Choose at least one branch for this user.");
        if (!allBranches) {
            for (Long b : chosen) {
                if (!everyBranch()) Principals.requireBranch(b);
                db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", b));
                db.insert("user_branches", map("user_id", u.getId(), "branch_id", b));
            }
        } else if (!everyBranch()) {
            throw ApiException.forbidden("NOT_PERMITTED", "You cannot give access to branches you cannot see.");
        }
        u.setAllBranches(allBranches);
        u.setDefaultBranchId(allBranches ? null : chosen.iterator().next());
        users.save(u);
    }

    /** Stops the account of somebody who left or was suspended, and signs them out everywhere. The owner's account is never stopped this way. */
    @Transactional
    public void stopAccount(long id) {
        User u = require(id);
        if (u.isOwner() || "DISABLED".equals(u.getStatus())) return;
        u.setStatus("DISABLED");
        users.save(u);
        sessions.revokeAllForUser(TenantContext.require(), id, null, "USER_DISABLED");
        audit.record("USER_UPDATED", "USER", id, "Stopped the account of " + u.getFullName());
    }

    private User require(long id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User"));
    }

    @Transactional(readOnly = true)
    public List<Row> employees() {
        return db.list("""
                SELECT e.id, e.employee_no, e.full_name, e.job_title, e.phone, e.email, e.branch_id, b.name AS branch_name, e.user_id, u.email AS user_email, e.hired_on, e.status
                  FROM employees e LEFT JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id
                  LEFT JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id WHERE e.tenant_id = :tenantId ORDER BY e.status, e.full_name""");
    }

    @Transactional
    public long saveEmployee(Long id, EmployeeForm f) {
        Employee e = id == null ? new Employee() : employees.findById(id).orElseThrow(() -> ApiException.notFound("Employee"));
        if (id == null) e.setEmployeeNo(numbers.next(DocType.EMPLOYEE));
        e.setFullName(f.fullName().trim());
        e.setJobTitle(f.jobTitle());
        e.setPhone(f.phone());
        e.setEmail(f.email());
        e.setBranchId(f.branchId());
        e.setUserId(f.userId());
        e.setHiredOn(f.hiredOn());
        e.setStatus(f.status() == null ? "ACTIVE" : f.status());
        employees.save(e);
        audit.record("EMPLOYEE_SAVED", "EMPLOYEE", e.getId(), "Saved employee " + e.getFullName());
        return e.getId();
    }
}
