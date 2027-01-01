package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.StockLedger;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.security.RequestInfo;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Drugs and consumables leaving the store, always to somebody: a patient, by hospital ID and name, or a department, by the
 * member of staff who collected them.
 *
 * <p>Every item given to a patient carries its next refill date. Giving the same item to the same patient before that date
 * needs a written reason and a permission of its own, and alerts whoever reviews the activity log. The records can never be
 * edited or deleted (the database refuses it); a mistake is put right with a return, which is a record of its own.
 */
@Service
@RequiredArgsConstructor
public class DispensingService {
    private final TenantDb db;
    private final ReceiptService receipts;
    private final StoreService stores;
    private final StockLedger ledger;
    private final PostingService posting;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final Staff staff;
    private final NotificationService notifications;
    private final AuditService audit;
    private final EarlyRefusals refusals;

    /** The next refill date follows from the days supplied unless one is given. Without a batch, the first to expire is used. */
    public record DrugLine(@NotNull Long productId, @NotNull @DecimalMin("0.0001") BigDecimal quantity, @Size(max = 60) String batchNo, @Min(1) @Max(730) Integer daysSupply,
                           LocalDate nextRefillDate, @Size(max = 300) String directions, @Size(max = 500) String earlyReason) {}

    public record PatientForm(@NotNull Long patientId, @NotNull Long warehouseId, @NotEmpty @Size(max = 50) List<@Valid DrugLine> lines, @Size(max = 160) String prescriber,
                              @NotBlank @Size(max = 160) String receivedByName, @NotBlank @Size(max = 60) String receivedByRelation, @Size(max = 40) String receivedByPhone, @Size(max = 500) String notes) {}

    public record IssueLine(@NotNull Long productId, @NotNull @DecimalMin("0.0001") BigDecimal quantity, @Size(max = 60) String batchNo) {}

    public record DepartmentForm(@NotNull Long departmentId, @NotNull Long warehouseId, @NotEmpty @Size(max = 100) List<@Valid IssueLine> lines, @NotNull Long receivedByEmployeeId, @Size(max = 500) String notes) {}

    public record ReturnLine(@NotNull Long lineId, @NotNull @DecimalMin("0.0001") BigDecimal quantity) {}

    public record ReturnForm(@NotEmpty @Size(max = 50) List<@Valid ReturnLine> lines, @NotBlank @Size(max = 160) String returnedByName, @NotBlank @Size(min = 5, max = 500) String reason) {}

    /** The latest supply of an item that a patient still holds: not fully returned, with the refill date it set. */
    private static final String LAST_SUPPLY = """
            SELECT l.id, l.product_id, l.product_name, l.unit_code, l.quantity, l.next_refill_date, d.dispense_no, d.dispensed_on, d.given_by_name, d.received_by_name
              FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id
             WHERE l.tenant_id = :tenantId AND l.patient_id = :patient AND d.kind = 'PATIENT' AND l.next_refill_date IS NOT NULL
               AND l.quantity > COALESCE((SELECT SUM(r.quantity) FROM dispensing_lines r WHERE r.tenant_id = l.tenant_id AND r.original_line_id = l.id), 0)""";

    private int tolerance() {
        return db.require("Hospital settings", "SELECT refill_tolerance_days FROM hospital_profiles WHERE tenant_id = :tenantId", map()).integer("refillToleranceDays");
    }

    private Row held(long patient, long product) {
        return db.one(LAST_SUPPLY + " AND l.product_id = :product ORDER BY l.next_refill_date DESC, l.id DESC LIMIT 1", map("patient", patient, "product", product)).orElse(null);
    }

