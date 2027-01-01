package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.BillingCycle;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Feature;
import com.inventrypro.billing.Product;
import com.inventrypro.branding.BrandingService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.AttendanceService;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.org.RoleTemplate;
import com.inventrypro.org.UserService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** What InventryPro's administrators do for hospitals: set them up, edit their details, switch modules and add administrators. */
@Service
@RequiredArgsConstructor
public class HospitalAdminService {
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TenantDb db;
    private final ProvisioningService provisioning;
    private final TenantAdminService tenants;
    private final ActingFor acting;
    private final UserService users;
    private final com.inventrypro.hospital.StaffService staffAccounts;
    private final StaffService staff;
    private final AttendanceService attendance;
    private final BrandingService branding;
    private final EntitlementService entitlements;
    private final AuditService audit;

    private static final String PHONE = "[+0-9 ()-]{7,40}";

    public record Details(@NotBlank @Size(max = 160) String name, @Size(max = 60) String registrationNumber,
                          @Pattern(regexp = "GENERAL|SPECIALIST|TEACHING|CLINIC|MATERNITY|DIAGNOSTIC|PRIMARY_CARE|OTHER") String hospitalType, @Size(max = 120) String contactPerson,
                          @NotBlank @Pattern(regexp = PHONE, message = "Enter a valid phone number") String phone, @NotBlank @Email @Size(max = 190) String email, @NotBlank @Size(max = 255) String addressLine,
                          @Size(max = 80) String city, @Size(max = 80) String state, @NotBlank @Pattern(regexp = "[A-Z]{2}") String country,
                          @Size(max = 200) @Pattern(regexp = "|https?://\\S+", message = "Start with http:// or https://") String website, @NotBlank @Size(max = 60) String timezone) {}

    public record Person(@NotBlank @Size(max = 120) String fullName, @NotBlank @Email @Size(max = 190) String email, @Size(max = 40) String phone) {}

    public record Department(@NotBlank @Pattern(regexp = "[A-Za-z0-9-]{2,20}", message = "Use 2 to 20 letters, digits or hyphens") String code, @NotBlank @Size(max = 120) String name) {}

    public record Location(@NotBlank @Size(max = 120) String name, @Size(max = 120) String building, @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
                           @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude, @Min(10) @Max(5000) int radiusM) {}

    /** {@code start}: PLAN follows the plan (its trial, or waiting for payment); TRIAL and ACTIVE run to {@code endsOn}. */
    public record NewHospital(@NotNull @Valid Details hospital, @NotNull @Valid Person owner, @NotNull Long planId, @NotNull BillingCycle billingCycle, @NotBlank @Pattern(regexp = "PLAN|TRIAL|ACTIVE") String start,
                              LocalDate endsOn, @Size(max = 200) String startReason, @Valid BrandingService.BrandingForm branding, @Size(max = 40) List<@Valid Department> departments,
                              @Size(max = 20) List<@Valid Location> locations, @Valid Person administrator, Map<String, Boolean> modules) {}

    public record NewUser(@NotBlank @Size(max = 120) String fullName, @NotBlank @Email @Size(max = 190) String email, @Size(max = 40) String phone, boolean owner, @NotBlank @Size(max = 255) String reason) {}

    private static void zone(String z) {
        try {
            ZoneId.of(z);
        } catch (DateTimeException e) {
            throw ApiException.badRequest("TIMEZONE", "Choose a time zone from the list.");
        }
    }

