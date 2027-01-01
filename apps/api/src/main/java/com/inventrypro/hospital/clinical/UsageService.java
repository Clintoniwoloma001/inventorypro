package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.inventory.StockLedger;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gauze, gloves, reagents: what a ward, theatre, laboratory or department really used, for whom, and by whom. */
@Service
@RequiredArgsConstructor
public class UsageService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final OrgSettings settings;
    private final StoreService stores;
    private final StockLedger ledger;
    private final PostingService posting;
    private final Numbers numbers;
    private final AuditService audit;

    static final List<String> WASTE = List.of("WASTAGE", "SPILLAGE", "DAMAGED", "EXPIRED"), FOR_PATIENT = List.of("PATIENT_CARE", "PROCEDURE", "LAB_TEST");

    public record UseLine(@NotNull Long productId, @NotNull @Positive BigDecimal quantity, @Size(max = 60) String batchNo, BigDecimal expectedQuantity) {}

    public record UseForm(@NotNull Long warehouseId, @NotNull @Pattern(regexp = "PATIENT_CARE|PROCEDURE|LAB_TEST|REPEAT_TEST|FAILED_TEST|QUALITY_CONTROL|DEPARTMENT|WASTAGE|SPILLAGE|DAMAGED|EXPIRED") String purpose, Long patientId, Long procedureId, Long labItemId, @Size(max = 500) String notes,
                          @NotEmpty @Size(max = 60) List<@Valid UseLine> lines) {}

    /** Takes the items off the store's balance once, now, with the person signed in as the one who used them. */
    @Transactional
    public DocRef use(UseForm f) {
        Row store = clinic.store(f.warehouseId());
        settings.tradingWarehouse(f.warehouseId());
        String notes = Clinic.text(f.notes());
        if (WASTE.contains(f.purpose()) && (notes == null || notes.length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Say what happened.");
        Long patient = f.patientId(), encounter = null, admission = null;
        if (f.procedureId() != null) {
            Row r = db.require("Procedure", "SELECT patient_id, encounter_id, admission_id FROM procedures WHERE tenant_id = :tenantId AND id = :id", map("id", f.procedureId()));
            patient = r.lng("patientId");
        } else if ("PROCEDURE".equals(f.purpose())) throw ApiException.rule("PROCEDURE", "Choose the operation these were used for.");
        if (f.labItemId() != null) patient = db.require("Test", "SELECT patient_id FROM lab_items WHERE tenant_id = :tenantId AND id = :id", map("id", f.labItemId())).lng("patientId");
        if ("PATIENT_CARE".equals(f.purpose()) && patient == null) throw ApiException.rule("PATIENT", "Choose the patient these were used for.");
        if (patient != null) {
            Row p = clinic.patient(patient);
            encounter = p.lng("encounterId");
            admission = p.lng("admissionId");
        }
        LocalDate today = settings.today();
        ledger.lock(f.lines().stream().map(l -> new StockLedger.Key(l.productId(), f.warehouseId())).toList());
        String no = numbers.next(DocType.STOCK_USAGE);
        boolean waste = WASTE.contains(f.purpose()), forPatient = FOR_PATIENT.contains(f.purpose());
        record Take(Row item, String batch, BigDecimal quantity, BigDecimal expected) {}
        List<Take> takes = new ArrayList<>();
        for (UseLine l : f.lines()) {
            Row item = stores.item(l.productId());
            BigDecimal q = StoreService.quantity(item, l.quantity(), false);
            Map<String, BigDecimal> from;
            if (waste && item.bool("trackBatch")) {
                // Expired stock may be written off, so the batch is named rather than chosen.
                from = new LinkedHashMap<>();
                from.put(StoreService.batch(item, l.batchNo()), q);
            } else from = stores.allocate(item, q, l.batchNo(), f.warehouseId(), today);
            BigDecimal expected = l.expectedQuantity();
            for (var e : from.entrySet()) {
                takes.add(new Take(item, e.getKey() == null || e.getKey().isEmpty() ? null : e.getKey(), e.getValue(), expected));
                expected = null;
            }
        }
        // The document is permanent, so its value is worked out before it is written: stock moves first under the number it will carry.
        long id = db.count("SELECT nextval(pg_get_serial_sequence('stock_usages', 'id')) WHERE :tenantId IS NOT NULL", map());
        BigDecimal total = Money.ZERO;
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> what = new ArrayList<>();
        int n = 1;
        for (Take t : takes) {
            long line = db.count("SELECT nextval(pg_get_serial_sequence('stock_usage_lines', 'id')) WHERE :tenantId IS NOT NULL", map());
            BigDecimal value = ledger.issue(waste ? "WASTAGE" : forPatient ? "PATIENT_USE" : "DEPARTMENT_USE", t.item().lng("id"), f.warehouseId(), t.quantity(), today, new StockLedger.Source("STOCK_USAGE", id, line, no), null, t.batch(), f.purpose());
            rows.add(map("id", line, "usage_id", id, "line_no", n++, "product_id", t.item().lng("id"), "product_name", t.item().str("name"), "unit_code", t.item().str("unitCode"), "batch_no", t.batch(), "quantity", t.quantity(), "expected_quantity", t.expected(), "value", value));
            total = total.add(value);
            what.add(StoreService.plain(t.quantity()) + " " + t.item().str("unitCode") + " " + t.item().str("name"));
        }
        db.insert("stock_usages", map("id", id, "usage_no", no, "warehouse_id", f.warehouseId(), "branch_id", store.lng("branchId"), "department_id", store.lng("departmentId"), "ward_id", store.lng("wardId"), "purpose", f.purpose(), "patient_id", patient, "encounter_id", encounter, "admission_id", admission,
                "procedure_id", f.procedureId(), "lab_item_id", f.labItemId(), "notes", notes, "total_value", total, "used_on", today, "used_by", Principals.userIdOrNull(), "used_by_name", staff.actor(), "created_at", Clock.now()));
        rows.forEach(r -> db.insert("stock_usage_lines", r));
        if (total.signum() > 0) {
            SystemAccount a = waste ? SystemAccount.STOCK_LOSS : forPatient ? SystemAccount.COGS : SystemAccount.INTERNAL_USE;
            posting.post(Journal.of(today, "STOCK_USAGE", id, "POSTED", no, "Items used " + no).dr(a, store.lng("branchId"), total, "Used in " + store.str("name")).cr(SystemAccount.INVENTORY, store.lng("branchId"), total, "Items used"));
        }
        audit.record("ITEMS_USED", "STOCK_USAGE", id, Clinic.cut(staff.actor() + " used in " + store.str("name") + " (" + f.purpose().toLowerCase().replace('_', ' ') + "): " + String.join(", ", what) + ". " + no, 500), store.lng("branchId"), null);
        return new DocRef(id, no);
    }

    private static final String LIST = """
             \nFROM stock_usage_lines l JOIN stock_usages u ON u.tenant_id = l.tenant_id AND u.id = l.usage_id JOIN warehouses w ON w.tenant_id = u.tenant_id AND w.id = u.warehouse_id LEFT JOIN departments d ON d.tenant_id = u.tenant_id AND d.id = u.department_id
              LEFT JOIN wards k ON k.tenant_id = u.tenant_id AND k.id = u.ward_id LEFT JOIN patients p ON p.tenant_id = u.tenant_id AND p.id = u.patient_id LEFT JOIN procedures r ON r.tenant_id = u.tenant_id AND r.id = u.procedure_id LEFT JOIN lab_items i ON i.tenant_id = u.tenant_id AND i.id = u.lab_item_id
             WHERE l.tenant_id = :tenantId AND u.used_on BETWEEN :from AND :to AND (CAST(:w AS bigint) IS NULL OR u.warehouse_id = :w) AND (CAST(:p AS bigint) IS NULL OR l.product_id = :p) AND (CAST(:patient AS bigint) IS NULL OR u.patient_id = :patient) AND (:all OR u.warehouse_id IN (:stores))""";

    private Map<String, Object> scope(LocalDate from, LocalDate to, Long warehouseId, Long productId, Long patientId) {
        LocalDate today = staff.today();
        List<Long> mine = clinic.stores().stream().map(s -> s.lng("id")).toList();
        return map("from", from == null ? today.minusDays(29) : from, "to", to == null ? today : to, "w", warehouseId, "p", productId, "patient", patientId, "all", Principals.can("clinical.analytics") || Principals.can("hospital.reports.view"), "stores", mine.isEmpty() ? List.of(0L) : mine);
    }

    @Transactional(readOnly = true)
    public List<Row> recent(LocalDate from, LocalDate to, Long warehouseId, Long productId, Long patientId) {
        return db.list("SELECT l.id, u.id AS usage_id, u.usage_no, u.created_at, u.used_on, u.purpose, u.notes, u.used_by_name, w.name AS store_name, d.name AS department_name, k.name AS ward_name, p.patient_no, p.full_name AS patient_name, r.name AS procedure_name, i.test_name, l.product_id, l.product_name, l.unit_code, l.batch_no, l.quantity, l.expected_quantity, l.value"
                + LIST + " ORDER BY u.id DESC, l.line_no LIMIT 500", scope(from, to, warehouseId, productId, patientId));
    }

    /** Where each item goes: by item, by place, by purpose, by person, and used against expected. */
    @Transactional(readOnly = true)
    public Map<String, Object> analysis(LocalDate from, LocalDate to, Long warehouseId, Long productId) {
        Map<String, Object> s = scope(from, to, warehouseId, productId, null);
        String sums = "SUM(l.quantity) AS quantity, SUM(l.value) AS value, COUNT(DISTINCT u.id) AS times";
        return map("from", s.get("from"), "to", s.get("to"),
                "items", db.list("SELECT l.product_id, l.product_name, l.unit_code, " + sums + ", COUNT(DISTINCT u.patient_id) AS patients, SUM(l.quantity) FILTER (WHERE u.purpose IN ('WASTAGE','SPILLAGE','DAMAGED','EXPIRED')) AS wasted" + LIST + " GROUP BY l.product_id, l.product_name, l.unit_code ORDER BY value DESC LIMIT 100", s),
                "places", db.list("SELECT u.warehouse_id, w.name AS store_name, COALESCE(k.kind, 'DEPARTMENT') AS kind, l.product_id, l.product_name, l.unit_code, " + sums + LIST + " GROUP BY u.warehouse_id, w.name, k.kind, l.product_id, l.product_name, l.unit_code ORDER BY value DESC LIMIT 300", s),
                "purposes", db.list("SELECT u.purpose, " + sums + LIST + " GROUP BY u.purpose ORDER BY value DESC", s),
                "people", db.list("SELECT u.used_by_name, " + sums + LIST + " GROUP BY u.used_by_name ORDER BY value DESC LIMIT 50", s),
                "days", db.list("SELECT u.used_on AS day, " + sums + LIST + " GROUP BY u.used_on ORDER BY u.used_on", s),
                "expected", db.list("SELECT COALESCE(r.name, i.test_name) AS name, l.product_name, l.unit_code, COUNT(*) AS times, SUM(l.expected_quantity) AS expected, SUM(l.quantity) AS used, SUM(l.quantity) - SUM(l.expected_quantity) AS difference" + LIST + " AND l.expected_quantity IS NOT NULL GROUP BY COALESCE(r.name, i.test_name), l.product_name, l.unit_code ORDER BY ABS(SUM(l.quantity) - SUM(l.expected_quantity)) DESC LIMIT 100", s));
    }

    // ------------------------------------------------------------------ what a test or operation is expected to use

    public record ProfileLine(@NotNull Long productId, @NotNull @Positive BigDecimal quantity) {}

    public record ProfileForm(Long labTestId, @Size(max = 200) String procedureName, @NotNull @Size(max = 40) List<@Valid ProfileLine> lines) {}

    @Transactional(readOnly = true)
    public List<Row> expected(Long labTestId, String procedureName) {
        return db.list("""
                \nSELECT x.id, x.kind, x.lab_test_id, x.procedure_name, x.product_id, x.quantity, p.name AS product_name, u.code AS unit_code, t.name AS test_name FROM usage_profiles x JOIN products p ON p.tenant_id = x.tenant_id AND p.id = x.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN lab_tests t ON t.tenant_id = x.tenant_id AND t.id = x.lab_test_id WHERE x.tenant_id = :tenantId AND (CAST(:t AS bigint) IS NULL OR x.lab_test_id = :t) AND (CAST(:n AS text) IS NULL OR lower(x.procedure_name) = lower(:n)) ORDER BY COALESCE(t.name, x.procedure_name), p.name""", map("t", labTestId, "n", Clinic.text(procedureName)));
    }

    @Transactional
    public void profile(ProfileForm f) {
        String name = Clinic.text(f.procedureName());
        if ((f.labTestId() == null) == (name == null)) throw ApiException.badRequest("PROFILE", "Choose a test or name an operation.");
        db.update("DELETE FROM usage_profiles WHERE tenant_id = :tenantId AND (lab_test_id = :t OR lower(procedure_name) = lower(:n))", map("t", f.labTestId(), "n", name));
        for (ProfileLine l : f.lines()) {
            Row item = stores.item(l.productId());
            db.insertDoc("usage_profiles", map("kind", name == null ? "LAB_TEST" : "PROCEDURE", "lab_test_id", f.labTestId(), "procedure_name", name, "product_id", item.lng("id"), "quantity", l.quantity()));
        }
        audit.record("USAGE_PROFILE", "USAGE_PROFILE", f.labTestId(), "Saved what " + (name == null ? "a laboratory test" : name) + " is expected to use");
    }
}
