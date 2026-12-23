package com.inventrypro.billing;

import jakarta.validation.constraints.DecimalMax;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** The plan catalogue. Platform-level data, editable only by platform administrators. */
@Service
@RequiredArgsConstructor
public class PlanService {
    private static final String COLUMNS = "id, code, name, description, billing_type, monthly_price, annual_price, currency, trial_days, is_public, status, sort_order, product, discount_percent, intro_percent";
    private final NamedParameterJdbcTemplate jdbc;
    private final AuditService audit;

    public record PlanForm(
            @NotBlank @Pattern(regexp = "[A-Z0-9_]{2,40}", message = "Use capital letters, digits and underscores") String code,
            @NotBlank @Size(max = 80) String name, @Size(max = 500) String description,
            @Pattern(regexp = "RECURRING|LIFETIME") String billingType,
            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal monthlyPrice,
            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal annualPrice,
            @Min(0) @Max(365) int trialDays, boolean isPublic, @Pattern(regexp = "ACTIVE|ARCHIVED") String status, int sortOrder,
            @NotNull Map<Limit, @NotNull @Min(-1) Long> limits, @NotNull Map<Feature, @NotNull Boolean> features,
            Product product, @DecimalMin("0") @DecimalMax("100") BigDecimal discountPercent, @DecimalMin("0") @DecimalMax("100") BigDecimal introPercent) {}

    public List<Row> list(boolean publicOnly) {
        List<Row> plans = jdbc.query("SELECT " + COLUMNS + " FROM subscription_plans"
                + (publicOnly ? " WHERE is_public AND status = 'ACTIVE'" : "") + " ORDER BY sort_order, id", SqlRows.MAPPER);
        plans.forEach(this::attachEntitlements);
        return plans;
    }

    public Row require(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM subscription_plans WHERE id = :id", Map.of("id", id), SqlRows.MAPPER)
                .stream().findFirst().map(this::attachEntitlements).orElseThrow(() -> ApiException.notFound("Plan"));
    }

    /** The plans a visitor to one product's website can choose from. */
    public List<Row> listPublic(Product product) {
        return list(true).stream().filter(p -> product.name().equals(p.str("product"))).toList();
    }

    /** A plan a tenant may choose or pay for by itself. Lifetime plans are never sold; administrators grant them. */
    public Row requireSellable(long id, Product product) {
        Row p = require(id);
        requireProduct(p, product);
        if (!"ACTIVE".equals(p.str("status")) || !p.bool("isPublic") || isLifetime(p)) throw ApiException.rule("PLAN_UNAVAILABLE", "That plan is no longer offered.");
        return p;
    }

    /** A subscription to one product never gives access to the other, so a plan only fits tenants of its own product. */
    public static void requireProduct(Row plan, Product product) {
        if (!product.name().equals(plan.str("product"))) {
            throw ApiException.rule("WRONG_PRODUCT", plan.str("name") + " is a " + Product.valueOf(plan.str("product")).label + " plan. Choose a " + product.label + " plan.");
        }
    }

    /** Any active plan, public or not, for use by platform administrators. */
    public Row requireAssignable(long id) {
        Row p = require(id);
        if (!"ACTIVE".equals(p.str("status"))) throw ApiException.rule("PLAN_UNAVAILABLE", "That plan is archived.");
        return p;
    }

    public static boolean isLifetime(Row plan) {
        return "LIFETIME".equals(plan.str("billingType"));
    }

    private Row attachEntitlements(Row plan) {
        Map<String, Object> limits = new LinkedHashMap<>();
        Map<String, Object> features = new LinkedHashMap<>();
        for (Limit l : Limit.values()) limits.put(l.name(), l.whenUnset);
        Product product = Product.valueOf(plan.str("product"));
        for (Feature f : Feature.values()) if (f.in(product)) features.put(f.name(), false);
        jdbc.query("SELECT entitlement_key, enabled, limit_value FROM plan_entitlements WHERE plan_id = :id", Map.of("id", plan.lng("id")), SqlRows.MAPPER)
                .forEach(e -> {
                    if (e.get("limitValue") != null) limits.put(e.str("entitlementKey"), e.lng("limitValue"));
                    else features.put(e.str("entitlementKey"), e.bool("enabled"));
                });
        return plan.with("limits", limits).with("features", features);
    }