    public ProvisioningService.Provisioned create(NewHospital f) {
        Details h = f.hospital();
        zone(h.timezone());
        tenants.requireMayGrant(f.planId());
        if (!"PLAN".equals(f.start()) && jdbc.queryForObject("SELECT COUNT(*) FROM subscription_plans WHERE id = :id AND billing_type = 'LIFETIME'", map("id", f.planId()), Long.class) > 0) {
            throw ApiException.badRequest("LIFETIME", "A lifetime plan has no trial and no last day.");
        }
        if (!"PLAN".equals(f.start())) {
            if (f.endsOn() == null || !f.endsOn().isAfter(LocalDate.now(ZoneId.of(h.timezone())))) throw ApiException.badRequest("ENDS_ON", "Choose the day the " + ("TRIAL".equals(f.start()) ? "trial" : "subscription") + " ends.");
            if (f.startReason() == null || f.startReason().trim().length() < 3) throw ApiException.badRequest("REASON", "Say why the " + ("TRIAL".equals(f.start()) ? "trial" : "subscription") + " is set by hand.");
        }
        var registration = new ProvisioningService.Registration(new ProvisioningService.Business(h.name(), "OTHER", "HEALTHCARE", h.email(), h.phone(), h.addressLine(), h.city(), h.state(), h.country(), "NGN",
                h.registrationNumber(), null, false, null, null), new ProvisioningService.Administrator(f.owner().fullName(), f.owner().email(), f.owner().phone(), null),
                new ProvisioningService.FirstBranch("Main Hospital", h.addressLine(), h.city(), h.state()), f.planId(), f.billingCycle(), true);
        var p = provisioning.provision(registration, "PLATFORM", true, Product.HOSPITAL, done -> {
            profile(h);
            if (f.modules() != null) modules(f.modules(), "Chosen when the hospital was set up");
            acting.support(done.tenantId(), Set.of("org.manage", "hospital.staff.manage", "hospital.attendance.manage"), () -> {
                if (f.branding() != null) branding.save(f.branding());
                if (f.departments() != null) f.departments().forEach(d -> staff.saveDepartment(null, new StaffService.DepartmentForm(d.code(), d.name(), null, "ACTIVE")));
                Long branch = db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId AND is_head_office", map()).lng("id");
                if (f.locations() != null) f.locations().forEach(l -> attendance.saveLocation(null, new AttendanceService.LocationForm(branch, l.name(), l.building(), l.latitude(), l.longitude(), l.radiusM(), "ACTIVE")));
                return null;
            });
        });
        audit.platform("TENANT_CREATED", p.tenantId(), "TENANT", p.tenantId(), "Created hospital " + h.name() + "; owner invited at " + f.owner().email(), null);
        if (!"PLAN".equals(f.start())) tenants.extend(p.tenantId(), "TRIAL".equals(f.start()), f.endsOn(), f.startReason());
        if (f.administrator() != null) addUser(p.tenantId(), new NewUser(f.administrator().fullName(), f.administrator().email(), f.administrator().phone(), false, "Named when the hospital was set up"));
        return p;
    }

    private void profile(Details h) {
        db.update("UPDATE organisations SET timezone = :z, updated_at = :now WHERE tenant_id = :tenantId", map("z", h.timezone(), "now", Clock.now()));
        db.update("UPDATE hospital_profiles SET hospital_type = :t, contact_person = :c, website = :w, updated_at = :now WHERE tenant_id = :tenantId",
                map("t", h.hospitalType() == null ? "GENERAL" : h.hospitalType(), "c", h.contactPerson(), "w", h.website() == null || h.website().isBlank() ? null : h.website(), "now", Clock.now()));
    }

    private Row tenant(long id) {
        return jdbc.query("SELECT id, name, product, is_demo, status FROM tenants WHERE id = :id", Map.of("id", id), SqlRows.MAPPER).stream().findFirst().orElseThrow(() -> ApiException.notFound("Organisation"));
    }

    /** Works for either product; the hospital's own fields are kept only for a hospital. */
    public void edit(long id, Details h) {
        Row t = tenant(id);
        zone(h.timezone());
        tx.executeWithoutResult(s -> TenantContext.runAs(id, () -> {
            jdbc.update("UPDATE tenants SET name = :n, updated_at = :now WHERE id = :id", SqlRows.bind(map("n", h.name().trim(), "now", Clock.now(), "id", id)));
            db.update("""
                    UPDATE organisations SET name = :n, registration_number = :r, phone = :p, email = :e, address_line = :a, city = :c, state = :s, country = :co, timezone = :z, updated_at = :now
                     WHERE tenant_id = :tenantId""", map("n", h.name().trim(), "r", h.registrationNumber(), "p", h.phone(), "e", h.email().trim().toLowerCase(), "a", h.addressLine(), "c", h.city(), "s", h.state(), "co", h.country(),
                    "z", h.timezone(), "now", Clock.now()));
            if ("HOSPITAL".equals(t.str("product"))) profile(h);
            audit.record("ORGANISATION_UPDATED", "ORGANISATION", id, "InventryPro updated the organisation's details");
        }));
        audit.platform("TENANT_UPDATED", id, "TENANT", id, "Updated the details of " + h.name(), map("details", h));
    }

