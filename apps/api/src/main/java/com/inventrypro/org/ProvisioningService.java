package com.inventrypro.org;

import com.inventrypro.billing.Product;
import com.inventrypro.accounting.ChartOfAccountsTemplate;
import com.inventrypro.audit.AuditService;
import com.inventrypro.banking.MoneyAccountService;
import com.inventrypro.billing.BillingCycle;
import com.inventrypro.billing.PlanService;
import com.inventrypro.billing.SubscriptionService;
import com.inventrypro.catalog.CatalogDefaults;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.tax.TaxDefaults;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Creates a complete, ready-to-trade workspace in one transaction. Used by self-service registration and by platform staff. */
@Service
@RequiredArgsConstructor
public class ProvisioningService {
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OrganisationRepository organisations;
    private final BranchRepository branches;
    private final WarehouseRepository warehouses;
    private final UserRepository users;
    private final RoleService roles;
    private final ChartOfAccountsTemplate chart;
    private final TaxDefaults taxDefaults;
    private final CatalogDefaults catalogDefaults;
    private final MoneyAccountService moneyAccounts;
    private final PlanService plans;
    private final SubscriptionService subscriptions;
    private final AuthService auth;
    private final PasswordEncoder encoder;
    private final EmailOutbox outbox;
    private final AuditService audit;
    private final TenantDb db;
    private final EntityManager em;
    private final java.util.List<ProductSetup> productSetups;

    public record Business(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Pattern(regexp = "SOLE_PROPRIETORSHIP|PARTNERSHIP|LIMITED_COMPANY|COOPERATIVE|NGO|OTHER") String businessType,
            @Size(max = 80) String industry,
            @NotBlank @Email @Size(max = 190) String email,
            @NotBlank @Pattern(regexp = "[+0-9 ()-]{7,40}", message = "Enter a valid phone number") String phone,
            @NotBlank @Size(max = 255) String addressLine, @Size(max = 80) String city, @Size(max = 80) String state,
            @NotBlank @Pattern(regexp = "[A-Z]{2}") String country, @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
            @Size(max = 60) String registrationNumber, @Size(max = 60) String taxIdentificationNumber,
            boolean vatRegistered, @Size(max = 60) String vatRegistrationNumber, LocalDate vatEffectiveFrom) {}

    public record Administrator(
            @NotBlank @Size(max = 120) String fullName, @NotBlank @Email @Size(max = 190) String email,
            @Size(max = 40) String phone, @Size(max = 200) String password) {}

    public record FirstBranch(@NotBlank @Size(max = 120) String name, @Size(max = 255) String addressLine, @Size(max = 80) String city, @Size(max = 80) String state) {}

    public record Registration(@NotNull @Valid Business business, @NotNull @Valid Administrator administrator, @NotNull @Valid FirstBranch branch,
                               @NotNull Long planId, @NotNull BillingCycle billingCycle,
                               @AssertTrue(message = "Accept the terms to continue") boolean acceptTerms) {}

    public record Provisioned(long tenantId, long ownerId) {}

    /** With no password the owner is invited by email instead and chooses one from the link. */
    public Provisioned provision(Registration r, String createdVia) {
        return provision(r, createdVia, false);
    }

    /** Platform administrators may use any active plan, including lifetime plans that are never offered for sale. */
    public Provisioned provision(Registration r, String createdVia, boolean byPlatform) {
        return provision(r, createdVia, byPlatform, Product.BUSINESS, p -> {});
    }

    /** {@code extras} runs in the same transaction, as the new tenant, so a workspace is never left half set up. */
    public Provisioned provision(Registration r, String createdVia, boolean byPlatform, Product product, java.util.function.Consumer<Provisioned> extras) {
        String email = AuthService.normalise(r.administrator().email());
        boolean invite = r.administrator().password() == null;
        if (!invite) PasswordPolicy.check(r.administrator().password(), email);
        if (!"NGN".equals(r.business().currency())) {
            throw ApiException.rule("CURRENCY_UNAVAILABLE", "InventryPro currently supports businesses that keep their books in Nigerian Naira.");
        }
        Row plan = byPlatform ? plans.requireAssignable(r.planId()) : plans.requireSellable(r.planId(), product);
        PlanService.requireProduct(plan, product);
        if (!PlanService.isLifetime(plan) && !r.billingCycle().purchasable()) {
            throw ApiException.badRequest("INVALID_CYCLE", "Choose monthly or annual billing.");
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = :e", Map.of("e", email), Long.class) > 0) {
            throw ApiException.conflict("EMAIL_IN_USE", "An account with that email address already exists. Sign in instead.");
        }

        // The id is drawn first, in its own transaction, because Hibernate binds the tenant when the session opens.
        long tenantId = tx.execute(s -> {
            return jdbc.queryForObject("UPDATE platform_sequences SET next_value = next_value + 1 WHERE name = 'TENANT' RETURNING next_value - 1",
                    Map.of(), Long.class);
        });
        return TenantContext.callAs(tenantId, () -> tx.execute(s -> build(tenantId, r, email, invite, plan, createdVia, product, extras)));
    }

