package com.inventrypro.hospital.management;

import static com.inventrypro.common.SqlRows.map;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.banking.MoneyAccountService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.LatenessService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Salaries, one month and branch at a time: prepared, approved by somebody else, then recorded as paid. Approval puts the month's
 * cost, tax, pension and loan repayments in the accounts; payment takes the money out of the bank. The hospital sets the tax and
 * pension figures and confirms them before the first approval.
 */
@Service
@RequiredArgsConstructor
public class PayrollService {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100), TWELVE = BigDecimal.valueOf(12);
    /** Yearly bands of the Nigeria Tax Act 2025, in force since January 2026. Shown to the hospital to check and change. */
    private static final List<Map<String, Object>> BANDS = List.of(band(800_000, 0), band(3_000_000, 15), band(12_000_000, 18), band(25_000_000, 21), band(50_000_000, 23), band(null, 25));

    private final TenantDb db;
    private final Staff staff;
    private final LatenessService lateness;
    private final Numbers numbers;
    private final PostingService posting;
    private final MoneyAccountService money;
    private final NotificationService notifications;
    private final AuditService audit;

    private static Map<String, Object> band(Integer upTo, int rate) {
        return map("upTo", upTo, "rate", rate);
    }

    public record Band(@DecimalMin("1") BigDecimal upTo, @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal rate) {}

    public record SettingsForm(@NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal pensionEmployeePercent, @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal pensionEmployerPercent, @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal rentReliefPercent,
                               @NotNull @DecimalMin("0") BigDecimal rentReliefCap, @NotEmpty @Size(max = 12) List<@Valid Band> taxBands, boolean confirmed) {}

    public record Part(@NotBlank @Size(max = 80) String name, @NotNull @DecimalMin("0") BigDecimal amount, Boolean taxed, Boolean pensioned) {}

    public record ProfileForm(@NotNull @DecimalMin("0") BigDecimal basic, @Size(max = 15) List<@Valid Part> allowances, @Size(max = 15) List<@Valid Part> deductions, @DecimalMin("0") BigDecimal annualRent, boolean pension, boolean taxed,
                              @Size(max = 120) String bankName, @Pattern(regexp = "[0-9]{6,20}|") String accountNo, @Size(max = 160) String accountName, @Pattern(regexp = "ACTIVE|PAUSED") String status) {}

    /** This month only: above zero is extra pay, below zero is taken off. */
    public record Change(@NotNull Long employeeId, @NotBlank @Size(max = 80) String name, @NotNull BigDecimal amount) {}

    public record RunForm(@NotNull LocalDate month, @NotNull Long branchId, @Size(max = 200) List<@Valid Change> changes) {}

    public record PayForm(Long moneyAccountId, @NotNull LocalDate paidOn) {}

    public record RemitForm(@NotNull @Pattern(regexp = "TAX|PENSION") String kind, @NotNull @Positive BigDecimal amount, @NotNull LocalDate paidOn, Long moneyAccountId, @Size(max = 120) String reference) {}

    // ------------------------------------------------------------------ figures

    @Transactional(readOnly = true)
    public Row settings() {
        return db.one("SELECT * FROM payroll_settings WHERE tenant_id = :tenantId", map()).orElseGet(() -> new Row().with("pensionEmployeePercent", 8).with("pensionEmployerPercent", 10).with("rentReliefPercent", 20).with("rentReliefCap", 500_000).with("taxBands", new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(BANDS)));
    }

    @Transactional
    public void settings(SettingsForm f) {
        BigDecimal last = BigDecimal.ZERO;
        for (int i = 0; i < f.taxBands().size(); i++) {
            BigDecimal up = f.taxBands().get(i).upTo();
            boolean end = i == f.taxBands().size() - 1;
            if (end != (up == null) || (up != null && up.compareTo(last) <= 0)) throw ApiException.rule("TAX_BANDS", "Each tax band must end above the one before it, and the last has no end.");
            if (up != null) last = up;
        }
        Map<String, Object> c = map("pension_employee_percent", f.pensionEmployeePercent(), "pension_employer_percent", f.pensionEmployerPercent(), "rent_relief_percent", f.rentReliefPercent(), "rent_relief_cap", f.rentReliefCap(),
                "tax_bands", SqlRows.json(f.taxBands().stream().map(b -> map("upTo", b.upTo(), "rate", b.rate())).toList()), "confirmed_by_name", f.confirmed() ? staff.actor() : null, "confirmed_at", f.confirmed() ? Clock.now() : null);
        Row old = db.one("SELECT id FROM payroll_settings WHERE tenant_id = :tenantId", map()).orElse(null);
        if (old == null) db.insertDoc("payroll_settings", c);
        else Tables.update(db, "payroll_settings", old.lng("id"), c);
        audit.record("PAYROLL_SETTINGS", "PAYROLL", null, staff.actor() + " saved the tax and pension figures" + (f.confirmed() ? " and confirmed them" : ""));
    }

    /** A year's tax on a year's taxable pay. */
    static BigDecimal yearly(BigDecimal taxable, JsonNode bands) {
        BigDecimal from = BigDecimal.ZERO, tax = BigDecimal.ZERO;
        for (JsonNode b : bands) {
            BigDecimal up = b.path("upTo").isNumber() ? b.get("upTo").decimalValue() : null, top = up == null ? taxable : taxable.min(up);
            if (top.compareTo(from) > 0) tax = tax.add(top.subtract(from).multiply(b.get("rate").decimalValue()).divide(HUNDRED, 6, RoundingMode.HALF_UP));
            if (up == null || taxable.compareTo(up) <= 0) break;
            from = up;
        }
        return tax;
    }

    // ------------------------------------------------------------------ what each person earns

    @Transactional(readOnly = true)
    public List<Row> people(Long branchId, String q) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.list("""
                \nSELECT e.id, e.employee_no, e.full_name, e.job_title, e.branch_id, b.name AS branch_name, d.name AS department_name, p.basic, p.allowances, p.deductions, p.annual_rent, p.pension, p.taxed, p.bank_name, p.account_no, p.account_name, p.status AS pay_status
                  FROM employees e LEFT JOIN pay_profiles p ON p.tenant_id = e.tenant_id AND p.employee_id = e.id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id LEFT JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id
                 WHERE e.tenant_id = :tenantId AND e.status <> 'LEFT' AND (CAST(:b AS bigint) IS NULL OR e.branch_id = :b) AND (CAST(:like AS text) IS NULL OR e.full_name ILIKE :like OR e.employee_no ILIKE :like)""" + BranchScope.clause("e.branch_id") + " ORDER BY e.full_name LIMIT 1000",
                BranchScope.params(map("b", branchId, "like", like)));
    }

    private static List<Map<String, Object>> parts(List<Part> l) {
        return l == null ? List.of() : l.stream().filter(p -> p.amount().signum() > 0).map(p -> map("name", p.name().trim(), "amount", Money.of(p.amount()), "taxed", !Boolean.FALSE.equals(p.taxed()), "pensioned", Boolean.TRUE.equals(p.pensioned()))).toList();
    }

    @Transactional
    public void profile(long employee, ProfileForm f) {
        Row e = db.require("Staff member", "SELECT id, full_name, branch_id, user_id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", employee));
        Principals.requireBranch(e.lng("branchId"));
        if (!Principals.require().owner()) staff.notOwn(e);
        Map<String, Object> c = map("basic", Money.of(f.basic()), "allowances", SqlRows.json(parts(f.allowances())), "deductions", SqlRows.json(parts(f.deductions())), "annual_rent", f.annualRent() == null ? Money.ZERO : Money.of(f.annualRent()), "pension", f.pension(), "taxed", f.taxed(),
                "bank_name", blank(f.bankName()), "account_no", blank(f.accountNo()), "account_name", blank(f.accountName()), "status", f.status() == null ? "ACTIVE" : f.status());
        Row old = db.one("SELECT * FROM pay_profiles WHERE tenant_id = :tenantId AND employee_id = :e", map("e", employee)).orElse(null);
        if (old == null) {
            c.put("employee_id", employee);
            db.insertDoc("pay_profiles", c);
        } else Tables.update(db, "pay_profiles", old.lng("id"), c);
        audit.record("PAY_CHANGED", "EMPLOYEE", employee, staff.actor() + " set the pay of " + e.str("fullName"), e.lng("branchId"), map("basicBefore", old == null ? null : old.get("basic"), "basicAfter", f.basic(), "bankChanged", old != null && !Objects.equals(old.str("accountNo"), blank(f.accountNo()))));
    }

    // ------------------------------------------------------------------ a month's payroll

    @Transactional(readOnly = true)
    public List<Row> runs() {
        return db.list("SELECT r.*, b.name AS branch_name FROM payroll_runs r JOIN branches b ON b.tenant_id = r.tenant_id AND b.id = r.branch_id WHERE r.tenant_id = :tenantId" + BranchScope.clause("r.branch_id") + " ORDER BY r.month DESC, r.id DESC LIMIT 200", BranchScope.params(map()));
    }

    @Transactional(readOnly = true)
    public Row run(long id) {
        Row r = find(id, false);
        return r.with("lines", db.list("SELECT * FROM payroll_lines WHERE tenant_id = :tenantId AND run_id = :id ORDER BY employee_name", map("id", id))).with("mayApprove", Principals.can("payroll.approve") && (Principals.require().owner() || !Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())));
    }

    private Row find(long id, boolean lock) {
        Row r = db.require("Payroll", "SELECT r.*, b.name AS branch_name FROM payroll_runs r JOIN branches b ON b.tenant_id = r.tenant_id AND b.id = r.branch_id WHERE r.tenant_id = :tenantId AND r.id = :id" + (lock ? " FOR UPDATE OF r" : ""), map("id", id));
        Principals.requireBranch(r.lng("branchId"));
        return r;
    }

    @Transactional
    public DocRef prepare(RunForm f) {
        Principals.requireBranch(f.branchId());
        Row branch = db.require("Branch", "SELECT id, name FROM branches WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.branchId()));
        LocalDate month = f.month().withDayOfMonth(1);
        if (month.isAfter(staff.today())) throw ApiException.rule("MONTH", "That month has not started.");
        if (db.count("SELECT COUNT(*) FROM payroll_runs WHERE tenant_id = :tenantId AND branch_id = :b AND month = :m AND status <> 'CANCELLED'", map("b", f.branchId(), "m", month)) > 0) throw ApiException.conflict("ALREADY_PREPARED", "That month's payroll already exists for " + branch.str("name") + ". Cancel it to prepare it again.");
        Row s = settings();
        List<Row> people = db.list("""
                \nSELECT e.id, e.employee_no, e.full_name, e.job_title, d.name AS department_name, p.* FROM pay_profiles p JOIN employees e ON e.tenant_id = p.tenant_id AND e.id = p.employee_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                 WHERE p.tenant_id = :tenantId AND e.branch_id = :b AND p.status = 'ACTIVE' AND e.status = 'ACTIVE' ORDER BY e.full_name""", map("b", f.branchId()));
        if (people.isEmpty()) throw ApiException.rule("NO_PAY", "Nobody at " + branch.str("name") + " has a salary set.");
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal[] sum = new BigDecimal[7];
        java.util.Arrays.fill(sum, Money.ZERO);
        BigDecimal late = Money.ZERO;
        List<Long> taken = new ArrayList<>(), givenBack = new ArrayList<>();
        List<Change> changes = f.changes() == null ? List.of() : f.changes();
        for (Change c : changes) if (people.stream().noneMatch(p -> p.lng("employeeId").equals(c.employeeId()))) throw ApiException.rule("NOT_ON_PAYROLL", "Somebody with a change this month has no salary at this branch.");
        for (Row p : people) {
            Map<String, Object> l = line(p, s, changes.stream().filter(c -> c.employeeId().equals(p.lng("employeeId"))).toList(), lateness.due(p.lng("employeeId"), month), taken, givenBack);
            late = late.add((BigDecimal) l.get("lateness"));
            int i = 0;
            for (String k : List.of("gross", "tax", "pension_employee", "pension_employer", "loan", "other_deductions", "net")) sum[i] = sum[i++].add((BigDecimal) l.get(k));
            lines.add(l);
        }
        String no = numbers.next(DocType.PAYROLL);
        long id = db.insertDoc("payroll_runs", map("run_no", no, "month", month, "branch_id", f.branchId(), "title", month.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK) + " " + month.getYear() + ", " + branch.str("name"), "status", "DRAFT",
                "gross", sum[0], "tax", sum[1], "pension_employee", sum[2], "pension_employer", sum[3], "loans", sum[4], "other_deductions", sum[5], "net", sum[6], "lateness", late, "people", lines.size(), "prepared_by_name", staff.actor()));
        for (Map<String, Object> l : lines) {
            l.put("run_id", id);
            l.put("created_at", Clock.now());
            db.insert("payroll_lines", l);
        }
        lateness.used(id, taken, givenBack);
        audit.record("PAYROLL_PREPARED", "PAYROLL", id, staff.actor() + " prepared " + no + " for " + lines.size() + " people", f.branchId(), null);
        notifications.sendToOthers(NotificationEvent.PAYROLL_TO_APPROVE, "INFO", "Payroll is ready to approve", no + ".", "/hospital/payroll?run=" + id, f.branchId());
        return new DocRef(id, no);
    }

    private Map<String, Object> line(Row p, Row s, List<Change> changes, LatenessService.Due late, List<Long> taken, List<Long> givenBack) {
        List<Map<String, Object>> plus = new ArrayList<>(), less = new ArrayList<>();
        BigDecimal basic = p.dec("basic"), gross = basic, taxable = basic, pensioned = basic, other = Money.ZERO;
        for (JsonNode a : (JsonNode) p.get("allowances")) {
            BigDecimal v = Money.of(a.get("amount").decimalValue());
            plus.add(map("name", a.get("name").asText(), "amount", v));
            gross = gross.add(v);
            if (a.path("taxed").asBoolean(true)) taxable = taxable.add(v);
            if (a.path("pensioned").asBoolean(false)) pensioned = pensioned.add(v);
        }
        for (JsonNode d : (JsonNode) p.get("deductions")) {
            BigDecimal v = Money.of(d.get("amount").decimalValue());
            less.add(map("name", d.get("name").asText(), "amount", v));
            other = other.add(v);
        }
        for (Change c : changes) {
            BigDecimal v = Money.of(c.amount().abs());
            if (c.amount().signum() > 0) {
                plus.add(map("name", c.name().trim(), "amount", v));
                gross = gross.add(v);
                taxable = taxable.add(v);
            } else if (c.amount().signum() < 0) {
                less.add(map("name", c.name().trim(), "amount", v));
                other = other.add(v);
            }
        }
        // Given back untaxed: the tax was worked out before it was taken.
        for (Map<String, Object> back : LatenessService.lines(late.giveBack(), "Lateness deduction returned")) {
            plus.add(back);
            gross = gross.add((BigDecimal) back.get("amount"));
        }
        late.giveBack().forEach(x -> givenBack.add(x.lng("id")));
        BigDecimal mine = Money.ZERO, theirs = Money.ZERO, tax = Money.ZERO;
        if (p.bool("pension")) {
            mine = Money.of(pensioned.multiply(s.dec("pensionEmployeePercent")).divide(HUNDRED, 6, RoundingMode.HALF_UP));
            theirs = Money.of(pensioned.multiply(s.dec("pensionEmployerPercent")).divide(HUNDRED, 6, RoundingMode.HALF_UP));
        }
        if (p.bool("taxed")) {
            BigDecimal relief = p.dec("annualRent").multiply(s.dec("rentReliefPercent")).divide(HUNDRED, 6, RoundingMode.HALF_UP).min(s.dec("rentReliefCap"));
            BigDecimal year = taxable.subtract(mine).multiply(TWELVE).subtract(relief).max(BigDecimal.ZERO);
            tax = Money.of(yearly(year, (JsonNode) s.get("taxBands")).divide(TWELVE, 6, RoundingMode.HALF_UP));
        }
        BigDecimal left = gross.subtract(tax).subtract(mine).subtract(other);
        if (left.signum() < 0) throw ApiException.rule("MORE_THAN_PAY", "The deductions of " + p.str("fullName") + " are more than their pay.");
        BigDecimal owed = db.decimal("SELECT COALESCE(SUM(LEAST(monthly, balance)), 0) FROM staff_loans WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'ACTIVE'", map("e", p.lng("employeeId")));
        BigDecimal loan = Money.of(owed.min(left)), room = left.subtract(loan), penalty = Money.ZERO;
        // Only as much as the pay can bear. What does not fit waits for the next month.
        List<Row> fits = new ArrayList<>();
        for (Row x : late.take()) {
            if (penalty.add(x.dec("amount")).compareTo(room) > 0) break;
            penalty = penalty.add(x.dec("amount"));
            fits.add(x);
            taken.add(x.lng("id"));
        }
        less.addAll(LatenessService.lines(fits, "Lateness"));
        return map("employee_id", p.lng("employeeId"), "employee_no", p.str("employeeNo"), "employee_name", p.str("fullName"), "department_name", p.str("departmentName"), "job_title", p.str("jobTitle"), "basic", basic, "allowances", SqlRows.json(plus), "gross", gross, "tax", tax,
                "pension_employee", mine, "pension_employer", theirs, "loan", loan, "deductions", SqlRows.json(less), "other_deductions", other.add(penalty), "lateness", penalty, "net", room.subtract(penalty), "bank_name", p.str("bankName"), "account_no", p.str("accountNo"), "account_name", p.str("accountName"));
    }

    @Transactional
    public void approve(long id) {
        Row r = find(id, true);
        if (!"DRAFT".equals(r.str("status"))) throw ApiException.conflict("NOT_DRAFT", "This payroll is not waiting for approval.");
        if (!Principals.require().owner() && Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("OWN_PAYROLL", "Somebody other than the person who prepared it must approve it.");
        if (settings().get("confirmedAt") == null) throw ApiException.rule("CONFIRM_TAX", "Check the tax and pension figures with your accountant and confirm them under Payroll settings first.");
        if (lateness.changed(id)) throw ApiException.rule("LATENESS_CHANGED", "A lateness penalty in this payroll has since been waived or corrected. Cancel it and prepare it again.");
        for (Row l : db.list("SELECT employee_id, employee_name, loan FROM payroll_lines WHERE tenant_id = :tenantId AND run_id = :id AND loan > 0 ORDER BY employee_id", map("id", id))) {
            BigDecimal left = l.dec("loan");
            for (Row loan : db.list("SELECT id, monthly, balance FROM staff_loans WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'ACTIVE' ORDER BY id FOR UPDATE", map("e", l.lng("employeeId")))) {
                BigDecimal take = left.min(loan.dec("monthly").min(loan.dec("balance")));
                if (take.signum() <= 0) continue;
                repaid(loan, take, "PAYROLL", id);
                left = left.subtract(take);
            }
            if (left.signum() > 0) throw ApiException.rule("LOAN_CHANGED", "The loan of " + l.str("employeeName") + " has changed since this was prepared. Cancel it and prepare it again.");
        }
        long b = r.lng("branchId");
        LocalDate end = r.date("month").plusMonths(1).minusDays(1), today = staff.today(), date = end.isAfter(today) ? today : end;
        String no = r.str("runNo");
        Journal j = Journal.of(date, "PAYROLL", id, "APPROVED", no, "Salaries, " + r.str("title"));
        dr(j, SystemAccount.SALARIES, b, r.dec("gross"), "Salaries");
        dr(j, SystemAccount.EMPLOYER_PENSION, b, r.dec("pensionEmployer"), "Employer pension");
        cr(j, SystemAccount.PAYROLL_DEDUCTIONS, b, r.dec("tax").add(r.dec("otherDeductions")).subtract(r.dec("lateness")), "PAYE and deductions");
        // The hospital keeps it, so it is simply less salary.
        cr(j, SystemAccount.SALARIES, b, r.dec("lateness"), "Lateness penalties");
        cr(j, SystemAccount.PENSION_PAYABLE, b, r.dec("pensionEmployee").add(r.dec("pensionEmployer")), "Pension");
        cr(j, SystemAccount.STAFF_LOANS, b, r.dec("loans"), "Loan repayments");
        cr(j, SystemAccount.SALARIES_PAYABLE, b, r.dec("net"), "Net salaries");
        posting.post(j);
        db.update("UPDATE payroll_runs SET status = 'APPROVED', approved_by = :u, approved_by_name = :by, approved_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "id", id));
        audit.record("PAYROLL_APPROVED", "PAYROLL", id, staff.actor() + " approved " + no, b, null);
    }

    private static void dr(Journal j, SystemAccount a, long b, BigDecimal v, String what) {
        if (v.signum() > 0) j.dr(a, b, v, what);
    }

    private static void cr(Journal j, SystemAccount a, long b, BigDecimal v, String what) {
        if (v.signum() > 0) j.cr(a, b, v, what);
    }

    /** Records the money leaving the bank. The transfers themselves are made at the bank, from the list this payroll exports. */
    @Transactional
    public void paid(long id, PayForm f) {
        Row r = find(id, true);
        if (!"APPROVED".equals(r.str("status"))) throw ApiException.conflict("NOT_APPROVED", "Only an approved payroll can be paid.");
        if (f.paidOn().isAfter(staff.today())) throw ApiException.rule("DATE", "The payment date cannot be in the future.");
        Row account = money.resolve(f.moneyAccountId(), "BANK_TRANSFER", r.lng("branchId"));
        if (r.dec("net").signum() > 0) posting.post(Journal.of(f.paidOn(), "PAYROLL", id, "PAID", r.str("runNo"), "Salaries paid, " + r.str("title")).dr(SystemAccount.SALARIES_PAYABLE, r.lng("branchId"), r.dec("net"), "Salaries paid").cr(account.lng("glAccountId"), account.lng("branchId"), r.dec("net"), "Salaries paid"));
        db.update("UPDATE payroll_runs SET status = 'PAID', paid_by_name = :by, paid_on = :on, money_account_id = :m, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("by", staff.actor(), "on", f.paidOn(), "m", account.lng("id"), "now", Clock.now(), "id", id));
        audit.record("PAYROLL_PAID", "PAYROLL", id, staff.actor() + " recorded " + r.str("runNo") + " as paid from " + account.str("name"), r.lng("branchId"), null);
        List<Long> users = db.list("SELECT e.user_id FROM payroll_lines l JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id WHERE l.tenant_id = :tenantId AND l.run_id = :id AND e.user_id IS NOT NULL", map("id", id)).stream().map(x -> x.lng("userId")).toList();
        if (!users.isEmpty()) notifications.sendTo(users, NotificationEvent.PAY_UPDATE, "SUCCESS", "Your payslip is ready", r.str("title") + ".", "/hospital/my-pay", null);
    }

    /** A draft, or an approved payroll nobody has been paid from. Approval's entries are reversed and loan repayments given back. */
    @Transactional
    public void cancel(long id, String reason) {
        Row r = find(id, true);
        if (!List.of("DRAFT", "APPROVED").contains(r.str("status"))) throw ApiException.rule("CANNOT_CANCEL", "A paid payroll cannot be cancelled.");
        if ("APPROVED".equals(r.str("status"))) {
            Principals.requirePermission("payroll.approve", "Only somebody who approves payroll can cancel an approved one.");
            posting.reverseSource("PAYROLL", id, staff.today(), reason);
            for (Row x : db.list("SELECT loan_id, SUM(amount) AS amount FROM staff_loan_entries WHERE tenant_id = :tenantId AND run_id = :id AND kind = 'PAYROLL' GROUP BY loan_id ORDER BY loan_id", map("id", id))) {
                Row loan = db.require("Loan", "SELECT id, balance FROM staff_loans WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", x.lng("loanId")));
                BigDecimal back = loan.dec("balance").add(x.dec("amount"));
                db.update("UPDATE staff_loans SET balance = :b, status = 'ACTIVE', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("b", back, "now", Clock.now(), "id", loan.lng("id")));
                db.insert("staff_loan_entries", map("loan_id", loan.lng("id"), "run_id", id, "kind", "REVERSED", "amount", x.dec("amount"), "balance_after", back, "by_name", staff.actor(), "created_at", Clock.now()));
            }
        }
        if (db.count("SELECT COUNT(*) FROM lateness_penalties p JOIN payroll_runs x ON x.tenant_id = p.tenant_id AND x.id = p.refund_run_id AND x.status <> 'CANCELLED' WHERE p.tenant_id = :tenantId AND p.run_id = :id AND p.refund_run_id <> :id", map("id", id)) > 0)
            throw ApiException.rule("RETURNED_LATER", "A later payroll gives back a lateness deduction of this one. Cancel the later one first.");
        lateness.release(id);
        db.update("UPDATE payroll_runs SET status = 'CANCELLED', cancel_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("r", reason.trim(), "now", Clock.now(), "id", id));
        audit.record("PAYROLL_CANCELLED", "PAYROLL", id, staff.actor() + " cancelled " + r.str("runNo") + ": " + reason.trim(), r.lng("branchId"), null);
    }

    /** What is owed to the tax office and pension managers, and what has been paid over. */
    @Transactional(readOnly = true)
    public Map<String, Object> owed() {
        String sql = "SELECT COALESCE(SUM(l.credit - l.debit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :tenantId AND a.system_key = :k";
        return map("tax", db.decimal(sql, map("k", SystemAccount.PAYROLL_DEDUCTIONS.name())), "pension", db.decimal(sql, map("k", SystemAccount.PENSION_PAYABLE.name())), "salaries", db.decimal(sql, map("k", SystemAccount.SALARIES_PAYABLE.name())),
                "paid", db.list("SELECT p.*, m.name AS account_name FROM payroll_remittances p JOIN money_accounts m ON m.tenant_id = p.tenant_id AND m.id = p.money_account_id WHERE p.tenant_id = :tenantId ORDER BY p.id DESC LIMIT 50", map()));
    }

    @Transactional
    public long remit(RemitForm f) {
        if (f.paidOn().isAfter(staff.today())) throw ApiException.rule("DATE", "The payment date cannot be in the future.");
        BigDecimal v = Money.of(f.amount()), owed = (BigDecimal) owed().get("TAX".equals(f.kind()) ? "tax" : "pension");
        if (v.compareTo(owed) > 0) throw ApiException.rule("MORE_THAN_OWED", "Only " + owed.toPlainString() + " is owed.");
        Row account = money.resolve(f.moneyAccountId(), "BANK_TRANSFER", defaultBranch());
        long id = db.insert("payroll_remittances", map("kind", f.kind(), "amount", v, "paid_on", f.paidOn(), "money_account_id", account.lng("id"), "reference", blank(f.reference()), "by_name", staff.actor(), "created_at", Clock.now()));
        String what = "TAX".equals(f.kind()) ? "PAYE and deductions paid over" : "Pension paid over";
        posting.post(Journal.of(f.paidOn(), "PAYROLL_REMITTANCE", id, "PAID", f.reference() == null ? "REM-" + id : f.reference(), what).dr("TAX".equals(f.kind()) ? SystemAccount.PAYROLL_DEDUCTIONS : SystemAccount.PENSION_PAYABLE, account.lng("branchId"), v, what).cr(account.lng("glAccountId"), account.lng("branchId"), v, what));
        audit.record("PAYROLL_REMITTED", "PAYROLL", id, staff.actor() + " recorded " + what.toLowerCase());
        return id;
    }

    private long defaultBranch() {
        return db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId ORDER BY is_head_office DESC, id LIMIT 1", map()).lng("id");
    }

    // ------------------------------------------------------------------ payslips

    @Transactional(readOnly = true)
    public Map<String, Object> mine() {
        Long me = staff.me().map(e -> e.lng("id")).orElse(0L);
        return map("slips", db.list("SELECT l.id, r.run_no, r.month, r.status, r.paid_on, l.gross, l.net FROM payroll_lines l JOIN payroll_runs r ON r.tenant_id = l.tenant_id AND r.id = l.run_id WHERE l.tenant_id = :tenantId AND l.employee_id = :e AND r.status = 'PAID' ORDER BY r.month DESC", map("e", me)),
                "loans", db.list(LOANS + " AND n.employee_id = :e ORDER BY n.id DESC", map("e", me)).stream().map(this::entries).toList());
    }

    @Transactional(readOnly = true)
    public Row slip(long line) {
        Row l = db.require("Payslip", "SELECT l.*, r.run_no, r.month, r.status, r.branch_id, e.user_id FROM payroll_lines l JOIN payroll_runs r ON r.tenant_id = l.tenant_id AND r.id = l.run_id JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id WHERE l.tenant_id = :tenantId AND l.id = :id", map("id", line));
        boolean own = Objects.equals(l.lng("userId"), Principals.userIdOrNull()) && "PAID".equals(l.str("status"));
        if (!own && !Principals.can("payroll.manage") && !Principals.can("payroll.approve")) throw ApiException.notFound("Payslip");
        return l;
    }

    // ------------------------------------------------------------------ staff loans

    private static final String LOANS = "SELECT n.*, e.full_name, e.employee_no, e.branch_id, e.user_id, d.name AS department_name FROM staff_loans n JOIN employees e ON e.tenant_id = n.tenant_id AND e.id = n.employee_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id WHERE n.tenant_id = :tenantId";

    public record LoanForm(Long employeeId, @NotNull @Positive BigDecimal amount, @NotNull @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(120) Integer months, @NotBlank @Size(min = 3, max = 500) String reason) {}

    public record DecideForm(boolean approve, @Positive BigDecimal amount, @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(120) Integer months, @Size(max = 500) String note) {}

    public record MoveForm(@Positive BigDecimal amount, @NotNull LocalDate on, Long moneyAccountId) {}

    private Row entries(Row n) {
        return n.with("entries", db.list("SELECT kind, amount, balance_after, by_name, created_at FROM staff_loan_entries WHERE tenant_id = :tenantId AND loan_id = :id ORDER BY id", map("id", n.lng("id"))));
    }

    @Transactional(readOnly = true)
    public List<Row> loans(String status) {
        return db.list(LOANS + " AND (CAST(:s AS text) IS NULL OR n.status = :s)" + BranchScope.clause("e.branch_id") + " ORDER BY CASE n.status WHEN 'REQUESTED' THEN 0 WHEN 'APPROVED' THEN 1 WHEN 'ACTIVE' THEN 2 ELSE 3 END, n.id DESC LIMIT 500", BranchScope.params(map("s", blank(status)))).stream().map(this::entries).toList();
    }

    private static BigDecimal monthly(BigDecimal amount, int months) {
        return amount.divide(BigDecimal.valueOf(months), 2, RoundingMode.CEILING);
    }

    /** For oneself, or on behalf of somebody by whoever manages loans. */
    @Transactional
    public DocRef ask(LoanForm f) {
        Row me = staff.me().orElse(null);
        long who = f.employeeId() != null ? f.employeeId() : staff.requireMe().lng("id");
        if (me == null || me.lng("id") != who) Principals.requirePermission("loans.manage", "You can ask for a loan for yourself only.");
        Row e = db.require("Staff member", "SELECT id, full_name, branch_id, status FROM employees WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", who));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not active.");
        if (db.count("SELECT COUNT(*) FROM staff_loans WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'REQUESTED'", map("e", who)) > 0) throw ApiException.conflict("ALREADY_ASKED", "A request is already waiting for a decision.");
        BigDecimal v = Money.of(f.amount());
        String no = numbers.next(DocType.STAFF_LOAN);
        long id = db.insertDoc("staff_loans", map("loan_no", no, "employee_id", who, "amount", v, "months", f.months(), "monthly", monthly(v, f.months()), "reason", f.reason().trim(), "status", "REQUESTED"));
        audit.record("LOAN_REQUESTED", "STAFF_LOAN", id, staff.actor() + " asked for loan " + no + " for " + e.str("fullName"), e.lng("branchId"), null);
        notifications.sendToOthers(NotificationEvent.LOAN_REQUESTED, "INFO", "A staff loan was requested", no + ".", "/hospital/payroll?tab=loans", null);
        return new DocRef(id, no);
    }

    private Row loan(long id) {
        Row n = db.require("Loan", LOANS + " AND n.id = :id FOR UPDATE OF n", map("id", id));
        Principals.requireBranch(n.lng("branchId"));
        return n;
    }

    @Transactional
    public void decide(long id, DecideForm f) {
        Row n = loan(id);
        if (!"REQUESTED".equals(n.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This request has been decided.");
        if (!Principals.require().owner()) staff.notOwn(n);
        if (!f.approve() && (f.note() == null || f.note().trim().length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Say why it is refused.");
        BigDecimal v = f.amount() == null ? n.dec("amount") : Money.of(f.amount());
        int months = f.months() == null ? n.integer("months") : f.months();
        db.update("UPDATE staff_loans SET status = :s, amount = :a, months = :m, monthly = :p, decided_by_name = :by, decided_at = :now, decision_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", f.approve() ? "APPROVED" : "REFUSED", "a", v, "m", months, "p", monthly(v, months), "by", staff.actor(), "now", Clock.now(), "n", blank(f.note()), "id", id));
        tell(n, f.approve() ? "Your loan was approved" : "Your loan was refused");
        audit.record(f.approve() ? "LOAN_APPROVED" : "LOAN_REFUSED", "STAFF_LOAN", id, staff.actor() + (f.approve() ? " approved " : " refused ") + n.str("loanNo"), n.lng("branchId"), null);
    }

    @Transactional
    public void payOut(long id, MoveForm f) {
        Row n = loan(id);
        if (!"APPROVED".equals(n.str("status"))) throw ApiException.conflict("NOT_APPROVED", "Only an approved loan can be paid out.");
        if (!Principals.require().owner()) staff.notOwn(n);
        past(f.on());
        Row m = money.resolve(f.moneyAccountId(), "BANK_TRANSFER", n.lng("branchId"));
        BigDecimal v = n.dec("amount");
        posting.post(Journal.of(f.on(), "STAFF_LOAN", id, "PAID_OUT", n.str("loanNo"), "Loan to " + n.str("fullName")).dr(SystemAccount.STAFF_LOANS, n.lng("branchId"), v, n.str("fullName")).cr(m.lng("glAccountId"), m.lng("branchId"), v, "Staff loan"));
        db.update("UPDATE staff_loans SET status = 'ACTIVE', balance = amount, paid_out_on = :on, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("on", f.on(), "now", Clock.now(), "id", id));
        db.insert("staff_loan_entries", map("loan_id", id, "kind", "PAID_OUT", "amount", v, "balance_after", v, "by_name", staff.actor(), "created_at", Clock.now()));
        tell(n, "Your loan was paid out");
        audit.record("LOAN_PAID_OUT", "STAFF_LOAN", id, staff.actor() + " paid out " + n.str("loanNo") + " from " + m.str("name"), n.lng("branchId"), null);
    }

    @Transactional
    public void repay(long id, MoveForm f) {
        Row n = loan(id);
        if (!"ACTIVE".equals(n.str("status"))) throw ApiException.conflict("NOT_ACTIVE", "This loan is not being repaid.");
        if (f.amount() == null) throw ApiException.rule("AMOUNT", "Enter the amount.");
        past(f.on());
        BigDecimal v = Money.of(f.amount());
        if (v.compareTo(n.dec("balance")) > 0) throw ApiException.rule("MORE_THAN_OWED", "Only " + n.dec("balance").toPlainString() + " is left to repay.");
        Row m = money.resolve(f.moneyAccountId(), "CASH", n.lng("branchId"));
        long entry = repaid(n, v, "CASH", null);
        posting.post(Journal.of(f.on(), "STAFF_LOAN_REPAYMENT", entry, "RECEIVED", n.str("loanNo"), "Loan repaid by " + n.str("fullName")).dr(m.lng("glAccountId"), m.lng("branchId"), v, "Loan repayment").cr(SystemAccount.STAFF_LOANS, n.lng("branchId"), v, n.str("fullName")));
        audit.record("LOAN_REPAID", "STAFF_LOAN", id, staff.actor() + " received a repayment on " + n.str("loanNo"), n.lng("branchId"), null);
    }

    private long repaid(Row loan, BigDecimal v, String kind, Long run) {
        BigDecimal left = loan.dec("balance").subtract(v);
        db.update("UPDATE staff_loans SET balance = :b, status = CASE WHEN :b = 0 THEN 'CLEARED' ELSE 'ACTIVE' END, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("b", left, "now", Clock.now(), "id", loan.lng("id")));
        return db.insert("staff_loan_entries", map("loan_id", loan.lng("id"), "run_id", run, "kind", kind, "amount", v, "balance_after", left, "by_name", staff.actor(), "created_at", Clock.now()));
    }

    private void past(LocalDate on) {
        if (on.isAfter(staff.today())) throw ApiException.rule("DATE", "The date cannot be in the future.");
    }

    private void tell(Row n, String title) {
        if (n.lng("userId") != null) notifications.sendTo(List.of(n.lng("userId")), NotificationEvent.PAY_UPDATE, "INFO", title, n.str("loanNo") + ".", "/hospital/my-pay", null);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
