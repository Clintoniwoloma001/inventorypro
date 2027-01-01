package com.inventrypro.hospital.transfer;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.catalog.ProductService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.AttachmentService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bills, stock and files from the system a hospital used before, put where the hospital works with them: the accounts, the store
 * and the patient's chart. All of it stays marked with the name of that system, and sending the same thing again adds nothing.
 */
@Service
@RequiredArgsConstructor
public class OldSystemService {
    /** Each bill writes to the books, so they go in a part at a time: the page asks again until none is left. */
    private static final int AT_ONCE = 60;

    private final TenantDb db;
    private final PostingService posting;
    private final Numbers numbers;
    private final OrgSettings settings;
    private final StoreService store;
    private final ProductService products;
    private final AttachmentService attachments;
    private final AuditService audit;
    private final Staff staff;

    public record Source(@NotBlank @Size(max = 80) String source) {}

    public record OldItem(@NotBlank @Size(max = 180) String name, @Size(max = 100) String category, @Size(max = 20) String unit, @DecimalMin("0") BigDecimal quantity, LocalDate expiryDate, @Size(max = 60) String batchNo,
                          @DecimalMin("0") BigDecimal cost, @DecimalMin("0") BigDecimal price, @Size(max = 300) String note) {}

    public record Items(@NotBlank @Size(max = 80) String source, Long warehouseId, boolean checkOnly, @NotEmpty @Size(max = 300) List<@Valid OldItem> items) {}

    // ------------------------------------------------------------------ bills

    /** The last version of every bill held in the patients' old history. An estimate or a bill cancelled there is not money owed, so it stays history. */
    private static final String OLD_BILLS = """
            (SELECT DISTINCT ON (r.source, r.source_ref) r.source, r.source_ref, r.patient_id, r.happened_at, r.title, r.details, r.recorded_by, r.state, r.amount, COALESCE(r.balance, r.amount) AS balance,
                    r.title ~* '^(provisional|estimate|quotation|pro.?forma)' OR COALESCE(r.state, '') ~* '(cancel|void|provisional|trash)' AS estimate
               FROM previous_records r WHERE r.tenant_id = :tenantId AND r.kind = 'BILL' ORDER BY r.source, r.source_ref, r.version_no DESC) o""";
    private static final String USABLE = "NOT o.estimate AND o.amount >= 0 AND o.balance BETWEEN 0 AND o.amount AND o.happened_at IS NOT NULL";

    @Transactional(readOnly = true)
    public List<Row> bills() {
        return db.list("SELECT o.source, COUNT(*) AS found, COALESCE(SUM(o.amount), 0) AS found_total, COUNT(*) FILTER (WHERE o.estimate) AS estimates, COALESCE(SUM(o.amount) FILTER (WHERE o.estimate), 0) AS estimates_total,"
                + " COUNT(*) FILTER (WHERE NOT o.estimate AND (" + USABLE + ") IS NOT TRUE) AS unclear, COUNT(b.id) AS brought, COALESCE(SUM(b.total), 0) AS brought_total, COALESCE(SUM(b.total - b.paid) FILTER (WHERE b.status <> 'CANCELLED'), 0) AS owed,"
                + " COUNT(*) FILTER (WHERE b.id IS NULL AND " + USABLE + ") AS remaining, COALESCE(SUM(o.amount) FILTER (WHERE b.id IS NULL AND " + USABLE + "), 0) AS remaining_total, MIN(o.happened_at) AS first_at, MAX(o.happened_at) AS last_at"
                + " FROM " + OLD_BILLS + " LEFT JOIN patient_bills b ON b.tenant_id = :tenantId AND b.imported_from = o.source AND b.imported_ref = o.source_ref GROUP BY o.source ORDER BY o.source");
    }