    /** What the dispensing screen shows before anything is given: the patient's current drugs and which are not yet due. */
    @Transactional(readOnly = true)
    public List<Row> current(long patientId) {
        LocalDate today = settings.today();
        int tolerance = tolerance();
        List<Row> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Row r : db.list(LAST_SUPPLY + " ORDER BY l.next_refill_date DESC, l.id DESC LIMIT 500", map("patient", patientId))) {
            if (!seen.add(r.lng("productId"))) continue;
            long days = ChronoUnit.DAYS.between(today, r.date("nextRefillDate"));
            out.add(r.with("daysToRefill", days).with("due", days <= tolerance));
        }
        return out;
    }

    // ------------------------------------------------------------------ giving out

    @Transactional
    public DocRef toPatient(PatientForm f) {
        // Holding the patient's row means two counters cannot give the same drug at the same moment.
        Row patient = db.require("Patient", "SELECT id, patient_no, full_name, status FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if (!"ACTIVE".equals(patient.str("status"))) throw ApiException.rule("PATIENT_INACTIVE", patient.str("fullName") + "'s record is not active.");
        Row wh = settings.tradingWarehouse(f.warehouseId());
        LocalDate today = settings.today();
        String giver = staff.actor();
        if (f.receivedByName().trim().equalsIgnoreCase(giver)) throw ApiException.rule("SAME_PERSON", "The person giving out the items cannot also be the one collecting them. A colleague must dispense these.");
        int tolerance = tolerance();

        List<Map<String, Object>> tooEarly = new ArrayList<>();
        List<Prepared> prepared = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (DrugLine l : f.lines()) {
            Row p = stores.item(l.productId());
            if (!seen.add(l.productId())) throw ApiException.rule("DUPLICATE_LINE", p.str("name") + " is listed twice. Put the whole quantity on one line.");
            LocalDate refill = l.nextRefillDate() != null ? l.nextRefillDate() : l.daysSupply() == null ? null : today.plusDays(l.daysSupply());
            // Gauze and the like do not run out on a date. Medicines do, and so may anything nobody has classified.
            boolean drug = p.str("supplyType") == null || "PHARMACEUTICALS".equals(p.str("supplyType"));
            if (refill == null && drug) throw ApiException.rule("REFILL_DATE_REQUIRED", "Enter the days supplied or the next refill date for " + p.str("name") + ".");
            if (refill != null && (!refill.isAfter(today) || refill.isAfter(today.plusDays(730)))) throw ApiException.rule("REFILL_DATE", "The next refill date for " + p.str("name") + " must be after today and within two years.");
            Row last = held(f.patientId(), l.productId());
            boolean early = last != null && last.date("nextRefillDate").minusDays(tolerance).isAfter(today);
            String reason = l.earlyReason() == null ? "" : l.earlyReason().trim();
            if (early && reason.length() < 5) {
                tooEarly.add(map("productId", l.productId(), "name", p.str("name"), "nextRefillDate", last.date("nextRefillDate"), "lastDispensedOn", last.date("dispensedOn"), "lastQuantity", last.dec("quantity"),
                        "unitCode", last.str("unitCode"), "givenBy", last.str("givenByName"), "receivedBy", last.str("receivedByName"), "dispenseNo", last.str("dispenseNo")));
            }
            prepared.add(new Prepared(p, StoreService.quantity(p, l.quantity(), false), l.batchNo(), l.daysSupply() != null ? l.daysSupply() : refill == null ? null : Integer.valueOf((int) ChronoUnit.DAYS.between(today, refill)), refill,
                    l.directions(), early ? last : null, early ? reason : null, null));
        }
        if (!tooEarly.isEmpty()) {
            refusals.record(patient, tooEarly, giver);
            throw ApiException.rule("EARLY_REFILL", tooEarly.getFirst().get("name") + (tooEarly.size() > 1 ? " and " + (tooEarly.size() - 1) + " more are" : " is") + " not due for " + patient.str("fullName") + " until "
                    + tooEarly.getFirst().get("nextRefillDate") + ". Give a reason of at least 5 characters to dispense early.", Map.of("lines", tooEarly));
        }
        boolean anyEarly = prepared.stream().anyMatch(x -> x.previous() != null);
        if (anyEarly) Principals.requirePermission("hospital.dispensing.early", "This is before the refill date. Only staff allowed to dispense early can go ahead.");

        DocRef doc = write("PATIENT", "DISPENSE", wh, prepared, map("patient_id", patient.lng("id"), "patient_no", patient.str("patientNo"), "patient_name", patient.str("fullName"), "prescriber", f.prescriber(),
                "received_by_name", f.receivedByName().trim(), "received_by_relation", f.receivedByRelation().trim(), "received_by_phone", f.receivedByPhone(), "notes", f.notes(), "early_refill", anyEarly),
                patient.lng("id"), SystemAccount.COGS, "Dispensed to " + patient.str("fullName"));
        audit.record("DISPENSED", "DISPENSING", doc.id(), giver + " gave " + describe(prepared) + " to " + patient.str("fullName") + " (" + patient.str("patientNo") + "), collected by " + f.receivedByName().trim() + ". " + doc.number(),
                wh.lng("branchId"), map("patientNo", patient.str("patientNo"), "receivedBy", f.receivedByName(), "relation", f.receivedByRelation()));
        for (Prepared x : prepared) {
            if (x.previous() == null) continue;
            String body = StoreService.plain(x.quantity()) + " " + x.product().str("unitCode") + " of " + x.product().str("name") + " to " + patient.str("fullName") + " (" + patient.str("patientNo") + "), due "
                    + x.previous().date("nextRefillDate") + ". Reason: " + x.reason();
            audit.record("EARLY_REFILL", "DISPENSING", doc.id(), giver + " dispensed before the refill date: " + body, wh.lng("branchId"),
                    map("previousDispensing", x.previous().str("dispenseNo"), "previousRefillDate", x.previous().date("nextRefillDate"), "reason", x.reason()));
            notifications.sendToOthers(NotificationEvent.EARLY_REFILL, "WARNING", giver + " dispensed before the refill date", body, "/hospital/dispensing?view=" + doc.id(), wh.lng("branchId"));
        }
        return doc;
    }

    private record Prepared(Row product, BigDecimal quantity, String batchNo, Integer days, LocalDate refill, String directions, Row previous, String reason, Long medicationLine) {}

    private static String describe(List<Prepared> lines) {
        String s = lines.stream().limit(6).map(x -> StoreService.plain(x.quantity()) + " " + x.product().str("unitCode") + " " + x.product().str("name")).collect(java.util.stream.Collectors.joining(", "));
        return lines.size() > 6 ? s + " and " + (lines.size() - 6) + " more" : s;
    }

    @Transactional
    public DocRef toDepartment(DepartmentForm f) {
        Row d = db.require("Department", "SELECT id, name, status FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", f.departmentId()));
        if (!"ACTIVE".equals(d.str("status"))) throw ApiException.rule("DEPARTMENT_INACTIVE", d.str("name") + " is not active.");
        Row e = db.require("Member of staff", "SELECT id, full_name, employee_no, phone, user_id, status FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", f.receivedByEmployeeId()));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not an active member of staff.");
        if (e.lng("userId") != null && e.lng("userId").equals(Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "You cannot issue stock to yourself. A colleague must issue it.");
        Row wh = settings.tradingWarehouse(f.warehouseId());
        List<Prepared> prepared = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (IssueLine l : f.lines()) {
            Row p = stores.item(l.productId());
            if (!seen.add(l.productId())) throw ApiException.rule("DUPLICATE_LINE", p.str("name") + " is listed twice. Put the whole quantity on one line.");
            prepared.add(new Prepared(p, StoreService.quantity(p, l.quantity(), false), l.batchNo(), null, null, null, null, null, null));
        }
        DocRef doc = write("DEPARTMENT", "DEPARTMENT_ISSUE", wh, prepared, map("department_id", d.lng("id"), "department_name", d.str("name"), "received_by_name", e.str("fullName"), "received_by_relation", "Staff " + e.str("employeeNo"),
                "received_by_phone", e.str("phone"), "received_by_employee_id", e.lng("id"), "notes", f.notes()), null, SystemAccount.INTERNAL_USE, "Issued to " + d.str("name"));
        audit.record("STOCK_ISSUED", "DISPENSING", doc.id(), staff.actor() + " issued " + describe(prepared) + " to " + d.str("name") + ", collected by " + e.str("fullName") + ". " + doc.number(), wh.lng("branchId"), null);
        receipts.ask("DEPARTMENT", doc.id(), null);
        return doc;
    }

    private LocalDate expiry(long product, String batch) {
        return batch == null ? null : db.one("SELECT expiry_date FROM product_batches WHERE tenant_id = :tenantId AND product_id = :p AND batch_no = :b", map("p", product, "b", batch)).map(r -> r.date("expiryDate")).orElse(null);
    }

    // ------------------------------------------------------------------ for a prescription

    /** One prescribed medicine being supplied. Without {@code days} it carries no refill date (medicines given by nurses). */
    public record PrescribedLine(long medicationLineId, long productId, BigDecimal quantity, String batchNo, Integer days, boolean refillCheck, String directions, String earlyReason) {}

    public record Prescribed(long patientId, long orderId, Long admissionId, long warehouseId, boolean fromWardStock, String prescriber, String receivedByName, String receivedByRelation, Long receivedByEmployeeId, String notes, List<PrescribedLine> lines) {}

    /**
     * The one place prescribed medicine leaves stock, whether the pharmacy hands it over or a nurse takes a dose from the ward's
     * shelf. The caller has checked the prescription and holds its lines.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DocRef forPrescription(Prescribed f) {
        Row patient = db.require("Patient", "SELECT id, patient_no, full_name, status FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if (!"ACTIVE".equals(patient.str("status"))) throw ApiException.rule("PATIENT_INACTIVE", patient.str("fullName") + "'s record is not active.");
        Row wh = settings.tradingWarehouse(f.warehouseId());
        LocalDate today = settings.today();
        String giver = staff.actor();
        if (!f.fromWardStock() && f.receivedByName().trim().equalsIgnoreCase(giver)) throw ApiException.rule("SAME_PERSON", "The person giving out the items cannot also be the one collecting them. A colleague must dispense these.");
        int tolerance = tolerance();
        List<Prepared> prepared = new ArrayList<>();
        List<Map<String, Object>> tooEarly = new ArrayList<>();
        for (PrescribedLine l : f.lines()) {
            Row p = stores.item(l.productId());
            Row last = l.refillCheck() ? held(f.patientId(), l.productId()) : null;
            boolean early = last != null && last.date("nextRefillDate").minusDays(tolerance).isAfter(today);
            String reason = l.earlyReason() == null ? "" : l.earlyReason().trim();
            if (early && reason.length() < 5) tooEarly.add(map("lineId", l.medicationLineId(), "productId", l.productId(), "name", p.str("name"), "nextRefillDate", last.date("nextRefillDate"), "lastDispensedOn", last.date("dispensedOn"), "lastQuantity", last.dec("quantity"),
                    "unitCode", last.str("unitCode"), "givenBy", last.str("givenByName"), "receivedBy", last.str("receivedByName"), "dispenseNo", last.str("dispenseNo")));
            prepared.add(new Prepared(p, StoreService.quantity(p, l.quantity(), false), l.batchNo(), l.days(), l.days() == null ? null : today.plusDays(l.days()), l.directions(), early ? last : null, early ? reason : null, l.medicationLineId()));
        }
        if (!tooEarly.isEmpty()) {
            refusals.record(patient, tooEarly, giver);
            throw ApiException.rule("EARLY_REFILL", tooEarly.getFirst().get("name") + " is not due for " + patient.str("fullName") + " until " + tooEarly.getFirst().get("nextRefillDate") + ". Give a reason of at least 5 characters to dispense early.", Map.of("lines", tooEarly));
        }
        boolean anyEarly = prepared.stream().anyMatch(x -> x.previous() != null);
        if (anyEarly) Principals.requirePermission("hospital.dispensing.early", "This is before the refill date. Only staff allowed to dispense early can go ahead.");
        DocRef doc = write("PATIENT", "DISPENSE", wh, prepared, map("patient_id", patient.lng("id"), "patient_no", patient.str("patientNo"), "patient_name", patient.str("fullName"), "prescriber", f.prescriber(), "order_id", f.orderId(),
                "admission_id", f.admissionId(), "from_ward_stock", f.fromWardStock(), "received_by_name", f.receivedByName().trim(), "received_by_relation", f.receivedByRelation().trim(), "received_by_employee_id", f.receivedByEmployeeId(), "notes", f.notes(),
                "early_refill", anyEarly), patient.lng("id"), SystemAccount.COGS, "Dispensed to " + patient.str("fullName"));
        audit.record("DISPENSED", "DISPENSING", doc.id(), giver + (f.fromWardStock() ? " took from ward stock " : " gave ") + describe(prepared) + " for " + patient.str("fullName") + " (" + patient.str("patientNo") + ")"
                + (f.fromWardStock() ? "" : ", collected by " + f.receivedByName().trim()) + ". " + doc.number(), wh.lng("branchId"), map("patientNo", patient.str("patientNo"), "orderId", f.orderId()));
        for (Prepared x : prepared) if (x.previous() != null) {
            String body = StoreService.plain(x.quantity()) + " " + x.product().str("unitCode") + " of " + x.product().str("name") + " to " + patient.str("fullName") + " (" + patient.str("patientNo") + "), due " + x.previous().date("nextRefillDate") + ". Reason: " + x.reason();
            audit.record("EARLY_REFILL", "DISPENSING", doc.id(), giver + " dispensed before the refill date: " + body, wh.lng("branchId"), map("previousDispensing", x.previous().str("dispenseNo"), "reason", x.reason()));
            notifications.sendToOthers(NotificationEvent.EARLY_REFILL, "WARNING", giver + " dispensed before the refill date", body, "/hospital/dispensing?view=" + doc.id(), wh.lng("branchId"));
        }
        return doc;
    }

    private DocRef write(String kind, String movement, Row wh, List<Prepared> items, Map<String, Object> header, Long patient, SystemAccount cost, String memo) {
        long store = wh.lng("id"), branch = wh.lng("branchId");
        LocalDate today = settings.today();
        ledger.lock(items.stream().map(x -> new StockLedger.Key(x.product().lng("id"), store)).toList());
        String no = numbers.next(DocType.DISPENSING);
        // The document can never be updated, so its total is worked out before it is written. The stock rows are locked, so the
        // same figures come out when the stock is issued below.
        long id = db.count("SELECT nextval(pg_get_serial_sequence('dispensings', 'id')) WHERE :tenantId IS NOT NULL", map());
        record Taken(Prepared item, String batch, BigDecimal quantity, BigDecimal value, long lineId) {}
        List<Taken> taken = new ArrayList<>();
        BigDecimal total = Money.ZERO;
        for (Prepared x : items) {
            for (Map.Entry<String, BigDecimal> part : stores.allocate(x.product(), x.quantity(), x.batchNo(), store, today).entrySet()) {
                long lineId = db.count("SELECT nextval(pg_get_serial_sequence('dispensing_lines', 'id')) WHERE :tenantId IS NOT NULL", map());
                String batch = part.getKey().isEmpty() ? null : part.getKey();
                BigDecimal value = ledger.issue(movement, x.product().lng("id"), store, part.getValue(), today, new StockLedger.Source("DISPENSING", id, lineId, no), null, batch, memo);
                taken.add(new Taken(x, batch, part.getValue(), value, lineId));
                total = total.add(value);
            }
        }
        header.put("id", id);
        header.put("dispense_no", no);
        header.put("kind", kind);
        header.put("warehouse_id", store);
        header.put("branch_id", branch);
        header.put("given_by_user_id", Principals.userIdOrNull());
        header.put("given_by_name", staff.actor());
        header.put("total_value", total);
        header.put("dispensed_on", today);
        header.put("ip_address", RequestInfo.current().ip());
        header.put("created_at", Clock.now());
        db.insert("dispensings", header);
        int n = 1;
        for (Taken t : taken) {
            Prepared x = t.item();
            db.insert("dispensing_lines", map("id", t.lineId(), "dispensing_id", id, "line_no", n++, "patient_id", patient, "product_id", x.product().lng("id"), "product_name", x.product().str("name"),
                    "unit_code", x.product().str("unitCode"), "batch_no", t.batch(), "quantity", t.quantity(), "value", t.value(), "directions", x.directions(), "days_supply", x.days(), "next_refill_date", x.refill(),
                    "early_refill", x.previous() != null, "previous_line_id", x.previous() == null ? null : x.previous().lng("id"), "previous_refill_date", x.previous() == null ? null : x.previous().date("nextRefillDate"),
                    "early_reason", x.reason(), "medication_line_id", x.medicationLine(), "expiry_date", expiry(x.product().lng("id"), t.batch())));
        }
        if (total.signum() > 0) posting.post(Journal.of(today, "DISPENSING", id, "POSTED", no, memo).dr(cost, branch, total, memo).cr(SystemAccount.INVENTORY, branch, total, "Stock given out"));
        return new DocRef(id, no);
    }

    // ------------------------------------------------------------------ returns

    @Transactional
    public DocRef giveBack(long id, ReturnForm f) {
        return giveBack(id, f, false);
    }

    /** {@code inspected}: a return that was already set aside for inspection (medication_losses) and passed it. */
    @Transactional
    public DocRef giveBack(long id, ReturnForm f, boolean inspected) {
        Row o = db.require("Dispensing record", "SELECT * FROM dispensings WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if ("RETURN".equals(o.str("kind"))) throw ApiException.rule("NOT_RETURNABLE", "That record is itself a return.");
        Row wh = settings.tradingWarehouse(o.lng("warehouseId"));
        LocalDate today = settings.today();
        long branch = o.lng("branchId");
        record Back(Row line, BigDecimal quantity, BigDecimal value) {}
        List<Back> back = new ArrayList<>();
        BigDecimal total = Money.ZERO;
        Set<Long> seen = new HashSet<>();
        for (ReturnLine r : f.lines()) {
            if (!seen.add(r.lineId())) throw ApiException.rule("DUPLICATE_LINE", "An item is listed twice.");
            Row l = db.require("Item", """
                    SELECT l.*, u.allows_fraction, l.product_name AS name, COALESCE((SELECT SUM(x.quantity) FROM dispensing_lines x WHERE x.tenant_id = l.tenant_id AND x.original_line_id = l.id), 0) AS returned,
                           COALESCE((SELECT SUM(x.value) FROM dispensing_lines x WHERE x.tenant_id = l.tenant_id AND x.original_line_id = l.id), 0) AS returned_value,
                           COALESCE((SELECT SUM(m.quantity) FROM medication_uses m LEFT JOIN medication_losses s ON s.tenant_id = m.tenant_id AND s.id = m.loss_id WHERE m.tenant_id = l.tenant_id AND m.dispensing_line_id = l.id AND s.return_dispensing_id IS NULL), 0) AS used
                      FROM dispensing_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                     WHERE l.tenant_id = :tenantId AND l.id = :id AND l.dispensing_id = :d FOR UPDATE OF l""", map("id", r.lineId(), "d", id));
            BigDecimal qty = StoreService.quantity(l, r.quantity(), false), left = l.dec("quantity").subtract(l.dec("returned"));
            BigDecimal free = inspected ? left : left.subtract(l.dec("used"));
            if (qty.compareTo(free) > 0 && l.dec("used").signum() > 0 && !inspected) throw ApiException.rule("ALREADY_USED", "Only " + StoreService.plain(free.max(BigDecimal.ZERO)) + " " + l.str("unitCode") + " of " + l.str("name") + " is left: the rest was given to the patient, wasted or is waiting for inspection.");
            if (qty.compareTo(left) > 0) throw ApiException.rule("OVER_RETURN", "Only " + StoreService.plain(left) + " " + l.str("unitCode") + " of " + l.str("name") + " can still be returned.");
            BigDecimal value = qty.compareTo(left) == 0 ? l.dec("value").subtract(l.dec("returnedValue")) : Money.share(l.dec("value"), qty, l.dec("quantity"));
            back.add(new Back(l, qty, value));
            total = total.add(value);
        }
        ledger.lock(back.stream().map(b -> new StockLedger.Key(b.line().lng("productId"), wh.lng("id"))).toList());
        String no = numbers.next(DocType.DISPENSING);
        long doc = db.insert("dispensings", map("dispense_no", no, "kind", "RETURN", "original_id", id, "patient_id", o.lng("patientId"), "patient_no", o.str("patientNo"), "patient_name", o.str("patientName"),
                "department_id", o.lng("departmentId"), "department_name", o.str("departmentName"), "warehouse_id", wh.lng("id"), "branch_id", branch, "given_by_user_id", Principals.userIdOrNull(), "given_by_name", staff.actor(),
                "received_by_name", f.returnedByName().trim(), "received_by_relation", "Returned by", "notes", f.reason().trim(), "total_value", total, "dispensed_on", today, "ip_address", RequestInfo.current().ip(), "created_at", Clock.now()));
        int n = 1;
        List<String> what = new ArrayList<>();
        for (Back b : back) {
            Row l = b.line();
            long line = db.insert("dispensing_lines", map("dispensing_id", doc, "line_no", n++, "original_line_id", l.lng("id"), "patient_id", l.lng("patientId"), "product_id", l.lng("productId"), "product_name", l.str("productName"),
                    "unit_code", l.str("unitCode"), "batch_no", l.str("batchNo"), "quantity", b.quantity(), "value", b.value()));
            ledger.receive("DISPENSE_RETURN", l.lng("productId"), wh.lng("id"), b.quantity(), b.value(), today, new StockLedger.Source("DISPENSING", doc, line, no), null, l.str("batchNo"), f.reason().trim());
            what.add(StoreService.plain(b.quantity()) + " " + l.str("unitCode") + " " + l.str("productName"));
        }
        SystemAccount cost = "PATIENT".equals(o.str("kind")) ? SystemAccount.COGS : SystemAccount.INTERNAL_USE;
        if (total.signum() > 0) posting.post(Journal.of(today, "DISPENSING", doc, "POSTED", no, "Return of " + o.str("dispenseNo")).dr(SystemAccount.INVENTORY, branch, total, "Stock returned").cr(cost, branch, total, "Returned " + o.str("dispenseNo")));
        String from = o.str("patientName") != null ? o.str("patientName") + " (" + o.str("patientNo") + ")" : o.str("departmentName");
        audit.record("DISPENSING_RETURNED", "DISPENSING", doc, staff.actor() + " took back " + String.join(", ", what) + " from " + from + " against " + o.str("dispenseNo") + ": " + f.reason().trim(), branch, null);
        return new DocRef(doc, no);
    }

    // ------------------------------------------------------------------ the record

    private static final String COLUMNS = """
            d.id, d.dispense_no, d.kind, d.original_id, o.dispense_no AS original_no, d.patient_id, d.patient_no, d.patient_name, d.department_id, d.department_name, w.name AS warehouse_name, d.prescriber,
            d.given_by_user_id, d.given_by_name, d.received_by_name, d.received_by_relation, d.received_by_phone, d.notes, d.total_value, d.early_refill, d.dispensed_on, d.created_at""";
    private static final String FROM = """
             \nFROM dispensings d JOIN warehouses w ON w.tenant_id = d.tenant_id AND w.id = d.warehouse_id LEFT JOIN dispensings o ON o.tenant_id = d.tenant_id AND o.id = d.original_id
             WHERE d.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public PageResult list(String q, String kind, Long patientId, Long productId, Long givenBy, boolean earlyOnly, LocalDate from, LocalDate to, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        PageResult r = db.page(COLUMNS + ", (SELECT STRING_AGG(trim_scale(l.quantity) || ' ' || l.unit_code || ' ' || l.product_name, ', ' ORDER BY l.line_no) FROM dispensing_lines l WHERE l.tenant_id = d.tenant_id AND l.dispensing_id = d.id) AS items,"
                + " (SELECT MIN(l.next_refill_date) FROM dispensing_lines l WHERE l.tenant_id = d.tenant_id AND l.dispensing_id = d.id) AS next_refill_date", FROM + """
                 \nAND (CAST(:like AS text) IS NULL OR d.dispense_no ILIKE :like OR d.patient_name ILIKE :like OR d.patient_no ILIKE :like OR d.received_by_name ILIKE :like OR d.given_by_name ILIKE :like OR d.department_name ILIKE :like
                      OR EXISTS (SELECT 1 FROM dispensing_lines l WHERE l.tenant_id = d.tenant_id AND l.dispensing_id = d.id AND l.product_name ILIKE :like))
                 AND (CAST(:kind AS text) IS NULL OR d.kind = :kind) AND (CAST(:patient AS bigint) IS NULL OR d.patient_id = :patient) AND (CAST(:by AS bigint) IS NULL OR d.given_by_user_id = :by)
                 AND (CAST(:product AS bigint) IS NULL OR EXISTS (SELECT 1 FROM dispensing_lines l WHERE l.tenant_id = d.tenant_id AND l.dispensing_id = d.id AND l.product_id = :product))
                 AND (NOT :early OR d.early_refill) AND (CAST(:from AS date) IS NULL OR d.dispensed_on >= :from) AND (CAST(:to AS date) IS NULL OR d.dispensed_on <= :to)""" + BranchScope.clause("d.branch_id"), "d.id DESC",
                BranchScope.params(map("like", like, "kind", kind == null || kind.isBlank() ? null : kind, "patient", patientId, "product", productId, "by", givenBy, "early", earlyOnly, "from", from, "to", to)), page, size);
        if (!Principals.can("products.view_cost")) r.items().forEach(i -> i.remove("totalValue"));
        return r;
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row d = db.require("Dispensing record", "SELECT " + COLUMNS + ", d.branch_id" + FROM + " AND d.id = :id", map("id", id));
        Principals.requireBranch(d.lng("branchId"));
        boolean cost = Principals.can("products.view_cost");
        if (!cost) d.remove("totalValue");
        d.put("lines", db.list("""
                SELECT l.id, l.line_no, l.product_id, l.product_name, l.unit_code, l.batch_no, l.expiry_date, l.quantity, l.directions, l.days_supply, l.next_refill_date, l.early_refill, l.previous_refill_date, l.early_reason,
                       COALESCE((SELECT SUM(r.quantity) FROM dispensing_lines r WHERE r.tenant_id = l.tenant_id AND r.original_line_id = l.id), 0) AS returned
                  FROM dispensing_lines l WHERE l.tenant_id = :tenantId AND l.dispensing_id = :id ORDER BY l.line_no""", map("id", id)));
        d.put("returns", db.list("SELECT id, dispense_no, given_by_name, received_by_name, notes, created_at FROM dispensings WHERE tenant_id = :tenantId AND original_id = :id ORDER BY id", map("id", id)));
        return d;
    }

    /** Patients whose refills fall due in the next days, or are overdue, for follow-up. */
    @Transactional(readOnly = true)
    public List<Row> refillsDue(int days) {
        LocalDate today = settings.today();
        return db.list("""
                SELECT * FROM (SELECT DISTINCT ON (l.patient_id, l.product_id) l.patient_id, d.patient_no, p.full_name AS patient_name, p.phone, l.product_id, l.product_name, l.next_refill_date, d.dispensed_on, d.dispense_no
                  FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id AND d.kind = 'PATIENT' JOIN patients p ON p.tenant_id = l.tenant_id AND p.id = l.patient_id AND p.status = 'ACTIVE'
                 WHERE l.tenant_id = :tenantId AND l.next_refill_date IS NOT NULL ORDER BY l.patient_id, l.product_id, l.id DESC) x
                 WHERE x.next_refill_date BETWEEN :from AND :to ORDER BY x.next_refill_date, x.patient_name LIMIT 500""", map("from", today.minusDays(14), "to", today.plusDays(Math.min(Math.max(days, 0), 90))));
    }
}
