package com.inventrypro.platform;

import com.inventrypro.billing.BillingCycle;
import com.inventrypro.billing.PaystackGateway;
import com.inventrypro.billing.PaystackSettings;
import com.inventrypro.billing.PlanService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.audit.AuditService;
import com.inventrypro.security.PlatformRole;
import com.inventrypro.security.Principals;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.info.BuildProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.inventrypro.common.SqlRows.map;

/** The platform administration portal. Every action is recorded in the platform audit log. */
@RestController
@RequestMapping("/api/platform")
@RequiredArgsConstructor
@PlatformRole
public class PlatformAdminController {
    /** Settings an administrator may edit here. Secrets never live in platform_settings. */
    private static final Set<String> EDITABLE = Set.of("billing.grace_days", "billing.renewal_notice_days", "billing.reminder_days",
            "brand.support_email", "brand.support_phone", "email.sender_name", "registration.enabled");

    private final TenantAdminService tenants;
    private final PlanService plans;
    private final PlatformSettings settings;
    private final PaystackSettings paystack;
    private final PaystackGateway paystackGateway;
    private final PlatformAuthService admins;
    private final AuditService audit;
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectProvider<BuildProperties> build;

    public record Reason(@NotBlank @Size(max = 255) String reason) {}
    public record PlanAssignment(@NotNull Long planId, BillingCycle cycle, @NotBlank @Size(max = 255) String reason) {}
    public record SettingsForm(@NotNull Map<String, @NotNull @Size(max = 2000) String> values) {}
    public record TestRequest(@NotNull PaystackSettings.Mode mode) {}
    public record AdminForm(@NotBlank @Email String email, @NotBlank @Size(max = 120) String fullName,
                            @NotBlank @Pattern(regexp = "SUPER_ADMIN|BILLING|SUPPORT") String role, @NotBlank @Size(max = 200) String temporaryPassword) {}
    public record StatusForm(@NotBlank @Pattern(regexp = "ACTIVE|DISABLED") String status) {}
    record Id(long id) {}

    // ------------------------------------------------------------------ overview

    @GetMapping("/dashboard")
    Map<String, Object> dashboard() {
        return tenants.dashboard();
    }

    @GetMapping("/health")
    Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("database", jdbc.queryForObject("SELECT VERSION()", Map.of(), String.class));
        out.put("schemaVersion", jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1", Map.of(), String.class)
                .stream().findFirst().orElse(null));
        out.put("application", build.getIfAvailable() == null ? null : build.getIfAvailable().getVersion());
        out.put("email", jdbc.query("SELECT status, COUNT(*) AS count FROM email_outbox GROUP BY status", SqlRows.MAPPER));
        out.put("webhooksFailedLast7Days", jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_webhook_events WHERE status = 'FAILED' AND received_at >= LOCALTIMESTAMP - INTERVAL '7 days'", Map.of(), Long.class));
        out.put("paystack", Map.of("active", paystackGateway.configured(), "testMode", paystackGateway.testMode()));
        return out;
    }

    // ------------------------------------------------------------------ businesses

    @GetMapping("/tenants")
    PageResult tenantList(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String product,
                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return tenants.tenants(q, status, product, page, size);
    }

    @GetMapping("/tenants/{id}")
    Map<String, Object> tenant(@PathVariable long id) {
        return tenants.tenant(id);
    }

    @PostMapping("/tenants")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    @ResponseStatus(HttpStatus.CREATED)
    ProvisioningService.Provisioned create(@Valid @RequestBody ProvisioningService.Registration r) {
        if (r.administrator().password() != null) throw ApiException.badRequest("NO_PASSWORD", "Leave the password empty; the owner chooses one from the invitation email.");
        return tenants.create(r);
    }

    @PostMapping("/tenants/{id}/suspend")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    void suspend(@PathVariable long id, @Valid @RequestBody Reason r) {
        tenants.setStatus(id, true, r.reason());
    }

    @PostMapping("/tenants/{id}/reactivate")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    void reactivate(@PathVariable long id, @Valid @RequestBody Reason r) {
        tenants.setStatus(id, false, r.reason());
    }

    @PostMapping("/tenants/{id}/deactivate")
    @PlatformRole("SUPER_ADMIN")
    void deactivate(@PathVariable long id, @Valid @RequestBody Reason r) {
        tenants.setClosed(id, true, r.reason());
    }

