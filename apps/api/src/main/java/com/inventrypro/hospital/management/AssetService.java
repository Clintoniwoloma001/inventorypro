package com.inventrypro.hospital.management;

import static com.inventrypro.common.SqlRows.map;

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
import com.inventrypro.hospital.Staff;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What the hospital owns: where it is, who has it, when it is serviced, and what it is still worth. Nothing is ever deleted. */
@Service
@RequiredArgsConstructor
public class AssetService {
    private final TenantDb db;
    private final Staff staff;
    private final Numbers numbers;
    private final PostingService posting;
    private final MoneyAccountService money;
    private final AuditService audit;

    /** {@code how}: PAID puts the purchase in the accounts now; OWNED brings in something the hospital already had; RECORDED is already in the accounts. */
    public record AssetForm(@NotBlank @Size(max = 180) String name, @NotNull @Pattern(regexp = "MEDICAL|LABORATORY|FURNITURE|COMPUTER|VEHICLE|BUILDING|POWER|OTHER") String category, @NotNull Long branchId, Long departmentId, @Size(max = 160) String location, Long custodianId,
                            @Size(max = 80) String serialNo, @Size(max = 120) String maker, @Size(max = 160) String supplierName, @NotNull LocalDate boughtOn, @NotNull @DecimalMin("0") BigDecimal cost, @DecimalMin("0") BigDecimal residual, @Min(1) @Max(1200) Integer lifeMonths,
                            @DecimalMin("0") BigDecimal alreadyDepreciated, @Min(1) @Max(3650) Integer serviceEveryDays, LocalDate nextServiceOn, LocalDate warrantyUntil, @Size(max = 1000) String notes, @Pattern(regexp = "PAID|OWNED|RECORDED") String how, Long moneyAccountId) {}

    public record EditForm(@NotBlank @Size(max = 180) String name, @NotNull @Pattern(regexp = "MEDICAL|LABORATORY|FURNITURE|COMPUTER|VEHICLE|BUILDING|POWER|OTHER") String category, @Size(max = 80) String serialNo, @Size(max = 120) String maker, @Size(max = 160) String supplierName,
                           @Min(1) @Max(3650) Integer serviceEveryDays, LocalDate nextServiceOn, LocalDate warrantyUntil, @Size(max = 1000) String notes) {}

    public record MoveForm(@NotNull Long branchId, Long departmentId, @Size(max = 160) String location, Long custodianId, @Size(max = 500) String reason) {}

    public record ServiceForm(@NotNull LocalDate on, @NotBlank @Size(min = 3, max = 800) String details, @DecimalMin("0") BigDecimal cost, LocalDate nextServiceOn) {}

    public record StatusForm(@NotNull @Pattern(regexp = "IN_USE|STORED|REPAIR") String status, @NotBlank @Size(min = 3, max = 500) String reason) {}

    public record DisposeForm(boolean lost, @NotNull LocalDate on, @DecimalMin("0") BigDecimal proceeds, Long moneyAccountId, @NotBlank @Size(min = 3, max = 500) String reason) {}