    /**
     * Puts the next old bills into the accounts on the day they were made there. What was still owed is owed here. What the old system
     * says was paid is money from before these books began, so it goes against opening balances and not into today's cash.
     */
    @Transactional
    public Row bringBills(String from) {
        String source = from.trim();
        // One person at a time, so that two clicks cannot put the same bills in twice.
        db.list("SELECT id FROM patient_imports WHERE tenant_id = :tenantId AND source = :s ORDER BY id FOR UPDATE", map("s", source));
        List<Row> next = db.list("SELECT o.*, p.patient_no, p.full_name FROM " + OLD_BILLS + " JOIN patients p ON p.tenant_id = :tenantId AND p.id = o.patient_id WHERE o.source = :s AND " + USABLE
                + " AND NOT EXISTS (SELECT 1 FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.imported_from = o.source AND b.imported_ref = o.source_ref) ORDER BY o.happened_at, o.source_ref LIMIT " + AT_ONCE, map("s", source));
        long branch = settings.defaultBranchId();
        BigDecimal sum = Money.ZERO;
        for (Row o : next) {
            BigDecimal total = Money.of(o.dec("amount")), owed = Money.of(o.dec("balance")), paid = total.subtract(owed);
            LocalDate on = LocalDate.ofInstant(o.instant("happenedAt"), ZoneOffset.UTC);
            String no = number(o.str("title")), name = o.str("patientNo");
            long id = db.insertDoc("patient_bills", map("bill_no", no, "patient_id", o.lng("patientId"), "patient_no", name, "patient_name", o.str("fullName"), "branch_id", branch, "payer", "PATIENT", "subtotal", total, "total", total, "paid", paid,
                    "status", owed.signum() == 0 ? "PAID" : paid.signum() == 0 ? "OPEN" : "PART_PAID", "billed_on", on, "notes", "Imported from " + source, "created_by_name", cut(o.str("recordedBy") == null ? source : o.str("recordedBy"), 160),
                    "imported_from", source, "imported_ref", o.str("sourceRef")));
            String first = o.str("details") == null ? "" : o.str("details").lines().findFirst().orElse("");
            String what = first.contains(":") ? first.substring(0, first.lastIndexOf(':')).trim() : first.trim();
            db.insert("patient_bill_lines", map("bill_id", id, "line_no", 1, "description", cut(what.isEmpty() ? "Bill from " + source : what, 200), "quantity", BigDecimal.ONE, "unit_price", total, "list_price", total, "amount", total));
            if (total.signum() > 0) {
                Journal j = Journal.of(on, "PATIENT_BILL", id, "POSTED", no, "Bill to " + name + ", imported from " + source);
                if (owed.signum() > 0) j.dr(SystemAccount.ACCOUNTS_RECEIVABLE, branch, owed, "Patient bill " + no);
                if (paid.signum() > 0) j.dr(SystemAccount.OPENING_EQUITY, branch, paid, "Paid in " + source);
                posting.post(j.cr(SystemAccount.SALES_REVENUE, branch, total, "Patient bill " + no));
            }
            sum = sum.add(total);
        }
        if (!next.isEmpty()) audit.record("OLD_BILLS_IMPORTED", "PATIENT_IMPORT", null, staff.actor() + " put " + next.size() + " bills from " + source + " worth " + sum + " into the accounts", branch, null);
        Row now = bills().stream().filter(r -> source.equals(r.str("source"))).findFirst().orElseThrow(() -> ApiException.notFound("Bills from " + source));
        return now.with("added", next.size());
    }

    /** The number it had there, so that staff and patients still know it. A new one only if that is taken or cannot be used. */
    private String number(String title) {
        String t = title == null ? "" : title.trim(), no = t.substring(t.lastIndexOf(' ') + 1);
        boolean usable = no.matches("[A-Za-z0-9/_.-]{3,30}") && no.matches(".*\\d.*") && db.count("SELECT COUNT(*) FROM patient_bills WHERE tenant_id = :tenantId AND bill_no = :n", map("n", no)) == 0;
        return usable ? no : numbers.next(DocType.PATIENT_BILL);
    }

    // ------------------------------------------------------------------ medicines and other stock