    public Map<String, Object> view(long id) {
        Row t = tenant(id);
        boolean hospital = "HOSPITAL".equals(t.str("product"));
        Product product = Product.valueOf(t.str("product"));
        return TenantContext.callAs(id, () -> {
            Map<String, Object> out = map("tenant", t, "timezone", db.require("Organisation", "SELECT timezone FROM organisations WHERE tenant_id = :tenantId", map()).str("timezone"), "branding", branding.current(),
                    "entitlements", entitlements.summary(), "modules", Arrays.stream(Feature.values()).filter(f -> f.in(product)).map(f -> {
                        Row o = db.one("SELECT enabled, reason, updated_at FROM tenant_modules WHERE tenant_id = :tenantId AND module_key = :k", map("k", f)).orElse(null);
                        return map("key", f.name(), "label", f.label, "enabled", entitlements.has(f), "override", o == null ? null : o.bool("enabled"), "reason", o == null ? null : o.str("reason"));
                    }).toList());
            if (hospital) {
                out.put("profile", db.require("Hospital", "SELECT hospital_type, contact_person, website FROM hospital_profiles WHERE tenant_id = :tenantId", map()));
                out.put("counts", db.require("Counts", """
                        SELECT (SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId AND status = 'ACTIVE') AS staff, (SELECT COUNT(*) FROM departments WHERE tenant_id = :tenantId) AS departments,
                               (SELECT COUNT(*) FROM attendance_locations WHERE tenant_id = :tenantId AND status = 'ACTIVE') AS locations, (SELECT COUNT(*) FROM attendance_records WHERE tenant_id = :tenantId AND created_at >= :since) AS clock_ins,
                               (SELECT COUNT(*) FROM patients WHERE tenant_id = :tenantId) AS patients, (SELECT COUNT(*) FROM dispensings WHERE tenant_id = :tenantId AND created_at >= :since) AS dispensings,
                               (SELECT COUNT(*) FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL) AS items, (SELECT COUNT(*) FROM purchase_requisitions WHERE tenant_id = :tenantId AND created_at >= :since) AS requisitions,
                               (SELECT COUNT(*) FROM approval_workflows WHERE tenant_id = :tenantId AND status = 'ACTIVE') AS workflows, (SELECT COUNT(*) FROM approval_requests WHERE tenant_id = :tenantId AND status IN ('PENDING','INFO_REQUESTED')) AS approvals_waiting""",
                        map("since", Clock.now().minus(java.time.Duration.ofDays(30)))));
            }
            return out;
        });
    }

    /** Null takes the plan's own setting again. */
    public void setModules(long id, Map<String, Boolean> modules, String reason) {
        Product product = Product.valueOf(tenant(id).str("product"));
        for (String k : modules.keySet()) if (Arrays.stream(Feature.values()).noneMatch(f -> f.name().equals(k) && f.in(product))) throw ApiException.badRequest("MODULE", "Unknown module " + k + ".");
        tx.executeWithoutResult(s -> TenantContext.runAs(id, () -> {
            modules(modules, reason);
            audit.record("MODULES_CHANGED", "SUBSCRIPTION", id, "InventryPro changed the modules of this account: " + reason, null, map("modules", modules));
        }));
        audit.platform("MODULES_CHANGED", id, "TENANT", id, "Changed the modules of account " + id + ": " + reason, map("modules", modules));
    }

    private void modules(Map<String, Boolean> modules, String reason) {
        for (var e : modules.entrySet()) {
            Feature f = Arrays.stream(Feature.values()).filter(x -> x.name().equals(e.getKey())).findFirst().orElseThrow(() -> ApiException.badRequest("MODULE", "Unknown module " + e.getKey() + "."));
            db.update("DELETE FROM tenant_modules WHERE tenant_id = :tenantId AND module_key = :k", map("k", f));
            if (e.getValue() != null) db.insert("tenant_modules", map("module_key", f, "enabled", e.getValue(), "reason", reason, "updated_by", Principals.require().adminId(), "updated_at", Clock.now()));
        }
    }