    private static final String SELECT = """
            SELECT a.*, a.cost - a.depreciated AS worth, b.name AS branch_name, d.name AS department_name, e.full_name AS custodian_name
              FROM assets a JOIN branches b ON b.tenant_id = a.tenant_id AND b.id = a.branch_id LEFT JOIN departments d ON d.tenant_id = a.tenant_id AND d.id = a.department_id LEFT JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.custodian_id
             WHERE a.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public Map<String, Object> list(String q, String category, String status, Long departmentId, boolean serviceDue) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        LocalDate today = staff.today();
        List<Row> rows = db.list(SELECT + """
                \n AND (CAST(:like AS text) IS NULL OR a.name ILIKE :like OR a.asset_no ILIKE :like OR a.serial_no ILIKE :like OR a.location ILIKE :like) AND (CAST(:c AS text) IS NULL OR a.category = :c)
                 AND (CAST(:s AS text) IS NULL OR a.status = :s) AND (CAST(:d AS bigint) IS NULL OR a.department_id = :d) AND (NOT :due OR (a.next_service_on <= :soon AND a.status NOT IN ('DISPOSED','LOST')))""" + BranchScope.clause("a.branch_id") + " ORDER BY a.name, a.id LIMIT 2000",
                BranchScope.params(map("like", like, "c", blank(category), "s", blank(status), "d", departmentId, "due", serviceDue, "soon", today.plusDays(14))));
        List<Row> held = rows.stream().filter(r -> !List.of("DISPOSED", "LOST").contains(r.str("status"))).toList();
        return map("assets", rows, "count", held.size(), "cost", sum(held, "cost"), "worth", sum(held, "worth"), "serviceDue", held.stream().filter(r -> r.date("nextServiceOn") != null && !r.date("nextServiceOn").isAfter(today.plusDays(14))).count(),
                "depreciatedTo", db.one("SELECT MAX(depreciated_to) AS last_on FROM assets WHERE tenant_id = :tenantId", map()).map(r -> r.date("lastOn")).orElse(null));
    }

    private static BigDecimal sum(List<Row> l, String k) {
        return l.stream().map(r -> r.dec(k)).reduce(Money.ZERO, BigDecimal::add);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row a = find(id, false);
        return a.with("events", db.list("SELECT kind, details, amount, by_name, created_at FROM asset_events WHERE tenant_id = :tenantId AND asset_id = :id ORDER BY id DESC LIMIT 300", map("id", id)));
    }

    private Row find(long id, boolean lock) {
        Row a = db.require("Asset", SELECT + " AND a.id = :id" + (lock ? " FOR UPDATE OF a" : ""), map("id", id));
        Principals.requireBranch(a.lng("branchId"));
        return a;
    }

    private Row held(long id) {
        Row a = find(id, true);
        if (List.of("DISPOSED", "LOST").contains(a.str("status"))) throw ApiException.rule("ASSET_GONE", a.str("name") + " is no longer held by the hospital.");
        return a;
    }

    private void place(Long branch, Long department, Long custodian) {
        Principals.requireBranch(branch);
        db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", branch));
        if (department != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", department));
        if (custodian != null) db.require("Staff member", "SELECT id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", custodian));
    }

    private void event(long id, String kind, String details, BigDecimal amount) {
        db.insert("asset_events", map("asset_id", id, "kind", kind, "details", details.length() > 1000 ? details.substring(0, 1000) : details, "amount", amount, "by_name", staff.actor(), "created_at", Clock.now()));
    }

    @Transactional
    public DocRef add(AssetForm f) {
        place(f.branchId(), f.departmentId(), f.custodianId());
        LocalDate today = staff.today();
        if (f.boughtOn().isAfter(today)) throw ApiException.rule("DATE", "The purchase date cannot be in the future.");
        String how = f.how() == null ? "RECORDED" : f.how();
        BigDecimal cost = Money.of(f.cost()), residual = f.residual() == null ? Money.ZERO : Money.of(f.residual()), old = "OWNED".equals(how) && f.alreadyDepreciated() != null ? Money.of(f.alreadyDepreciated()) : Money.ZERO;
        if (residual.add(old).compareTo(cost) > 0) throw ApiException.rule("VALUE", "What it is worth at the end and what has already been written off cannot be more than its cost.");
        String no = numbers.next(DocType.ASSET);
        // For something already owned, value written off so far covers the time up to last month; otherwise it starts from the month it was bought.
        LocalDate to = old.signum() > 0 ? YearMonth.from(today).minusMonths(1).atEndOfMonth() : null;
        long id = db.insertDoc("assets", map("asset_no", no, "name", f.name().trim(), "category", f.category(), "branch_id", f.branchId(), "department_id", f.departmentId(), "location", blank(f.location()), "custodian_id", f.custodianId(), "serial_no", blank(f.serialNo()), "maker", blank(f.maker()),
                "supplier_name", blank(f.supplierName()), "bought_on", f.boughtOn(), "cost", cost, "residual", residual, "life_months", f.lifeMonths(), "depreciated", old, "depreciated_to", to, "service_every_days", f.serviceEveryDays(),
                "next_service_on", f.nextServiceOn() != null ? f.nextServiceOn() : f.serviceEveryDays() == null ? null : today.plusDays(f.serviceEveryDays()), "warranty_until", f.warrantyUntil(), "notes", blank(f.notes()), "status", "IN_USE"));
        if (cost.signum() > 0 && "PAID".equals(how)) {
            Row m = money.resolve(f.moneyAccountId(), "BANK_TRANSFER", f.branchId());
            posting.post(Journal.of(f.boughtOn(), "ASSET", id, "BOUGHT", no, "Bought " + f.name().trim()).dr(SystemAccount.FIXED_ASSETS, f.branchId(), cost, f.name().trim()).cr(m.lng("glAccountId"), m.lng("branchId"), cost, "Asset " + no));
        } else if (cost.signum() > 0 && "OWNED".equals(how)) {
            Journal j = Journal.of(today, "ASSET", id, "OPENING", no, "Brought in " + f.name().trim()).dr(SystemAccount.FIXED_ASSETS, f.branchId(), cost, f.name().trim());
            if (old.signum() > 0) j.cr(SystemAccount.ACCUMULATED_DEPRECIATION, f.branchId(), old, "Written off before");
            if (cost.compareTo(old) > 0) j.cr(SystemAccount.OPENING_EQUITY, f.branchId(), cost.subtract(old), "Asset " + no);
            posting.post(j);
        }
        event(id, "ADDED", "Added " + f.name().trim() + (blank(f.location()) == null ? "" : ", kept in " + f.location().trim()), cost);
        audit.record("ASSET_ADDED", "ASSET", id, staff.actor() + " added asset " + no + ", " + f.name().trim(), f.branchId(), null);
        return new DocRef(id, no);
    }

    @Transactional
    public void edit(long id, EditForm f) {
        Row a = held(id);
        Tables.update(db, "assets", id, map("name", f.name().trim(), "category", f.category(), "serial_no", blank(f.serialNo()), "maker", blank(f.maker()), "supplier_name", blank(f.supplierName()), "service_every_days", f.serviceEveryDays(), "next_service_on", f.nextServiceOn(),
                "warranty_until", f.warrantyUntil(), "notes", blank(f.notes())));
        List<String> what = new ArrayList<>();
        if (!a.str("name").equals(f.name().trim())) what.add("name from " + a.str("name") + " to " + f.name().trim());
        if (!Objects.equals(a.str("serialNo"), blank(f.serialNo()))) what.add("serial number from " + a.str("serialNo") + " to " + blank(f.serialNo()));
        event(id, "EDITED", what.isEmpty() ? "Details changed" : "Changed " + String.join(" and ", what), null);
        audit.record("ASSET_EDITED", "ASSET", id, staff.actor() + " changed asset " + a.str("assetNo"), a.lng("branchId"), map("before", a));
    }

    @Transactional
    public void move(long id, MoveForm f) {
        Row a = held(id);
        place(f.branchId(), f.departmentId(), f.custodianId());
        long from = a.lng("branchId");
        Tables.update(db, "assets", id, map("branch_id", f.branchId(), "department_id", f.departmentId(), "location", blank(f.location()), "custodian_id", f.custodianId()));
        if (from != f.branchId() && a.dec("cost").signum() > 0 && inAccounts(id)) {
            BigDecimal off = a.dec("depreciated");
            long n = db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId AND source_type = 'ASSET' AND source_id = :id", map("id", id));
            Journal j = Journal.of(staff.today(), "ASSET", id, "MOVED-" + n, a.str("assetNo"), a.str("name") + " moved to another branch").dr(SystemAccount.FIXED_ASSETS, f.branchId(), a.dec("cost"), a.str("name")).cr(SystemAccount.FIXED_ASSETS, from, a.dec("cost"), a.str("name"));
            if (off.signum() > 0) j.dr(SystemAccount.ACCUMULATED_DEPRECIATION, from, off, a.str("name")).cr(SystemAccount.ACCUMULATED_DEPRECIATION, f.branchId(), off, a.str("name"));
            posting.post(j);
        }
        Row now = find(id, false);
        event(id, "MOVED", "Moved from " + where(a) + " to " + where(now) + (blank(f.reason()) == null ? "" : ": " + f.reason().trim()), null);
        audit.record("ASSET_MOVED", "ASSET", id, staff.actor() + " moved " + a.str("assetNo") + " to " + where(now), f.branchId(), null);
    }

    private boolean inAccounts(long id) {
        return db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId AND source_type = 'ASSET' AND source_id = :id AND source_event IN ('BOUGHT','OPENING')", map("id", id)) > 0;
    }

    private static String where(Row a) {
        List<String> l = new ArrayList<>(List.of(a.str("branchName")));
        for (String k : List.of("departmentName", "location", "custodianName")) if (a.str(k) != null) l.add(a.str(k));
        return String.join(", ", l);
    }

    @Transactional
    public void service(long id, ServiceForm f) {
        Row a = held(id);
        if (f.on().isAfter(staff.today())) throw ApiException.rule("DATE", "The service date cannot be in the future.");
        LocalDate next = f.nextServiceOn() != null ? f.nextServiceOn() : a.get("serviceEveryDays") == null ? null : f.on().plusDays(a.integer("serviceEveryDays"));
        Tables.update(db, "assets", id, map("next_service_on", next, "status", "REPAIR".equals(a.str("status")) ? "IN_USE" : a.str("status")));
        event(id, "SERVICED", "Serviced on " + f.on() + ": " + f.details().trim(), f.cost() == null ? null : Money.of(f.cost()));
        audit.record("ASSET_SERVICED", "ASSET", id, staff.actor() + " recorded a service of " + a.str("assetNo"), a.lng("branchId"), null);
    }

    @Transactional
    public void status(long id, StatusForm f) {
        Row a = held(id);
        Tables.update(db, "assets", id, map("status", f.status()));
        event(id, "STATUS", "Now " + f.status().toLowerCase().replace('_', ' ') + ": " + f.reason().trim(), null);
        audit.record("ASSET_STATUS", "ASSET", id, staff.actor() + " marked " + a.str("assetNo") + " " + f.status().toLowerCase().replace('_', ' '), a.lng("branchId"), null);
    }

    @Transactional
    public void dispose(long id, DisposeForm f) {
        Row a = held(id);
        if (f.on().isAfter(staff.today()) || f.on().isBefore(a.date("boughtOn"))) throw ApiException.rule("DATE", "Choose a date between the purchase and today.");
        BigDecimal got = f.lost() || f.proceeds() == null ? Money.ZERO : Money.of(f.proceeds()), cost = a.dec("cost"), off = a.dec("depreciated"), result = got.add(off).subtract(cost);
        long b = a.lng("branchId");
        Row m = got.signum() > 0 ? money.resolve(f.moneyAccountId(), "BANK_TRANSFER", b) : null;
        if (inAccounts(id)) {
            Journal j = Journal.of(f.on(), "ASSET", id, "DISPOSED", a.str("assetNo"), a.str("name") + (f.lost() ? " lost" : " disposed of")).cr(SystemAccount.FIXED_ASSETS, b, cost, a.str("name"));
            if (off.signum() > 0) j.dr(SystemAccount.ACCUMULATED_DEPRECIATION, b, off, a.str("name"));
            if (m != null) j.dr(m.lng("glAccountId"), m.lng("branchId"), got, "Sale of " + a.str("assetNo"));
            if (result.signum() > 0) j.cr(SystemAccount.ASSET_DISPOSALS, b, result, "Gain on " + a.str("assetNo"));
            if (result.signum() < 0) j.dr(SystemAccount.ASSET_DISPOSALS, b, result.negate(), "Loss on " + a.str("assetNo"));
            posting.post(j);
        } else if (m != null) {
            posting.post(Journal.of(f.on(), "ASSET", id, "DISPOSED", a.str("assetNo"), a.str("name") + " disposed of").dr(m.lng("glAccountId"), m.lng("branchId"), got, "Sale of " + a.str("assetNo")).cr(SystemAccount.ASSET_DISPOSALS, b, got, "Sale of " + a.str("assetNo")));
        }
        Tables.update(db, "assets", id, map("status", f.lost() ? "LOST" : "DISPOSED"));
        event(id, f.lost() ? "LOST" : "DISPOSED", (f.lost() ? "Reported lost: " : "Disposed of: ") + f.reason().trim(), got);
        audit.record(f.lost() ? "ASSET_LOST" : "ASSET_DISPOSED", "ASSET", id, staff.actor() + (f.lost() ? " reported " : " disposed of ") + a.str("assetNo") + (f.lost() ? " lost: " : ": ") + f.reason().trim(), b, null);
    }

    /**
     * Writes off each asset in equal parts over its life, up to the end of the month given. Only assets whose cost is in the accounts
     * are written off there. Running it twice for a month changes nothing.
     */
    @Transactional
    public Map<String, Object> depreciate(LocalDate month) {
        LocalDate end = YearMonth.from(month).atEndOfMonth(), today = staff.today();
        if (YearMonth.from(month).isAfter(YearMonth.from(today))) throw ApiException.rule("MONTH", "That month has not started.");
        LocalDate date = end.isAfter(today) ? today : end;
        Map<Long, BigDecimal> post = new TreeMap<>();
        int n = 0;
        BigDecimal all = Money.ZERO;
        for (Row a : db.list("SELECT a.*, EXISTS (SELECT 1 FROM journal_entries j WHERE j.tenant_id = a.tenant_id AND j.source_type = 'ASSET' AND j.source_id = a.id AND j.source_event IN ('BOUGHT','OPENING')) AS posted FROM assets a WHERE a.tenant_id = :tenantId"
                + " AND a.life_months IS NOT NULL AND a.status NOT IN ('DISPOSED','LOST') AND a.bought_on <= :end AND (a.depreciated_to IS NULL OR a.depreciated_to < :end)" + BranchScope.clause("a.branch_id") + " ORDER BY a.id FOR UPDATE OF a", BranchScope.params(map("end", end)))) {
            YearMonth first = a.date("depreciatedTo") == null ? YearMonth.from(a.date("boughtOn")) : YearMonth.from(a.date("depreciatedTo")).plusMonths(1);
            long months = ChronoUnit.MONTHS.between(first, YearMonth.from(end)) + 1;
            BigDecimal left = a.dec("cost").subtract(a.dec("residual")).subtract(a.dec("depreciated")), each = a.dec("cost").subtract(a.dec("residual")).divide(BigDecimal.valueOf(a.integer("lifeMonths")), 6, RoundingMode.HALF_UP);
            // The last month takes what rounding left over, so the total is exactly the cost less what it is worth at the end.
            boolean last = ChronoUnit.MONTHS.between(YearMonth.from(a.date("boughtOn")), YearMonth.from(end)) + 1 >= a.integer("lifeMonths");
            BigDecimal v = last ? left : Money.of(each.multiply(BigDecimal.valueOf(months))).min(left);
            Tables.update(db, "assets", a.lng("id"), map("depreciated", a.dec("depreciated").add(v.max(Money.ZERO)), "depreciated_to", end));
            if (v.signum() <= 0) continue;
            n++;
            all = all.add(v);
            event(a.lng("id"), "WRITTEN_OFF", "Value written off to " + end, v);
            if (a.bool("posted")) post.merge(a.lng("branchId"), v, BigDecimal::add);
        }
        long key = end.getYear() * 100L + end.getMonthValue();
        for (var e : post.entrySet()) {
            long run = db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId AND source_type = 'DEPRECIATION' AND source_id = :k", map("k", key));
            posting.post(Journal.of(date, "DEPRECIATION", key, "B" + e.getKey() + "-" + run, "DEP-" + key, "Depreciation to " + end).dr(SystemAccount.DEPRECIATION, e.getKey(), e.getValue(), "Depreciation").cr(SystemAccount.ACCUMULATED_DEPRECIATION, e.getKey(), e.getValue(), "Depreciation"));
        }
        if (n > 0) audit.record("DEPRECIATION", "ASSET", null, staff.actor() + " wrote off " + all.toPlainString() + " on " + n + " assets to " + end);
        return map("assets", n, "amount", all, "to", end);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
