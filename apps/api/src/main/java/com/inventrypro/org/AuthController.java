package com.inventrypro.org;

import com.inventrypro.billing.EntitlementService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.security.AllowInactiveSubscription;
import com.inventrypro.security.AuthCookies;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.JwtService;
import com.inventrypro.security.Principals;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.security.SessionService;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.TenantDb;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@AllowInactiveSubscription
public class AuthController {
    private final AuthService auth;
    private final SessionService sessions;
    private final AuthCookies cookies;
    private final JwtService jwt;
    private final TenantDb db;
    private final EntitlementService entitlements;
    private final com.inventrypro.branding.BrandingService branding;

    public record LoginRequest(@NotBlank @Email String email, @NotBlank @Size(max = 200) String password) {}
    public record TokenResponse(String accessToken, long expiresIn) {}
    record EmailRequest(@NotBlank @Email String email) {}
    record ResetRequest(@NotBlank String token, @NotBlank @Size(max = 200) String password) {}
    record ChangeRequest(@NotBlank String currentPassword, @NotBlank @Size(max = 200) String newPassword) {}
    record TokenRequest(@NotBlank String token) {}

    @PostMapping("/login")
    @PublicEndpoint
    TokenResponse login(@Valid @RequestBody LoginRequest r, HttpServletResponse res) {
        return respond(auth.login(r.email(), r.password()), res);
    }

    private TokenResponse respond(SessionService.Issued s, HttpServletResponse res) {
        if (s.refreshToken() != null) cookies.set(res, AuthCookies.USER, s.refreshToken());
        return new TokenResponse(s.accessToken(), s.expiresInSeconds());
    }

    @PostMapping("/refresh")
    @PublicEndpoint
    ResponseEntity<TokenResponse> refresh(HttpServletRequest req, HttpServletResponse res) {
        // No session cookie means nobody is signed in on this browser: a normal answer (204), not an error.
        String token = cookies.read(req, AuthCookies.USER).orElse(null);
        if (token == null) return ResponseEntity.noContent().build();
        try {
            return ResponseEntity.ok(respond(sessions.refresh(token, AuthPrincipal.Type.USER), res));
        } catch (ApiException e) {
            cookies.clear(res, AuthCookies.USER);
            throw e;
        }
    }

    @PostMapping("/logout")
    @PublicEndpoint
    void logout(HttpServletRequest req, HttpServletResponse res) {
        cookies.read(req, AuthCookies.USER).ifPresent(t -> {
            try {
                jwt.sessionId(sessions.refresh(t, AuthPrincipal.Type.USER).accessToken()).ifPresent(id -> sessions.revoke(id, "LOGOUT"));
            } catch (ApiException alreadyEnded) {
                // Nothing left to revoke.
            }
        });
        Principals.current().ifPresent(p -> sessions.revoke(p.sessionId(), "LOGOUT"));
        cookies.clear(res, AuthCookies.USER);
    }

    @PostMapping("/password/forgot")
    @PublicEndpoint
    void forgot(@Valid @RequestBody EmailRequest r) {
        auth.forgotPassword(r.email());
    }

    @PostMapping("/password/reset")
    @PublicEndpoint
    void reset(@Valid @RequestBody ResetRequest r) {
        auth.resetPassword(r.token(), r.password());
    }

    @PostMapping("/verify-email")
    @PublicEndpoint
    void verify(@Valid @RequestBody TokenRequest r) {
        auth.verifyEmail(r.token());
    }

    @PostMapping("/password/change")
    @TenantUser
    void change(@Valid @RequestBody ChangeRequest r) {
        auth.changePassword(r.currentPassword(), r.newPassword());
    }

