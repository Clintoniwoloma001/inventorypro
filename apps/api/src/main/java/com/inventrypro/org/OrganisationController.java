package com.inventrypro.org;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Business profile, branches, warehouses, users, roles and employees. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class OrganisationController {
    private final OrganisationRepository organisations;
    private final OrgSettings settings;
    private final BranchService branches;
    private final UserService users;
    private final RoleService roles;
    private final EntitlementService entitlements;
    private final AuditService audit;
    private final TenantDb db;

    public record Id(long id) {}

    public record OrganisationForm(
            @NotBlank @Size(max = 160) String name, @Size(max = 200) String legalName, @Size(max = 80) String industry,
            @NotBlank @Email String email, @NotBlank @Size(max = 40) String phone, @NotBlank @Size(max = 255) String addressLine,
            @Size(max = 80) String city, @Size(max = 80) String state, @Size(max = 60) String registrationNumber,
            @Size(max = 60) String taxIdentificationNumber, boolean vatRegistered, @Size(max = 60) String vatRegistrationNumber,
            LocalDate vatEffectiveFrom, boolean pricesIncludeTax, boolean inputTaxRecoverable, boolean requisitionsEnabled,
            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal maxDiscountPercent, @Min(0) @Max(365) int defaultCreditDays,
            @Min(1) @Max(12) int fiscalYearStartMonth, Long logoFileId, @Size(max = 1000) String invoiceTerms,
            @Size(max = 300) String receiptFooter, @Size(max = 500) String bankDetails) {}

    @GetMapping("/organisation")
    @TenantUser
    Organisation organisation() {
        return settings.current();
    }

    @PutMapping("/organisation")
    @Can("org.manage")
    @Transactional
    public Organisation update(@Valid @RequestBody OrganisationForm f) {
        Organisation o = settings.current();
        if (f.requisitionsEnabled() && !o.isRequisitionsEnabled()) entitlements.requireFeature(Feature.ADVANCED_CONTROLS);
        if (f.fiscalYearStartMonth() != o.getFiscalYearStartMonth() && db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId", Map.of()) > 0) {
            throw ApiException.rule("FISCAL_YEAR_LOCKED", "The financial year cannot change once transactions are posted.");
        }
        o.setName(f.name().trim());
        o.setLegalName(f.legalName());
        o.setIndustry(f.industry());
        o.setEmail(f.email());
        o.setPhone(f.phone());
        o.setAddressLine(f.addressLine());
        o.setCity(f.city());
        o.setState(f.state());
        o.setRegistrationNumber(f.registrationNumber());
        o.setTaxIdentificationNumber(f.taxIdentificationNumber());
        o.setVatRegistered(f.vatRegistered());
        o.setVatRegistrationNumber(f.vatRegistrationNumber());
        o.setVatEffectiveFrom(f.vatEffectiveFrom());
        o.setPricesIncludeTax(f.pricesIncludeTax());
        o.setInputTaxRecoverable(f.inputTaxRecoverable());
        o.setRequisitionsEnabled(f.requisitionsEnabled());
        o.setMaxDiscountPercent(f.maxDiscountPercent());
        o.setDefaultCreditDays(f.defaultCreditDays());
        o.setFiscalYearStartMonth(f.fiscalYearStartMonth());
        o.setLogoFileId(f.logoFileId());
        o.setInvoiceTerms(f.invoiceTerms());
        o.setReceiptFooter(f.receiptFooter());
        o.setBankDetails(f.bankDetails());
        db.update("UPDATE tenants SET name = :n WHERE id = :tenantId", Map.of("n", o.getName()));
        audit.record("ORGANISATION_UPDATED", "ORGANISATION", o.getId(), "Updated business settings", null, Map.of("settings", f));
        return organisations.saveAndFlush(o);
    }

    @GetMapping("/branches")
    @TenantUser
    List<Row> branches() {
        return branches.list();
    }

    @PostMapping("/branches")
    @Can("branches.manage")
    Id createBranch(@Valid @RequestBody BranchService.BranchForm f) {
        return new Id(branches.save(null, f));
    }

    @PutMapping("/branches/{id}")
    @Can("branches.manage")
    Id updateBranch(@PathVariable long id, @Valid @RequestBody BranchService.BranchForm f) {
        return new Id(branches.save(id, f));
    }

    @PostMapping("/warehouses")
    @Can("branches.manage")
    Id createWarehouse(@Valid @RequestBody BranchService.WarehouseForm f) {
        return new Id(branches.saveWarehouse(null, f));
    }

    @PutMapping("/warehouses/{id}")
    @Can("branches.manage")
    Id updateWarehouse(@PathVariable long id, @Valid @RequestBody BranchService.WarehouseForm f) {
        return new Id(branches.saveWarehouse(id, f));
    }

    @GetMapping("/users")
    @Can("users.manage")
    List<Row> users() {
        return users.list();
    }

    @PostMapping("/users")
    @Can("users.manage")
    Id createUser(@Valid @RequestBody UserService.NewUser f) {
        return new Id(users.create(f));
    }

    @PutMapping("/users/{id}")
    @Can("users.manage")
    void updateUser(@PathVariable long id, @Valid @RequestBody UserService.EditUser f) {
        users.update(id, f);
    }

    @PostMapping("/users/{id}/password-link")
    @Can("users.manage")
    void passwordLink(@PathVariable long id) {
        users.sendPasswordLink(id);
    }

    @PostMapping("/users/{id}/resend-invite")
    @Can("users.manage")
    void resend(@PathVariable long id) {
        users.resendInvite(id);
    }

    public record TemporaryPassword(@jakarta.validation.constraints.NotBlank @Size(max = 200) String password) {}

    @PostMapping("/users/{id}/password")
    @Can("users.manage")
    void temporaryPassword(@PathVariable long id, @Valid @RequestBody TemporaryPassword f) {
        users.setTemporaryPassword(id, f.password());
    }

    @GetMapping("/roles")
    @Can("users.manage")
    Map<String, Object> roles() {
        return roles.list();
    }

    @PostMapping("/roles")
    @Can("users.manage")
    @RequiresFeature(Feature.ADVANCED_CONTROLS)
    Id createRole(@Valid @RequestBody RoleService.RoleForm f) {
        return new Id(roles.save(null, f));
    }

    @PutMapping("/roles/{id}")
    @Can("users.manage")
    @RequiresFeature(Feature.ADVANCED_CONTROLS)
    Id updateRole(@PathVariable long id, @Valid @RequestBody RoleService.RoleForm f) {
        return new Id(roles.save(id, f));
    }

    @GetMapping("/employees")
    @Can("users.manage")
    List<Row> employees() {
        return users.employees();
    }

    @PostMapping("/employees")
    @Can("users.manage")
    Id createEmployee(@Valid @RequestBody UserService.EmployeeForm f) {
        return new Id(users.saveEmployee(null, f));
    }

    @PutMapping("/employees/{id}")
    @Can("users.manage")
    Id updateEmployee(@PathVariable long id, @Valid @RequestBody UserService.EmployeeForm f) {
        return new Id(users.saveEmployee(id, f));
    }
}