    @PostMapping("/tenants/{id}/restore")
    @PlatformRole("SUPER_ADMIN")
    void restore(@PathVariable long id, @Valid @RequestBody Reason r) {
        tenants.setClosed(id, false, r.reason());
    }

    public record ManualPayment(@NotNull java.math.BigDecimal amount, @NotBlank @Size(max = 40) @Pattern(regexp = "[A-Za-z0-9 ./_-]+") String reference,
                                @NotBlank @Pattern(regexp = "BANK_TRANSFER|CHEQUE|CASH|POS") String channel, @Size(max = 200) String note) {}

    public record Extension(boolean trial, @NotNull java.time.LocalDate endsOn, @NotBlank @Size(min = 3, max = 200) String reason) {}

    /** A payment received outside Paystack, with its bank reference. */
    @PostMapping("/tenants/{id}/manual-payment")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    Row manualPayment(@PathVariable long id, @Valid @RequestBody ManualPayment p) {
        return tenants.manualPayment(id, p.amount(), p.reference(), p.channel(), p.note());
    }

    /** Extends the trial or the paid period. */
    @PostMapping("/tenants/{id}/extend")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    void extend(@PathVariable long id, @Valid @RequestBody Extension e) {
        tenants.extend(id, e.trial(), e.endsOn(), e.reason());
    }

    public record OwnerChange(boolean owner, @NotBlank @Size(max = 255) String reason) {}

    @GetMapping("/tenants/{id}/users")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    List<Row> tenantUsers(@PathVariable long id) {
        return tenants.people(id);
    }

    /** Makes a person a business owner, or removes that (a business always keeps one). Super administrators only. */
    @PostMapping("/tenants/{id}/users/{userId}/owner")
    @PlatformRole("SUPER_ADMIN")
    void setOwner(@PathVariable long id, @PathVariable long userId, @Valid @RequestBody OwnerChange c) {
        tenants.setOwner(id, userId, c.owner(), c.reason());
    }

    /** Puts a business on any active plan without payment, including a lifetime plan. */
    @PutMapping("/tenants/{id}/plan")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    void assignPlan(@PathVariable long id, @Valid @RequestBody PlanAssignment a) {
        tenants.assignPlan(id, a.planId(), a.cycle(), a.reason());
    }

    // ------------------------------------------------------------------ plans

    @GetMapping("/plans")
    List<Row> plans() {
        List<Row> list = plans.list(false);
        Map<Long, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT plan_id, COUNT(*) AS n FROM subscriptions GROUP BY plan_id", SqlRows.MAPPER).forEach(r -> counts.put(r.lng("planId"), r.lng("n")));
        list.forEach(p -> p.put("subscribers", counts.getOrDefault(p.lng("id"), 0L)));
        return list;
    }

    @PostMapping("/plans")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    Id createPlan(@Valid @RequestBody PlanService.PlanForm f) {
        return new Id(plans.save(null, f));
    }

    @PutMapping("/plans/{id}")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    Id updatePlan(@PathVariable long id, @Valid @RequestBody PlanService.PlanForm f) {
        return new Id(plans.save(id, f));
    }

    // ------------------------------------------------------------------ payments

    @GetMapping("/payments")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    PageResult payments(@RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String q,
                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return tenants.paymentList(status, q, page, size);
    }

    @GetMapping("/webhook-events")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    List<Row> webhookEvents() {
        return tenants.webhookEvents();
    }

    // ------------------------------------------------------------------ settings

    @GetMapping("/settings")
    List<Row> settings() {
        return settings.all().stream().filter(r -> EDITABLE.contains(r.str("settingKey"))).toList();
    }

    @PutMapping("/settings")
    @PlatformRole("SUPER_ADMIN")
    void saveSettings(@Valid @RequestBody SettingsForm f) {
        for (var e : f.values().entrySet()) {
            if (!EDITABLE.contains(e.getKey())) throw ApiException.badRequest("UNKNOWN_SETTING", "Unknown setting " + e.getKey() + ".");
            validate(e.getKey(), e.getValue().trim());
        }
        for (var e : f.values().entrySet()) settings.set(e.getKey(), e.getValue().trim(), Principals.require().adminId());
        audit.platform("SETTINGS_UPDATED", null, "SETTINGS", null, "Updated platform settings: " + String.join(", ", f.values().keySet()), Map.of("values", f.values()));
    }