    /** Invites an administrator, or an owner. They choose their own password from the emailed link. */
    public long addUser(long id, NewUser f) {
        Row t = tenant(id);
        String code = ("HOSPITAL".equals(t.str("product")) ? RoleTemplate.HOSPITAL_ADMINISTRATOR : RoleTemplate.BUSINESS_ADMINISTRATOR).name();
        Long role = TenantContext.callAs(id, () -> db.require("Role", "SELECT id FROM roles WHERE tenant_id = :tenantId AND code = :c", map("c", code)).lng("id"));
        // Support acts with everything the role holds, so the usual rule against handing out more than one has still applies.
        Set<String> rights = TenantContext.callAs(id, () -> db.list("SELECT permission_code FROM role_permissions WHERE tenant_id = :tenantId AND role_id = :r", map("r", role)).stream().map(r -> r.str("permissionCode")).collect(java.util.stream.Collectors.toSet()));
        long user = acting.support(id, rights, () -> users.create(new UserService.NewUser(f.fullName(), f.email(), f.phone(), Set.of(role), true, null, null)));
        audit.platform("TENANT_USER_ADDED", id, "USER", user, "Invited " + f.fullName() + " (" + f.email() + ") as " + (f.owner() ? "an owner" : "an administrator") + " of " + t.str("name") + ": " + f.reason(), null);
        if (f.owner()) tenants.setOwner(id, user, true, f.reason());
        return user;
    }

    public record StaffAccount(@jakarta.validation.Valid @jakarta.validation.constraints.NotNull com.inventrypro.hospital.StaffService.NewAccount account, @NotBlank @Size(min = 3, max = 255) String reason) {}

    public record AccessForm(@jakarta.validation.Valid @jakarta.validation.constraints.NotNull UserService.EditUser access, @NotBlank @Size(min = 3, max = 255) String reason) {}

    /** What InventryPro chooses from when it adds or edits somebody at a hospital: names only. */
    public Map<String, Object> accessOptions(long id) {
        tenant(id);
        return TenantContext.callAs(id, () -> map(
                "roles", db.list("SELECT id, code, name, description FROM roles WHERE tenant_id = :tenantId AND code <> 'BUSINESS_OWNER' ORDER BY is_system DESC, name", map()),
                "branches", db.list("SELECT id, name, is_head_office AS head_office FROM branches WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY is_head_office DESC, name", map()),
                "departments", db.list("SELECT id, name FROM departments WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name", map()),
                "members", db.list("SELECT u.id, u.full_name, u.phone, u.status, u.all_branches, ARRAY(SELECT role_id FROM user_roles r WHERE r.tenant_id = u.tenant_id AND r.user_id = u.id)::text AS role_ids, ARRAY(SELECT branch_id FROM user_branches b WHERE b.tenant_id = u.tenant_id AND b.user_id = u.id)::text AS branch_ids FROM users u WHERE u.tenant_id = :tenantId AND NOT u.is_owner", map())));
    }

    /** Support holds whatever the chosen roles hold, so that giving them out is not refused; nothing else is done with it. */
    private Set<String> rights(long id, Set<Long> roles) {
        Set<String> out = new java.util.HashSet<>(Set.of("users.manage", "hospital.staff.manage"));
        if (roles != null && !roles.isEmpty()) out.addAll(TenantContext.callAs(id, () -> db.list("SELECT DISTINCT permission_code FROM role_permissions WHERE tenant_id = :tenantId AND role_id IN (:r)", map("r", roles)).stream().map(r -> r.str("permissionCode")).toList()));
        return out;
    }

    private Row hospital(long id) {
        Row t = tenant(id);
        if (!"HOSPITAL".equals(t.str("product"))) throw ApiException.badRequest("NOT_A_HOSPITAL", "This is for hospitals.");
        return t;
    }

    /** A member of staff at any hospital, with any role and branch, invited by email or given a temporary password. */
    public long addStaff(long id, StaffAccount f) {
        Row t = hospital(id);
        long user = acting.support(id, rights(id, f.account().roleIds()), () -> staffAccounts.account(f.account()));
        audit.platform("TENANT_USER_ADDED", id, "USER", user, "Added " + f.account().fullName() + " (" + f.account().email() + ") to the staff of " + t.str("name") + ": " + f.reason(), null);
        return user;
    }