    private Provisioned build(long tenantId, Registration r, String email, boolean invite, Row plan, String createdVia, Product product,
                              java.util.function.Consumer<Provisioned> extras) {
        Business b = r.business();
        jdbc.update("INSERT INTO tenants (id, name, product, status, onboarding_status, created_via, created_at, updated_at) VALUES (:id, :n, :product, 'ACTIVE', 'IN_PROGRESS', :via, :now, :now)",
                SqlRows.bind(map("id", tenantId, "n", b.name(), "product", product, "via", createdVia, "now", Clock.now())));

        Organisation o = new Organisation();
        o.setName(b.name().trim());
        o.setBusinessType(b.businessType());
        o.setIndustry(b.industry());
        o.setEmail(AuthService.normalise(b.email()));
        o.setPhone(b.phone());
        o.setAddressLine(b.addressLine());
        o.setCity(b.city());
        o.setState(b.state());
        o.setCountry(b.country());
        o.setCurrency(b.currency());
        o.setRegistrationNumber(b.registrationNumber());
        o.setTaxIdentificationNumber(b.taxIdentificationNumber());
        o.setVatRegistered(b.vatRegistered());
        o.setVatRegistrationNumber(b.vatRegistrationNumber());
        o.setVatEffectiveFrom(b.vatRegistered() ? b.vatEffectiveFrom() : null);
        organisations.save(o);

        Branch branch = new Branch();
        branch.setCode("HQ");
        branch.setName(r.branch().name().trim());
        branch.setAddressLine(r.branch().addressLine());
        branch.setCity(r.branch().city());
        branch.setState(r.branch().state());
        branch.setHeadOffice(true);
        branches.save(branch);

        Warehouse w = new Warehouse();
        w.setBranchId(branch.getId());
        w.setCode("HQ-01");
        w.setName("Main Store");
        w.setDefaultWarehouse(true);
        warehouses.save(w);

        subscriptions.start(plan, r.billingCycle());
        Map<RoleTemplate, Long> roleIds = roles.installTemplates(product);

        User owner = new User();
        owner.setEmail(email);
        owner.setFullName(r.administrator().fullName().trim());
        owner.setPhone(r.administrator().phone());
        owner.setOwner(true);
        owner.setAllBranches(true);
        owner.setDefaultBranchId(branch.getId());
        owner.setStatus(invite ? "INVITED" : "ACTIVE");
        if (!invite) {
            owner.setPasswordHash(encoder.encode(r.administrator().password()));
            owner.setPasswordChangedAt(Clock.now());
        }
        users.save(owner);
        db.insert("user_roles", map("user_id", owner.getId(), "role_id", roleIds.get(RoleTemplate.owner(product))));

        chart.install(product == Product.HOSPITAL);
        taxDefaults.install(b.country());
        catalogDefaults.install(b.industry());
        moneyAccounts.createDefault("CASH", "Cash at " + branch.getName(), branch.getId());
        moneyAccounts.createDefault("BANK", "Main Bank Account", branch.getId());

        Provisioned done = new Provisioned(tenantId, owner.getId());
        productSetups.stream().filter(x -> x.product() == product).forEach(x -> x.install(done, branch.getId()));
        extras.accept(done);

        if (invite) {
            outbox.queue(tenantId, email, "Your InventryPro workspace is ready", "Welcome to InventryPro",
                    b.name() + " has been set up. Choose a password to sign in. The link works for 7 days.", "Choose a password",
                    "/reset-password?token=" + auth.issueToken(tenantId, owner.getId(), "INVITE", Duration.ofDays(7)));
        } else {
            outbox.queue(tenantId, email, "Confirm your email for InventryPro", "Welcome, " + owner.getFullName(),
                    b.name() + " is ready to use. Confirm this address so that we can reach you about your account.", "Confirm email",
                    "/verify-email?token=" + auth.issueToken(tenantId, owner.getId(), "EMAIL_VERIFY", Duration.ofDays(7)));
        }
        audit.record("TENANT_PROVISIONED", "TENANT", tenantId, b.name() + " registered on the " + plan.str("name") + " plan");
        em.flush();
        return done;
    }
}