    private static void validate(String key, String v) {
        boolean ok = switch (key) {
            case "billing.grace_days", "billing.renewal_notice_days" -> v.matches("\\d{1,2}");
            case "billing.reminder_days" -> v.matches("\\d{1,2}(,\\d{1,2})*");
            case "registration.enabled" -> v.equals("true") || v.equals("false");
            case "brand.support_email" -> v.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
            default -> v.length() <= 200;
        };
        if (!ok) throw ApiException.badRequest("INVALID_SETTING", "The value for " + key + " is not valid.");
    }

    /** Paystack keys. Super administrators only; secret keys are write-only. */
    @GetMapping("/settings/payments/paystack")
    @PlatformRole("SUPER_ADMIN")
    Map<String, Object> paystack() {
        return paystack.view();
    }

    @PutMapping("/settings/payments/paystack")
    @PlatformRole("SUPER_ADMIN")
    Map<String, Object> savePaystack(@Valid @RequestBody PaystackSettings.Form f) {
        var pending = paystack.prepare(f);
        // Ask Paystack before storing anything. A network failure does not block saving; an explicit rejection does.
        var check = pending.selectedSecret() == null ? null : paystackGateway.check(pending.selectedSecret());
        if (check != null && check.rejected()) {
            throw ApiException.badRequest("KEY_REJECTED", check.message() + " Nothing was saved.");
        }
        paystack.apply(pending, Principals.require().adminId());
        if (check != null) paystack.recordCheck(f.mode(), check.ok(), check.message());
        audit.platform("PAYMENT_SETTINGS_UPDATED", null, "PAYMENT_GATEWAY", PaystackSettings.PROVIDER,
                "Paystack " + (f.enabled() ? "switched on in " + f.mode().name().toLowerCase() + " mode" : "switched off")
                        + (blank(f.testSecretKey()) && blank(f.liveSecretKey()) ? "" : "; secret key replaced")
                        + (f.clearTestKeys() ? "; test keys removed" : "") + (f.clearLiveKeys() ? "; live keys removed" : ""), null);
        return paystack.view();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    @PostMapping("/settings/payments/paystack/test")
    @PlatformRole("SUPER_ADMIN")
    Map<String, Object> testPaystack(@Valid @RequestBody TestRequest r) {
        String key = paystack.secret(r.mode()).orElseThrow(() -> ApiException.badRequest("SECRET_KEY_REQUIRED",
                "Save a " + r.mode().name().toLowerCase() + " secret key first."));
        var c = paystackGateway.check(key);
        paystack.recordCheck(r.mode(), c.ok(), c.message());
        return Map.of("ok", c.ok(), "message", c.message());
    }

    // ------------------------------------------------------------------ administrators and audit

    @GetMapping("/admins")
    @PlatformRole("SUPER_ADMIN")
    List<Row> admins() {
        return admins.list();
    }

    @PostMapping("/admins")
    @PlatformRole("SUPER_ADMIN")
    Id createAdmin(@Valid @RequestBody AdminForm f) {
        return new Id(admins.create(f.email(), f.fullName(), f.role(), f.temporaryPassword()));
    }

    @PutMapping("/admins/{id}/status")
    @PlatformRole("SUPER_ADMIN")
    void adminStatus(@PathVariable long id, @Valid @RequestBody StatusForm f) {
        admins.setStatus(id, f.status());
    }

    @GetMapping("/audit-logs")
    PageResult auditLogs(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        int s = Math.min(Math.max(size, 1), 200);
        Map<String, Object> p = map("q", q.trim(), "like", "%" + q.trim() + "%", "limit", s, "offset", Math.max(page, 0) * s);
        String where = " FROM platform_audit_logs l LEFT JOIN tenants t ON t.id = l.tenant_id WHERE (:q = '' OR l.summary ILIKE :like OR l.action ILIKE :like OR t.name ILIKE :like)";
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, p, Long.class);
        return new PageResult(jdbc.query("SELECT l.id, l.actor_name, l.action, l.tenant_id, t.name AS tenant_name, l.entity_type, l.entity_id, l.summary, l.ip_address, l.created_at"
                + where + " ORDER BY l.id DESC LIMIT :limit OFFSET :offset", p, SqlRows.MAPPER), total, Math.max(page, 0), s);
    }
}