    public static BigDecimal price(Row plan, BillingCycle cycle) {
        if (isLifetime(plan) || cycle == BillingCycle.LIFETIME) return com.inventrypro.common.Money.ZERO;
        BigDecimal list = plan.dec(cycle == BillingCycle.ANNUAL ? "annualPrice" : "monthlyPrice");
        BigDecimal off = plan.dec("discountPercent");
        return off.signum() == 0 ? list : list.subtract(com.inventrypro.common.Money.percent(list, off));
    }

    /** What an introductory offer takes off a tenant's first payment. */
    public static BigDecimal introCredit(Row plan, BigDecimal price) {
        return plan.dec("introPercent").signum() == 0 ? com.inventrypro.common.Money.ZERO : com.inventrypro.common.Money.percent(price, plan.dec("introPercent"));
    }

    /**
     * A lifetime plan is free by definition: prices and trial are forced to zero and it is never listed publicly, so no
     * business can select it at registration or checkout. Its feature and limit allowances are edited like any other plan.
     */
    @Transactional
    public long save(Long id, PlanForm f) {
        String type = f.billingType() == null ? "RECURRING" : f.billingType();
        boolean lifetime = "LIFETIME".equals(type);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM subscription_plans WHERE code = :c AND id <> :id", map("c", f.code(), "id", id == null ? 0 : id), Long.class) > 0) {
            throw ApiException.conflict("PLAN_CODE_TAKEN", "Another plan already uses the code " + f.code() + ".");
        }
        if (id != null && !type.equals(require(id).str("billingType"))
                && jdbc.queryForObject("SELECT COUNT(*) FROM subscriptions WHERE plan_id = :id OR pending_plan_id = :id", Map.of("id", id), Long.class) > 0) {
            throw ApiException.rule("PLAN_IN_USE", "Businesses are on this plan, so it cannot switch between lifetime and recurring. Create a new plan instead.");
        }
        // The product is chosen when a plan is created and never changes, because tenants of that product are on it.
        Product product = id != null ? Product.valueOf(require(id).str("product")) : f.product() == null ? Product.BUSINESS : f.product();
        f.features().keySet().stream().filter(x -> !x.in(product)).findFirst().ifPresent(x -> {
            throw ApiException.rule("WRONG_PRODUCT", x.label + " is not part of " + product.label + ".");
        });
        BigDecimal zero = com.inventrypro.common.Money.ZERO;
        Map<String, Object> p = map("code", f.code(), "name", f.name(), "d", f.description(), "bt", type,
                "m", lifetime ? zero : f.monthlyPrice(), "a", lifetime ? zero : f.annualPrice(), "t", lifetime ? 0 : f.trialDays(),
                "pub", !lifetime && f.isPublic(), "s", f.status() == null ? "ACTIVE" : f.status(), "o", f.sortOrder(), "now", Clock.now(), "id", id,
                "product", product, "disc", lifetime || f.discountPercent() == null ? zero : f.discountPercent(), "intro", lifetime || f.introPercent() == null ? zero : f.introPercent());
        if (id == null) {
            jdbc.update("""
                    INSERT INTO subscription_plans (code, name, description, billing_type, monthly_price, annual_price, trial_days, is_public, status, sort_order, product, discount_percent, intro_percent, created_at, updated_at)
                    VALUES (:code, :name, :d, :bt, :m, :a, :t, :pub, :s, :o, :product, :disc, :intro, :now, :now)""", SqlRows.bind(p));
            id = jdbc.queryForObject("SELECT id FROM subscription_plans WHERE code = :code", p, Long.class);
        } else {
            jdbc.update("""
                    UPDATE subscription_plans SET code = :code, name = :name, description = :d, billing_type = :bt, monthly_price = :m, annual_price = :a,
                           trial_days = :t, is_public = :pub, status = :s, sort_order = :o, discount_percent = :disc, intro_percent = :intro, updated_at = :now WHERE id = :id""", SqlRows.bind(p));
        }
        for (var e : f.limits().entrySet()) entitle(id, e.getKey().name(), true, e.getValue());
        for (var e : f.features().entrySet()) entitle(id, e.getKey().name(), e.getValue(), null);
        audit.platform("PLAN_SAVED", null, "PLAN", id, "Saved plan " + f.name(), Map.of("plan", f));
        return id;
    }

    private void entitle(long plan, String key, boolean enabled, Long limit) {
        jdbc.update("""
                INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value) VALUES (:p, :k, :e, :l)
                ON CONFLICT (plan_id, entitlement_key) DO UPDATE SET enabled = :e, limit_value = :l""", map("p", plan, "k", key, "e", enabled, "l", limit));
    }
}