    public void editStaff(long id, long user, AccessForm f) {
        Row t = hospital(id);
        acting.support(id, rights(id, f.access().roleIds()), () -> {
            users.update(user, f.access());
            return null;
        });
        audit.platform("TENANT_USER_UPDATED", id, "USER", user, "Changed the access of " + f.access().fullName() + " at " + t.str("name") + ": " + f.reason(), null);
    }

    /** With a password: a temporary one they must replace. Without: a link to their own email. The password is never logged. */
    public void resetPassword(long id, long user, String password, String reason) {
        Row t = tenant(id);
        boolean link = password == null || password.isBlank();
        acting.support(id, Set.of("users.manage"), () -> {
            if (link) users.sendPasswordLink(user);
            else users.setTemporaryPassword(user, password);
            return null;
        });
        audit.platform("TENANT_PASSWORD_RESET", id, "USER", user, (link ? "Sent a link to choose a new password" : "Set a temporary password") + " for user " + user + " of " + t.str("name") + ": " + reason, null);
    }

    public void resendInvite(long id, long user) {
        tenant(id);
        acting.support(id, Set.of("users.manage"), () -> {
            users.resendInvite(user);
            return null;
        });
        audit.platform("TENANT_INVITE_RESENT", id, "USER", user, "Sent the invitation again to user " + user + " of account " + id, null);
    }

    /** Stops or restores one person's access. An owner must first be replaced. */
    public void setUserStatus(long id, long user, boolean active, String reason) {
        tenant(id);
        tx.executeWithoutResult(s -> TenantContext.runAs(id, () -> {
            Row u = db.require("User", "SELECT full_name, is_owner, status, password_hash IS NOT NULL AS joined FROM users WHERE tenant_id = :tenantId AND id = :u FOR UPDATE", map("u", user));
            if (!active && u.bool("isOwner")) throw ApiException.rule("OWNER_ACCOUNT", "Name another owner before stopping this owner's access.");
            if (active == !"DISABLED".equals(u.str("status"))) throw ApiException.conflict("STATUS_UNCHANGED", u.str("fullName") + " already has that status.");
            if (active) entitlements.requireCapacity(com.inventrypro.billing.Limit.MAX_USERS);
            db.update("UPDATE users SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :u", map("s", !active ? "DISABLED" : u.bool("joined") ? "ACTIVE" : "INVITED", "now", Clock.now(), "u", user));
            if (!active) db.update("UPDATE auth_sessions SET revoked_at = :now, revoked_reason = 'USER_DISABLED' WHERE tenant_id = :tenantId AND user_id = :u AND revoked_at IS NULL", map("now", Clock.now(), "u", user));
            String what = (active ? "Restored" : "Stopped") + " the access of " + u.str("fullName") + ": " + reason;
            audit.record("USER_UPDATED", "USER", user, "InventryPro: " + what);
            audit.platform("TENANT_USER_STATUS", id, "USER", user, what, null);
        }));
    }

    /** People across every organisation. */
    public PageResult people(String q, String product, boolean ownersOnly, int page, int size) {
        int s = Math.min(Math.max(size, 1), 100);
        Map<String, Object> p = map("q", q.trim(), "like", "%" + q.trim() + "%", "product", product, "owners", ownersOnly, "limit", s, "offset", Math.max(page, 0) * s);
        String where = """
                 \nFROM users u JOIN tenants t ON t.id = u.tenant_id WHERE (:q = '' OR u.full_name ILIKE :like OR u.email ILIKE :like OR t.name ILIKE :like)
                  AND (:product = '' OR t.product = :product) AND (NOT :owners OR u.is_owner)""";
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + where, SqlRows.bind(p), Long.class);
        return new PageResult(jdbc.query("""
                SELECT u.id, u.full_name, u.email, u.phone, u.status, u.is_owner AS owner, u.last_login_at, t.id AS tenant_id, t.name AS tenant_name, t.product, t.status AS tenant_status, t.is_demo,
                       (SELECT string_agg(r.name, ', ' ORDER BY r.name) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id) AS roles\n""" + where
                + " ORDER BY u.full_name, u.id LIMIT :limit OFFSET :offset", SqlRows.bind(p), SqlRows.MAPPER), total == null ? 0 : total, Math.max(page, 0), s);
    }
}