    /** Everything the web client needs to render the workspace. Permissions here only shape the menu; the API enforces them. */
    @GetMapping("/me")
    @TenantUser
    Map<String, Object> me() {
        AuthPrincipal p = Principals.require();
        Map<String, Object> out = new LinkedHashMap<>();
        Row user = new Row().with("id", p.userId()).with("name", p.name()).with("email", p.email()).with("owner", p.owner())
                .with("type", p.type()).with("mustChangePassword", p.mustChangePassword()).with("allBranches", p.allBranches());
        if (p.userId() != null) {
            db.one("SELECT default_branch_id, email_verified_at FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", p.userId()))
                    .ifPresent(user::putAll);
        }
        out.put("user", user);
        out.put("product", p.product());
        out.put("demo", db.count("SELECT COUNT(*) FROM tenants WHERE id = :tenantId AND is_demo", Map.of()) > 0);
        out.put("branding", branding.current());
        if (p.hospital() && p.userId() != null) {
            out.put("employee", db.one("""
                    SELECT e.id, e.employee_no, e.full_name, e.department_id, d.name AS department_name FROM employees e
                      LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                     WHERE e.tenant_id = :tenantId AND e.user_id = :u AND e.status <> 'LEFT' ORDER BY e.id LIMIT 1""", map("u", p.userId())).orElse(null));
        }
        out.put("permissions", p.permissions());
        out.put("tenantStatus", p.tenantStatus());
        out.put("organisation", db.one("""
                SELECT name, business_type, industry, country, currency, timezone, vat_registered, prices_include_tax, requisitions_enabled,
                       max_discount_percent, logo_file_id, default_credit_days, invoice_terms, receipt_footer, bank_details, address_line, city,
                       state, phone, email, tax_identification_number, vat_registration_number FROM organisations WHERE tenant_id = :tenantId""", Map.of()).orElse(null));
        out.put("branches", db.list("""
                SELECT b.id, b.code, b.name, b.status, b.is_head_office AS head_office FROM branches b
                 WHERE b.tenant_id = :tenantId AND b.status <> 'INACTIVE' AND (:all OR b.id IN (:ids)) ORDER BY b.is_head_office DESC, b.name""",
                map("all", p.allBranches(), "ids", p.branchIds().isEmpty() ? List.of(0L) : p.branchIds())));
        out.put("warehouses", db.list("""
                SELECT w.id, w.branch_id, w.code, w.name, w.is_default AS default_warehouse FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' AND b.status = 'ACTIVE' AND w.kind = 'SHOP' AND (:all OR w.branch_id IN (:ids))
                 ORDER BY w.is_default DESC, w.name""",
                map("all", p.allBranches(), "ids", p.branchIds().isEmpty() ? List.of(0L) : p.branchIds())));
        // Shops sell; warehouses hold stock for them. Everyone may ask the warehouse for stock; only the owner sees it.
        List<com.inventrypro.common.Row> storage = db.list("""
                SELECT w.id, w.branch_id, w.code, w.name FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' AND b.status = 'ACTIVE' AND w.kind = 'WAREHOUSE' ORDER BY w.name""");
        out.put("hasWarehouse", !storage.isEmpty());
        if (p.owner()) out.put("storageWarehouses", storage);
        out.put("subscription", db.one("""
                SELECT s.status, s.billing_cycle, s.trial_ends_at, s.current_period_end, s.grace_ends_at, s.cancel_at_period_end, p.code AS plan_code, p.name AS plan_name
                  FROM subscriptions s JOIN subscription_plans p ON p.id = s.plan_id WHERE s.tenant_id = :tenantId""", Map.of()).orElse(null));
        out.put("entitlements", entitlements.summary());
        out.put("announcements", db.list("""
                SELECT id, title, body, severity FROM platform_announcements
                 WHERE (tenant_id IS NULL OR tenant_id = :tenantId) AND starts_at <= LOCALTIMESTAMP AND (ends_at IS NULL OR ends_at > LOCALTIMESTAMP)
                 ORDER BY id DESC LIMIT 5"""));
        return out;
    }

    @GetMapping("/sessions")
    @TenantUser
    List<Row> sessions() {
        AuthPrincipal p = Principals.require();
        return db.list("""
                SELECT id, ip_address, user_agent, created_at, last_used_at, id = :cur AS current_session FROM auth_sessions
                 WHERE tenant_id = :tenantId AND user_id = :u AND revoked_at IS NULL AND expires_at > LOCALTIMESTAMP ORDER BY last_used_at DESC""",
                map("cur", p.sessionId(), "u", p.userId()));
    }

    @DeleteMapping("/sessions/{id}")
    @TenantUser
    void endSession(@PathVariable String id) {
        db.require("Session", "SELECT id FROM auth_sessions WHERE tenant_id = :tenantId AND user_id = :u AND id = :id",
                map("u", Principals.require().userId(), "id", id));
        sessions.revoke(id, "USER_ENDED");
    }
}