    /** A list of items. One already here by name is left exactly as it is, its stock included. Quantities are opening stock in the chosen store. */
    @Transactional
    public Map<String, Object> items(Items f) {
        String source = f.source().trim();
        boolean stocked = f.items().stream().anyMatch(i -> i.quantity() != null && i.quantity().signum() > 0);
        if (stocked && f.warehouseId() == null && !f.checkOnly()) throw ApiException.badRequest("STORE", "Choose the store that holds the quantities in this list.");
        Map<String, Long> here = new HashMap<>(), categories = new HashMap<>(), units = new HashMap<>();
        db.list("SELECT id, name FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL").forEach(p -> here.put(key(p.str("name")), p.lng("id")));
        db.list("SELECT id, name FROM product_categories WHERE tenant_id = :tenantId").forEach(c -> categories.put(key(c.str("name")), c.lng("id")));
        db.list("SELECT id, code, name FROM units WHERE tenant_id = :tenantId").forEach(u -> {
            units.put(key(u.str("name")), u.lng("id"));
            units.put(key(u.str("code")), u.lng("id"));
        });
        LocalDate today = settings.today();
        List<Map<String, Object>> out = new ArrayList<>();
        List<StoreService.Line> opening = new ArrayList<>();
        int added = 0, known = 0, unpriced = 0, undated = 0, expired = 0;
        for (OldItem i : f.items()) {
            String name = i.name().trim().replaceAll("\\s+", " ");
            if (here.containsKey(key(name))) {
                known++;
                out.add(map("name", name, "result", "KNOWN"));
                continue;
            }
            boolean holds = i.quantity() != null && i.quantity().signum() > 0;
            boolean noPrice = i.price() == null || i.price().signum() == 0;
            if (noPrice) unpriced++;
            if (holds && i.expiryDate() == null) undated++;
            if (holds && i.expiryDate() != null && i.expiryDate().isBefore(today)) expired++;
            added++;
            out.add(map("name", name, "result", "ADDED", "quantity", i.quantity(), "expiryDate", i.expiryDate()));
            here.put(key(name), 0L);
            if (f.checkOnly()) continue;
            String group = i.category() == null || i.category().isBlank() ? "Pharmaceuticals" : i.category().trim();
            Long category = categories.get(key(group));
            if (category == null) {
                category = products.saveCategory(null, new ProductService.CategoryForm(group, null)).lng("id");
                store.setSupplyType(category, key(group).contains("consum") ? "MEDICAL_CONSUMABLES" : key(group).matches(".*(drug|medic|pharm).*") ? "PHARMACEUTICALS" : "GENERAL");
                categories.put(key(group), category);
            }
            Long unit = units.get(key(i.unit() == null ? "" : i.unit()));
            if (unit == null) unit = units.getOrDefault("pcs", units.values().iterator().next());
            BigDecimal cost = i.cost() == null ? BigDecimal.ZERO : i.cost();
            String note = "Imported from " + source + (i.note() == null || i.note().isBlank() ? "" : ". " + i.note().trim());
            long id = store.saveItem(null, new StoreService.ItemForm(null, null, name, note, category, null, unit, cost, null, null, null, true, i.price())).lng("id");
            db.update("UPDATE products SET imported_from = :s WHERE tenant_id = :tenantId AND id = :id", map("s", source, "id", id));
            here.put(key(name), id);
            if (holds) opening.add(new StoreService.Line(id, i.quantity(), cost, i.batchNo() == null || i.batchNo().isBlank() ? "OLD-STOCK" : i.batchNo().trim(), i.expiryDate()));
        }
        if (!opening.isEmpty()) store.opening(new StoreService.OpeningForm(f.warehouseId(), opening, "Stock held in " + source));
        if (!f.checkOnly() && added > 0) audit.record("OLD_ITEMS_IMPORTED", "PRODUCT", null, staff.actor() + " brought in " + added + " items from " + source + ", " + opening.size() + " with stock");
        return map("added", added, "known", known, "unpriced", unpriced, "undated", undated, "expired", expired, "stocked", f.items().stream().filter(i -> i.quantity() != null && i.quantity().signum() > 0).count(), "items", out);
    }

    // ------------------------------------------------------------------ files

    /** A result, scan or letter from the old system, on the chart of the patient it belongs to there. Returns whether it is new here. */
    @Transactional
    public Map<String, Object> file(String source, String patientRef, String ref, String title, LocalDate on, String name, byte[] bytes) {
        Row p = db.one("SELECT l.patient_id FROM patient_import_links l JOIN patients p ON p.tenant_id = l.tenant_id AND p.id = l.patient_id WHERE l.tenant_id = :tenantId AND l.source = :s AND (l.source_ref = :r OR upper(p.patient_no) = upper(:r)) ORDER BY (l.source_ref = :r) DESC LIMIT 1", map("s", source.trim(), "r", patientRef.trim()))
                .orElseThrow(() -> ApiException.rule("PATIENT_NOT_HERE", "The patient this file belongs to has not been brought in."));
        if (held(source, ref)) return map("added", false);
        long id = attachments.add("PATIENT", p.lng("patientId"), title, null, name, bytes);
        db.update("UPDATE hospital_documents SET imported_from = :s, imported_ref = :r, created_at = COALESCE(:on, created_at), updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", source.trim(), "r", ref.trim(), "on", on == null ? null : on.atStartOfDay(), "now", Clock.now(), "id", id));
        return map("added", true);
    }

    @Transactional(readOnly = true)
    public List<String> files(String source) {
        return db.list("SELECT imported_ref FROM hospital_documents WHERE tenant_id = :tenantId AND imported_from = :s", map("s", source.trim())).stream().map(r -> r.str("importedRef")).toList();
    }

    private boolean held(String source, String ref) {
        return db.count("SELECT COUNT(*) FROM hospital_documents WHERE tenant_id = :tenantId AND imported_from = :s AND imported_ref = :r", map("s", source.trim(), "r", ref.trim())) > 0;
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9.%/+]", "");
    }

    private static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }
}
