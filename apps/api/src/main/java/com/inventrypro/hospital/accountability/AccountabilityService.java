package com.inventrypro.hospital.accountability;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The end-of-day count of each store. A report covers the ledger entries after the one before it, so what it expects is the
 * ledger's own sum and never a typed figure: opening + received + transferred in + returned - transferred out - used - wasted.
 */
@Service
@RequiredArgsConstructor
public class AccountabilityService {
    public static final String CODE = "END_OF_DAY_REPORT_REQUIRED";
    public static final String MESSAGE = "You have outstanding departmental accountability records. Please complete and submit your end-of-day report before clocking out.";

    private final TenantDb db;
    private final Staff staff;
    private final Clinic clinic;
    private final StoreService stores;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;

    // ------------------------------------------------------------------ who must file

    public record RuleForm(@NotNull Long warehouseId, Long departmentId, Long roleId, @Size(max = 120) String jobTitle, Long shiftId, Long employeeId, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional(readOnly = true)
    public List<Row> rules() {
        return db.list("""
                SELECT r.*, w.name AS store_name, d.name AS department_name, o.name AS role_name, s.name AS shift_name, e.full_name AS employee_name FROM accountability_rules r JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id
                  LEFT JOIN roles o ON o.tenant_id = r.tenant_id AND o.id = r.role_id LEFT JOIN shifts s ON s.tenant_id = r.tenant_id AND s.id = r.shift_id LEFT JOIN employees e ON e.tenant_id = r.tenant_id AND e.id = r.employee_id WHERE r.tenant_id = :tenantId ORDER BY r.status, w.name, r.id""");
    }

    @Transactional
    public long rule(Long id, RuleForm f) {
        String job = Clinic.text(f.jobTitle());
        if (f.departmentId() == null && f.roleId() == null && job == null && f.shiftId() == null && f.employeeId() == null) throw ApiException.rule("WHO", "Choose who must file: a department, role, job, shift or person.");
        Row w = db.require("Store", "SELECT name FROM warehouses WHERE tenant_id = :tenantId AND id = :id", map("id", f.warehouseId()));
        Map<String, Object> c = map("warehouse_id", f.warehouseId(), "department_id", f.departmentId(), "role_id", f.roleId(), "job_title", job, "shift_id", f.shiftId(), "employee_id", f.employeeId(), "status", f.status() == null ? "ACTIVE" : f.status());
        if (id == null) id = db.insertDoc("accountability_rules", c);
        else {
            c.put("id", id);
            c.put("now", Clock.now());
            db.updateOne("UPDATE accountability_rules SET warehouse_id = :warehouse_id, department_id = :department_id, role_id = :role_id, job_title = :job_title, shift_id = :shift_id, employee_id = :employee_id, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "Rule was not found.");
        }
        audit.record("ACCOUNTABILITY_RULE", "ACCOUNTABILITY_RULE", id, staff.actor() + " saved who files the end-of-day report of " + w.str("name"));
        return id;
    }

    /** Attendance records alias {@code a} matched with the stores whose report the person owes for that day. */
    private static final String OWED = """
            \nFROM attendance_records a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id LEFT JOIN shift_assignments sa ON sa.tenant_id = a.tenant_id AND sa.id = a.assignment_id
              JOIN accountability_rules r ON r.tenant_id = a.tenant_id AND r.status = 'ACTIVE' AND (r.department_id IS NULL OR r.department_id = e.department_id) AND (r.employee_id IS NULL OR r.employee_id = e.id) AND (r.shift_id IS NULL OR r.shift_id = sa.shift_id)
               AND (r.job_title IS NULL OR lower(r.job_title) = lower(e.job_title)) AND (r.role_id IS NULL OR EXISTS (SELECT 1 FROM user_roles ur WHERE ur.tenant_id = e.tenant_id AND ur.user_id = e.user_id AND ur.role_id = r.role_id))
              JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id AND w.status = 'ACTIVE' LEFT JOIN day_reports d ON d.tenant_id = r.tenant_id AND d.warehouse_id = r.warehouse_id AND d.report_date = a.work_date AND COALESCE(d.shift_id, 0) = COALESCE(r.shift_id, 0) AND d.status <> 'DRAFT'
             WHERE a.tenant_id = :tenantId""";

    /** Reports this attendance still owes. Empty also when a supervisor or an emergency has let the person leave. */
    @Transactional(readOnly = true)
    public List<Row> outstanding(long attendanceId) {
        return db.list("SELECT DISTINCT w.id AS warehouse_id, w.name AS store_name, a.work_date AS report_date, r.shift_id" + OWED + " AND a.id = :a AND d.id IS NULL AND NOT EXISTS (SELECT 1 FROM clock_out_exceptions x WHERE x.tenant_id = a.tenant_id AND x.attendance_id = a.id) ORDER BY w.name", map("a", attendanceId));
    }

    /** What the signed-in person must still do today: reports to file and explanations to give. */
    @Transactional(readOnly = true)
    public Map<String, Object> mine() {
        Row me = staff.me().orElse(null);
        if (me == null) return map("reports", List.of(), "explanations", List.of(), "exceptions", List.of());
        Map<String, Object> p = map("e", me.lng("id"));
        return map("reports", db.list("SELECT DISTINCT w.id AS warehouse_id, w.name AS store_name, a.id AS attendance_id, a.work_date AS report_date, r.shift_id, a.status AS attendance_status" + OWED + " AND a.employee_id = :e AND d.id IS NULL AND a.work_date >= :since ORDER BY a.work_date DESC, w.name", map("e", me.lng("id"), "since", staff.today().minusDays(7))),
                "explanations", db.list(EXPLANATIONS + " AND x.employee_id = :e AND x.status = 'REQUESTED' ORDER BY x.due_at", p),
                "exceptions", db.list("SELECT * FROM clock_out_exceptions WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'OPEN' ORDER BY id", p));
    }

    // ------------------------------------------------------------------ leaving without the report

    /** An emergency never waits for software: the person leaves now, says why, and it is reviewed afterwards. */
    @Transactional
    public long emergency(String reason) {
        Row me = staff.requireMe();
        Row a = db.one("SELECT id FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'OPEN' ORDER BY id DESC LIMIT 1", map("e", me.lng("id"))).orElseThrow(() -> ApiException.rule("NOT_IN", "You are not clocked in."));
        return exempt(me, a.lng("id"), "EMERGENCY", reason);
    }

    /** A supervisor lets somebody else leave first. */
    @Transactional
    public long permit(long employeeId, String reason) {
        Row e = staff.visible(employeeId);
        if (Objects.equals(e.lng("userId"), Principals.userIdOrNull())) throw ApiException.forbidden("OWN_RECORD", "You cannot excuse yourself. Use the emergency option, which is reviewed afterwards.");
        Row a = db.one("SELECT id FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'OPEN' ORDER BY id DESC LIMIT 1", map("e", employeeId)).orElseThrow(() -> ApiException.rule("NOT_IN", e.str("fullName") + " is not clocked in."));
        return exempt(e, a.lng("id"), "SUPERVISOR", reason);
    }

    private long exempt(Row e, long attendance, String kind, String reason) {
        String why = Clinic.text(reason);
        if (why == null || why.length() < 5) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        List<Row> owed = outstanding(attendance);
        if (owed.isEmpty()) throw ApiException.rule("NOTHING_OWED", "No report is outstanding, so clock out normally.");
        boolean supervisor = "SUPERVISOR".equals(kind);
        Instant now = Clock.now();
        String what = Clinic.cut(String.join(", ", owed.stream().map(o -> o.str("storeName")).toList()), 500);
        long id = db.insertDoc("clock_out_exceptions", map("employee_id", e.lng("id"), "attendance_id", attendance, "kind", kind, "reason", why, "stores", what, "reconcile_by", staff.today().plusDays(1), "status", "OPEN", "approver_id", supervisor ? Principals.userIdOrNull() : null, "approver_name", supervisor ? staff.actor() : null, "approved_at", supervisor ? now : null));
        audit.record("CLOCK_OUT_EXCEPTION", "EMPLOYEE", e.lng("id"), staff.actor() + (supervisor ? " let " + e.str("fullName") + " leave" : " left in an emergency") + " without the end-of-day report of " + what + ": " + why);
        notifications.sendToOthers(NotificationEvent.REPORT_OVERDUE, "WARNING", e.str("fullName") + " left without an end-of-day report", what + ". Reason: " + why + ". To be completed by " + staff.today().plusDays(1) + ".", "/hospital/accountability", null);
        return id;
    }

    /** A supervisor's answer to an emergency exit. */
    @Transactional
    public void approveException(long id, String note) {
        Row x = db.require("Exception", "SELECT x.*, e.user_id FROM clock_out_exceptions x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND x.id = :id FOR UPDATE OF x", map("id", id));
        staff.notOwn(x);
        if (x.get("approvedAt") != null) throw ApiException.conflict("ALREADY_DECIDED", "This was already reviewed.");
        db.update("UPDATE clock_out_exceptions SET approver_id = :u, approver_name = :by, approved_at = :now, approval_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "n", Clinic.text(note), "id", id));
        audit.record("CLOCK_OUT_EXCEPTION_REVIEWED", "EMPLOYEE", x.lng("employeeId"), staff.actor() + " reviewed an exit without a report" + (note == null ? "" : ": " + note));
    }

    // ------------------------------------------------------------------ the report

    /** Ledger entries sorted into the lines of the report. */
    static final String BUCKETS = """
            \nSUM(CASE WHEN m.movement_type IN ('PURCHASE_RECEIPT','OPENING') THEN m.quantity ELSE 0 END) AS receipts, SUM(CASE WHEN m.movement_type = 'TRANSFER_IN' THEN m.quantity ELSE 0 END) AS transfers_in, SUM(CASE WHEN m.movement_type IN ('DISPENSE_RETURN','SALE_RETURN','SALE_CANCEL') THEN m.quantity ELSE 0 END) AS returns,
             -SUM(CASE WHEN m.movement_type IN ('TRANSFER_OUT','PURCHASE_RETURN') THEN m.quantity ELSE 0 END) AS transfers_out, -SUM(CASE WHEN m.movement_type IN ('DISPENSE','PATIENT_USE','SALE') THEN m.quantity ELSE 0 END) AS patient_use, -SUM(CASE WHEN m.movement_type IN ('DEPARTMENT_ISSUE','DEPARTMENT_USE') THEN m.quantity ELSE 0 END) AS department_use,
             -SUM(CASE WHEN m.movement_type IN ('WASTAGE','DAMAGE') THEN m.quantity ELSE 0 END) AS wastage, SUM(CASE WHEN m.movement_type IN ('ADJUSTMENT_IN','ADJUSTMENT_OUT','STOCKTAKE') THEN m.quantity ELSE 0 END) AS corrections""";

    private List<Row> lines(long store, long opening, Long closing) {
        return db.list("""
                SELECT p.id AS product_id, p.name AS product_name, u.code AS unit_code, z.batch_no, b.expiry_date, z.opening, z.receipts, z.transfers_in, z.returns, z.transfers_out, z.patient_use, z.department_use, z.wastage, z.corrections, z.expected, z.entries,
                       COALESCE((SELECT CASE WHEN s.quantity > 0 THEN s.total_value / s.quantity END FROM stock_balances s WHERE s.tenant_id = :tenantId AND s.product_id = p.id AND s.warehouse_id = :w), p.purchase_price, 0) AS unit_cost,
                       COALESCE((SELECT SUM(v.quantity) FROM stock_variances v WHERE v.tenant_id = :tenantId AND v.warehouse_id = :w AND v.product_id = p.id AND COALESCE(v.batch_no, '') = COALESCE(z.batch_no, '') AND v.status <> 'RESOLVED'), 0) AS carried
                  FROM (SELECT o.product_id, o.batch_no, o.opening, COALESCE(x.receipts, 0) AS receipts, COALESCE(x.transfers_in, 0) AS transfers_in, COALESCE(x.returns, 0) AS returns, COALESCE(x.transfers_out, 0) AS transfers_out, COALESCE(x.patient_use, 0) AS patient_use, COALESCE(x.department_use, 0) AS department_use,
                               COALESCE(x.wastage, 0) AS wastage, COALESCE(x.corrections, 0) AS corrections, o.expected, COALESCE(x.entries, 0) AS entries
                          FROM (SELECT m.product_id, m.batch_no, SUM(CASE WHEN m.id <= :open THEN m.quantity ELSE 0 END) AS opening, SUM(m.quantity) AS expected FROM stock_movements m WHERE m.tenant_id = :tenantId AND m.warehouse_id = :w AND (CAST(:close AS bigint) IS NULL OR m.id <= :close) GROUP BY m.product_id, m.batch_no) o
                          LEFT JOIN (SELECT m.product_id, m.batch_no, COUNT(*) AS entries, """ + BUCKETS + """
                                 \nFROM stock_movements m WHERE m.tenant_id = :tenantId AND m.warehouse_id = :w AND m.id > :open AND (CAST(:close AS bigint) IS NULL OR m.id <= :close) GROUP BY m.product_id, m.batch_no) x ON x.product_id = o.product_id AND x.batch_no IS NOT DISTINCT FROM o.batch_no
                         WHERE o.opening <> 0 OR o.expected <> 0 OR x.entries > 0) z
                  JOIN products p ON p.tenant_id = :tenantId AND p.id = z.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id LEFT JOIN product_batches b ON b.tenant_id = :tenantId AND b.product_id = p.id AND b.batch_no = z.batch_no ORDER BY p.name, z.batch_no""", map("w", store, "open", opening, "close", closing));
    }

    private long last(long store) {
        return db.count("SELECT COALESCE(MAX(id), 0) FROM stock_movements WHERE tenant_id = :tenantId AND warehouse_id = :w", map("w", store));
    }

    /** Opens, or returns, the draft for a store and day. */
    @Transactional
    public Row open(long warehouseId, LocalDate date, Long shiftId) {
        Row store = clinic.store(warehouseId);
        LocalDate day = date == null ? staff.today() : date;
        if (day.isAfter(staff.today()) || day.isBefore(staff.today().minusDays(14))) throw ApiException.rule("DATE", "Reports are filed for today or the last 14 days.");
        db.require("Store", "SELECT id FROM warehouses WHERE tenant_id = :tenantId AND id = :w FOR UPDATE", map("w", warehouseId));
        Row r = db.one("SELECT id FROM day_reports WHERE tenant_id = :tenantId AND warehouse_id = :w AND report_date = :d AND COALESCE(shift_id, 0) = COALESCE(CAST(:s AS bigint), 0)", map("w", warehouseId, "d", day, "s", shiftId)).orElse(null);
        if (r != null) return report(r.lng("id"));
        Row draft = db.one("SELECT report_date FROM day_reports WHERE tenant_id = :tenantId AND warehouse_id = :w AND status = 'DRAFT' ORDER BY id LIMIT 1", map("w", warehouseId)).orElse(null);
        if (draft != null) throw ApiException.rule("EARLIER_REPORT_OPEN", "The report of " + draft.date("reportDate") + " for " + store.str("name") + " is not finished. Submit it first, so nothing is left out between the two.", map("reportDate", draft.date("reportDate")));
        // One report starts where the last one ended, whatever the clock says, so no entry is counted twice or missed.
        Long before = db.one("SELECT closing_movement_id FROM day_reports WHERE tenant_id = :tenantId AND warehouse_id = :w AND status <> 'DRAFT' ORDER BY closing_movement_id DESC, id DESC LIMIT 1", map("w", warehouseId)).map(x -> x.lng("closingMovementId"))
                .orElseGet(() -> db.count("SELECT COALESCE(MAX(id), 0) FROM stock_movements WHERE tenant_id = :tenantId AND warehouse_id = :w AND created_at < :t", map("w", warehouseId, "t", clinic.at(day, LocalTime.MIN))));
        long id = db.insertDoc("day_reports", map("report_no", numbers.next(DocType.DAY_REPORT), "warehouse_id", warehouseId, "department_id", store.lng("departmentId"), "report_date", day, "shift_id", shiftId, "status", "DRAFT", "opening_movement_id", before, "opened_at", Clock.now()));
        clinic.event("DAY_REPORT", id, "OPENED", null, "DRAFT", null);
        return report(id);
    }

    private static final String REPORTS = """
            \nSELECT r.*, w.name AS store_name, d.name AS department_name, s.name AS shift_name, (SELECT COUNT(*) FROM day_report_lines l WHERE l.tenant_id = r.tenant_id AND l.report_id = r.id) AS items, (SELECT COUNT(*) FROM day_report_lines l WHERE l.tenant_id = r.tenant_id AND l.report_id = r.id AND l.variance <> 0) AS differences,
                   (SELECT COALESCE(SUM(l.variance_value), 0) FROM day_report_lines l WHERE l.tenant_id = r.tenant_id AND l.report_id = r.id) AS variance_value
              FROM day_reports r JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id LEFT JOIN shifts s ON s.tenant_id = r.tenant_id AND s.id = r.shift_id WHERE r.tenant_id = :tenantId""";

    private void mayRead(long warehouse) {
        if (!Principals.can("accountability.review") && !Principals.can("hospital.reports.view")) clinic.store(warehouse);
        else departmentAllowed(warehouse);
    }

    /** A head of department reviews their own department only. */
    private void departmentAllowed(long warehouse) {
        var mine = staff.visibleDepartments();
        if (mine == null) return;
        Long d = db.require("Store", "SELECT department_id FROM warehouses WHERE tenant_id = :tenantId AND id = :w", map("w", warehouse)).lng("departmentId");
        if (d == null || !mine.contains(d)) clinic.store(warehouse);
    }

    @Transactional(readOnly = true)
    public Row report(long id) {
        Row r = db.require("Report", REPORTS + " AND r.id = :id", map("id", id));
        long store = r.lng("warehouseId");
        mayRead(store);
        boolean draft = "DRAFT".equals(r.str("status"));
        r.put("lines", draft ? lines(store, r.lng("openingMovementId"), null) : db.list("SELECT l.*, v.id AS variance_id, v.variance_no, v.status AS variance_status FROM day_report_lines l LEFT JOIN stock_variances v ON v.tenant_id = l.tenant_id AND v.report_line_id = l.id WHERE l.tenant_id = :tenantId AND l.report_id = :id ORDER BY l.product_name, l.batch_no", map("id", id)));
        r.put("asOf", draft ? last(store) : r.lng("closingMovementId"));
        r.put("history", clinic.events("DAY_REPORT", id));
        return r;
    }

    @Transactional
    public void confirmOpening(long id, String note) {
        Row r = draft(id);
        if (r.get("openingCheckedAt") != null) return;
        db.update("UPDATE day_reports SET opening_checked_by_name = :by, opening_checked_at = :now, opening_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("by", staff.actor(), "now", Clock.now(), "n", Clinic.text(note), "id", id));
        clinic.event("DAY_REPORT", id, "OPENING_CONFIRMED", null, null, note);
    }

    private Row draft(long id) {
        Row r = db.require("Report", "SELECT * FROM day_reports WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        clinic.store(r.lng("warehouseId"));
        if (!"DRAFT".equals(r.str("status"))) throw ApiException.conflict("ALREADY_SUBMITTED", "This report has been submitted and cannot be changed.");
        return r;
    }

    public record CountLine(@NotNull Long productId, @Size(max = 60) String batchNo, @NotNull @DecimalMin("0") BigDecimal counted, @Size(max = 500) String note) {}

    public record SubmitForm(@NotNull Long asOf, @NotNull @Size(max = 1000) List<@Valid CountLine> lines, @Size(max = 2000) String issues, @Size(max = 2000) String comments) {}

    @Transactional
    public Row submit(long id, SubmitForm f) {
        Row r = draft(id);
        long store = r.lng("warehouseId");
        if (r.get("openingCheckedAt") == null) throw ApiException.rule("OPENING_NOT_CONFIRMED", "Confirm the opening stock first.");
        // Writing to the ledger needs a share of this row, so nothing can move while the day is being closed.
        db.require("Store", "SELECT id FROM warehouses WHERE tenant_id = :tenantId AND id = :w FOR UPDATE", map("w", store));
        long closing = last(store);
        if (closing != f.asOf()) throw ApiException.conflict("STOCK_MOVED", "Stock moved in this store after you started counting. Check the new figures and count those items again.");
        Map<String, CountLine> counted = new HashMap<>();
        for (CountLine l : f.lines()) if (counted.put(l.productId() + "/" + Objects.requireNonNullElse(Clinic.text(l.batchNo()), ""), l) != null) throw ApiException.rule("DUPLICATE_LINE", "An item is listed twice.");
        List<Row> lines = lines(store, r.lng("openingMovementId"), closing);
        List<String> missing = new ArrayList<>(), unexplained = new ArrayList<>();
        for (Row l : lines) {
            CountLine c = counted.get(l.lng("productId") + "/" + Objects.requireNonNullElse(l.str("batchNo"), ""));
            String name = l.str("productName") + (l.str("batchNo") == null ? "" : " (" + l.str("batchNo") + ")");
            if (c == null) missing.add(name);
            else if (c.counted().subtract(l.dec("expected")).compareTo(l.dec("carried")) != 0 && (Clinic.text(c.note()) == null || c.note().trim().length() < 3)) unexplained.add(name);
        }
        if (!missing.isEmpty()) throw ApiException.rule("COUNT_MISSING", "Count every item. Still missing: " + Clinic.cut(String.join(", ", missing), 300) + ".");
        if (!unexplained.isEmpty()) throw ApiException.rule("EXPLAIN_DIFFERENCE", "Say what you know about each difference: " + Clinic.cut(String.join(", ", unexplained), 300) + ".");
        Instant now = Clock.now();
        BigDecimal value = Money.ZERO;
        int found = 0;
        for (Row l : lines) {
            CountLine c = counted.get(l.lng("productId") + "/" + Objects.requireNonNullElse(l.str("batchNo"), ""));
            BigDecimal variance = c.counted().subtract(l.dec("expected")), fresh = variance.subtract(l.dec("carried")), cost = l.dec("unitCost");
            Map<String, Object> row = map("report_id", id, "product_id", l.lng("productId"), "product_name", l.str("productName"), "unit_code", l.str("unitCode"), "batch_no", l.str("batchNo"), "counted", c.counted(), "variance", variance, "carried", l.dec("carried"), "unit_cost", cost, "variance_value", Money.times(cost, variance), "note", Clinic.text(c.note()));
            for (String k : List.of("opening", "receipts", "returns", "wastage", "corrections", "expected")) row.put(k, l.dec(k));
            row.putAll(map("transfers_in", l.dec("transfersIn"), "transfers_out", l.dec("transfersOut"), "patient_use", l.dec("patientUse"), "department_use", l.dec("departmentUse")));
            long line = db.insert("day_report_lines", row);
            if (fresh.signum() == 0) continue;
            // Only what is new today. A difference already under investigation is not raised again.
            BigDecimal v = Money.times(cost, fresh);
            db.insert("stock_variances", map("variance_no", numbers.next(DocType.VARIANCE), "report_line_id", line, "report_id", id, "warehouse_id", store, "department_id", r.lng("departmentId"), "product_id", l.lng("productId"), "batch_no", l.str("batchNo"), "quantity", fresh, "value", v, "status", "OPEN", "created_at", now, "updated_at", now));
            value = value.add(v.abs());
            found++;
        }
        db.update("UPDATE day_reports SET status = 'SUBMITTED', closing_movement_id = :c, issues = :i, comments = :m, submitted_by = :u, submitted_by_name = :by, submitted_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("c", closing, "i", Clinic.text(f.issues()), "m", Clinic.text(f.comments()), "u", Principals.userIdOrNull(), "by", staff.actor(), "now", now, "id", id));
        db.update("""
                UPDATE clock_out_exceptions x SET status = 'RECONCILED', updated_at = :now WHERE x.tenant_id = :tenantId AND x.status = 'OPEN' AND x.attendance_id IN (SELECT a.id""" + OWED + """
                 \nAND r.warehouse_id = :w AND a.work_date = :d) AND NOT EXISTS (SELECT 1""" + OWED + " AND a.id = x.attendance_id AND d.id IS NULL)", map("now", now, "w", store, "d", r.date("reportDate")));
        clinic.event("DAY_REPORT", id, "SUBMITTED", "DRAFT", "SUBMITTED", found == 0 ? "Everything agreed" : found + " difference(s)");
        audit.record("DAY_REPORT_SUBMITTED", "DAY_REPORT", id, staff.actor() + " submitted " + r.str("reportNo") + ": " + lines.size() + " item(s) counted, " + found + " difference(s)");
        if (found > 0) {
            boolean high = value.compareTo(db.require("Hospital settings", "SELECT high_variance_value FROM hospital_profiles WHERE tenant_id = :tenantId", map()).dec("highVarianceValue")) >= 0;
            notifications.sendToOthers(NotificationEvent.STOCK_VARIANCE, high ? "CRITICAL" : "WARNING", found + " stock difference(s) in " + db.require("Store", "SELECT name FROM warehouses WHERE tenant_id = :tenantId AND id = :w", map("w", store)).str("name"), r.str("reportNo") + ", counted by " + staff.actor() + ".", "/hospital/accountability?report=" + id, null);
        }
        return report(id);
    }

    @Transactional(readOnly = true)
    public List<Row> reports(LocalDate from, LocalDate to, Long warehouseId, String status) {
        var mine = staff.visibleDepartments();
        List<Long> own = clinic.stores().stream().map(s -> s.lng("id")).toList();
        return db.list(REPORTS + " AND r.report_date BETWEEN :from AND :to AND (CAST(:w AS bigint) IS NULL OR r.warehouse_id = :w) AND (CAST(:s AS text) IS NULL OR r.status = :s) AND (:all OR r.warehouse_id IN (:own) OR (:review AND w.department_id IN (:deps))) ORDER BY r.report_date DESC, r.id DESC LIMIT 300",
                map("from", from == null ? staff.today().minusDays(29) : from, "to", to == null ? staff.today() : to, "w", warehouseId, "s", Clinic.text(status), "review", Principals.can("accountability.review"), "all", mine == null && (Principals.can("accountability.review") || Principals.can("hospital.reports.view")), "own", own.isEmpty() ? List.of(0L) : own, "deps", mine == null || mine.isEmpty() ? List.of(0L) : List.copyOf(mine)));
    }

    /** Approved by somebody other than the person who counted. */
    @Transactional
    public void approve(long id, String note) {
        Row r = db.require("Report", "SELECT * FROM day_reports WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        departmentAllowed(r.lng("warehouseId"));
        if (!"SUBMITTED".equals(r.str("status"))) throw ApiException.conflict("WRONG_STEP", "Only a submitted report can be approved.");
        if (Objects.equals(r.lng("submittedBy"), Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "Somebody other than the person who counted must approve the report.");
        db.update("UPDATE day_reports SET status = 'APPROVED', reviewed_by_name = :by, reviewed_at = :now, review_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("by", staff.actor(), "now", Clock.now(), "n", Clinic.text(note), "id", id));
        clinic.event("DAY_REPORT", id, "APPROVED", "SUBMITTED", "APPROVED", note);
        audit.record("DAY_REPORT_APPROVED", "DAY_REPORT", id, staff.actor() + " approved " + r.str("reportNo"));
    }

    // ------------------------------------------------------------------ differences

    private static final String VARIANCES = """
            \nSELECT v.*, l.product_name, l.unit_code, l.opening, l.receipts, l.transfers_in, l.returns, l.transfers_out, l.patient_use, l.department_use, l.wastage, l.corrections, l.expected, l.counted, l.variance AS count_difference, l.carried, l.unit_cost, l.note, r.report_no, r.report_date, r.submitted_by, r.submitted_by_name AS counted_by_name, r.submitted_at, r.opening_checked_by_name,
                   r.opening_movement_id, r.closing_movement_id, w.name AS store_name, d.name AS department_name, (SELECT COUNT(*) FROM variance_explanations x WHERE x.tenant_id = v.tenant_id AND x.variance_id = v.id) AS explanations, (SELECT COUNT(*) FROM variance_explanations x WHERE x.tenant_id = v.tenant_id AND x.variance_id = v.id AND x.status = 'REQUESTED') AS awaiting
              FROM stock_variances v JOIN day_report_lines l ON l.tenant_id = v.tenant_id AND l.id = v.report_line_id JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id JOIN warehouses w ON w.tenant_id = v.tenant_id AND w.id = v.warehouse_id LEFT JOIN departments d ON d.tenant_id = v.tenant_id AND d.id = v.department_id WHERE v.tenant_id = :tenantId""";
    static final String EXPLANATIONS = """
            \nSELECT x.*, e.full_name AS employee_name, e.user_id, v.variance_no, v.quantity, v.value, v.batch_no, p.name AS product_name, u.code AS unit_code, w.name AS store_name, r.report_date, r.report_no FROM variance_explanations x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id JOIN stock_variances v ON v.tenant_id = x.tenant_id AND v.id = x.variance_id
              JOIN products p ON p.tenant_id = v.tenant_id AND p.id = v.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id JOIN warehouses w ON w.tenant_id = v.tenant_id AND w.id = v.warehouse_id JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id WHERE x.tenant_id = :tenantId""";

    /** Who did what on each ledger entry. Being named here says a person handled the item, not that they are at fault. */
    static final String HANDLED = """
            \nSELECT m.id, m.movement_type, m.movement_date, m.created_at, m.product_id, m.batch_no, m.quantity, m.value, m.balance_quantity, m.source_type, m.source_id, m.source_number, m.notes, m.warehouse_id, c.full_name AS recorded_by, o.employee_id AS recorded_by_employee_id,
                   COALESCE((SELECT u.full_name FROM stock_transfers t JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.requested_by WHERE m.source_type = 'TRANSFER' AND t.tenant_id = m.tenant_id AND t.id = m.source_id), (SELECT x.prescriber FROM dispensings x WHERE m.source_type = 'DISPENSING' AND x.tenant_id = m.tenant_id AND x.id = m.source_id),
                            (SELECT u.full_name FROM goods_receipts g JOIN purchase_orders po ON po.tenant_id = g.tenant_id AND po.id = g.order_id JOIN users u ON u.tenant_id = po.tenant_id AND u.id = po.created_by WHERE m.source_type = 'GRN' AND g.tenant_id = m.tenant_id AND g.id = m.source_id)) AS initiated_by,
                   (SELECT u.full_name FROM goods_receipts g JOIN purchase_orders po ON po.tenant_id = g.tenant_id AND po.id = g.order_id JOIN users u ON u.tenant_id = po.tenant_id AND u.id = po.approved_by WHERE m.source_type = 'GRN' AND g.tenant_id = m.tenant_id AND g.id = m.source_id) AS approved_by,
                   COALESCE((SELECT u.full_name FROM stock_transfers t JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.dispatched_by WHERE m.source_type = 'TRANSFER' AND t.tenant_id = m.tenant_id AND t.id = m.source_id), (SELECT x.given_by_name FROM dispensings x WHERE m.source_type = 'DISPENSING' AND x.tenant_id = m.tenant_id AND x.id = m.source_id),
                            (SELECT x.used_by_name FROM stock_usages x WHERE m.source_type = 'STOCK_USAGE' AND x.tenant_id = m.tenant_id AND x.id = m.source_id)) AS issued_by,
                   COALESCE((SELECT y.confirmed_by_name FROM receipt_confirmations y WHERE y.tenant_id = m.tenant_id AND y.document_id = m.source_id AND y.document_type = CASE m.source_type WHEN 'TRANSFER' THEN 'TRANSFER' WHEN 'GRN' THEN 'SUPPLIER' ELSE 'DEPARTMENT' END), (SELECT x.received_by_name FROM dispensings x WHERE m.source_type = 'DISPENSING' AND x.tenant_id = m.tenant_id AND x.id = m.source_id),
                            (SELECT u.full_name FROM stock_transfers t JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.received_by WHERE m.source_type = 'TRANSFER' AND t.tenant_id = m.tenant_id AND t.id = m.source_id)) AS received_by,
                   COALESCE((SELECT x.patient_no FROM dispensings x WHERE m.source_type = 'DISPENSING' AND x.tenant_id = m.tenant_id AND x.id = m.source_id), (SELECT q.patient_no FROM stock_usages x JOIN patients q ON q.tenant_id = x.tenant_id AND q.id = x.patient_id WHERE m.source_type = 'STOCK_USAGE' AND x.tenant_id = m.tenant_id AND x.id = m.source_id)) AS patient_no,
                   (SELECT x.purpose FROM stock_usages x WHERE m.source_type = 'STOCK_USAGE' AND x.tenant_id = m.tenant_id AND x.id = m.source_id) AS purpose
              FROM stock_movements m LEFT JOIN users c ON c.tenant_id = m.tenant_id AND c.id = m.created_by LEFT JOIN LATERAL (SELECT e.id AS employee_id FROM employees e WHERE e.tenant_id = m.tenant_id AND e.user_id = m.created_by ORDER BY e.status, e.id LIMIT 1) o ON TRUE WHERE m.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public List<Row> variances(String status, LocalDate from, LocalDate to) {
        var mine = staff.visibleDepartments();
        return db.list(VARIANCES + " AND (CAST(:s AS text) IS NULL OR (:s = 'OPEN' AND v.status <> 'RESOLVED') OR v.status = :s) AND (CAST(:from AS date) IS NULL OR r.report_date >= :from) AND (CAST(:to AS date) IS NULL OR r.report_date <= :to) AND (:all OR v.department_id IN (:deps)) ORDER BY v.status = 'RESOLVED', ABS(v.value) DESC, v.id DESC LIMIT 300",
                map("s", Clinic.text(status), "from", from, "to", to, "all", mine == null, "deps", mine == null || mine.isEmpty() ? List.of(0L) : List.copyOf(mine)));
    }

    /** How the expected balance was reached, entry by entry, with everybody who handled the item and who was on duty. */
    @Transactional(readOnly = true)
    public Row variance(long id) {
        Row v = db.require("Difference", VARIANCES + " AND v.id = :id", map("id", id));
        departmentAllowed(v.lng("warehouseId"));
        Map<String, Object> p = map("w", v.lng("warehouseId"), "p", v.lng("productId"), "b", v.str("batchNo"), "open", v.lng("openingMovementId"), "close", v.lng("closingMovementId"), "id", id);
        v.put("entries", db.list("SELECT h.* FROM (" + HANDLED + " AND m.warehouse_id = :w AND m.product_id = :p AND m.batch_no IS NOT DISTINCT FROM CAST(:b AS text) AND m.id > :open AND m.id <= :close) h ORDER BY h.id", p));
        LocalDate day = v.date("reportDate");
        v.put("onDuty", v.lng("departmentId") == null ? List.of() : db.list("SELECT e.id AS employee_id, e.full_name, e.job_title, a.clock_in_at, a.clock_out_at FROM attendance_records a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id WHERE a.tenant_id = :tenantId AND e.department_id = :d AND a.work_date = :day ORDER BY a.clock_in_at", map("d", v.lng("departmentId"), "day", day)));
        v.put("custodian", v.lng("departmentId") == null ? null : db.one("SELECT e.id AS employee_id, e.full_name FROM departments d JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.head_employee_id WHERE d.tenant_id = :tenantId AND d.id = :d", map("d", v.lng("departmentId"))).orElse(null));
        v.put("explanationList", db.list(EXPLANATIONS + " AND x.variance_id = :id ORDER BY x.id", p));
        v.put("history", clinic.events("VARIANCE", id));
        v.put("earlier", db.list("SELECT v.variance_no, v.quantity, v.value, v.status, v.determination, r.report_date, r.submitted_by_name FROM stock_variances v JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id WHERE v.tenant_id = :tenantId AND v.warehouse_id = :w AND v.product_id = :p AND v.id < :id ORDER BY v.id DESC LIMIT 10", p));
        return v;
    }

    private Row investigate(long id) {
        Row v = db.require("Difference", "SELECT v.*, r.submitted_by FROM stock_variances v JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id WHERE v.tenant_id = :tenantId AND v.id = :id FOR UPDATE OF v", map("id", id));
        departmentAllowed(v.lng("warehouseId"));
        if ("RESOLVED".equals(v.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This difference has been settled.");
        return v;
    }

    private void variance(Row v, String to, String action, String note) {
        db.update("UPDATE stock_variances SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "now", Clock.now(), "id", v.lng("id")));
        clinic.event("VARIANCE", v.lng("id"), action, v.str("status"), to, note);
    }

    @Transactional
    public void progress(long id, String to, String note) {
        variance(investigate(id), to, to, note);
    }

    public record AskForm(@NotNull Long employeeId, Instant custodyFrom, Instant custodyTo, @Size(max = 80) String transactionRef, @NotBlank @Size(min = 5, max = 1000) String question, @Min(1) @Max(336) Integer hours) {}

    /** Asks one person for their account of what happened. It accuses nobody. */
    @Transactional
    public long ask(long varianceId, AskForm f) {
        Row v = investigate(varianceId), e = clinic.person(f.employeeId());
        if (db.count("SELECT COUNT(*) FROM variance_explanations WHERE tenant_id = :tenantId AND variance_id = :v AND employee_id = :e AND status = 'REQUESTED'", map("v", varianceId, "e", f.employeeId())) > 0) throw ApiException.conflict("ALREADY_ASKED", e.str("fullName") + " has already been asked.");
        Instant now = Clock.now();
        long id = db.insert("variance_explanations", map("variance_id", varianceId, "employee_id", f.employeeId(), "custody_from", f.custodyFrom(), "custody_to", f.custodyTo(), "transaction_ref", Clinic.text(f.transactionRef()), "question", f.question().trim(), "due_at", now.plus(f.hours() == null ? 24 : f.hours(), ChronoUnit.HOURS),
                "requested_by", Principals.userIdOrNull(), "requested_by_name", staff.actor(), "status", "REQUESTED", "created_at", now, "updated_at", now));
        variance(v, "EXPLANATION_REQUESTED", "EXPLANATION_REQUESTED", "From " + e.str("fullName"));
        if (e.lng("userId") != null) notifications.sendTo(List.of(e.lng("userId")), NotificationEvent.EXPLANATION_REQUESTED, "WARNING", "Please explain a stock difference", v.str("varianceNo") + ", asked by " + staff.actor() + ". You can also give evidence that clears you.", "/hospital/accountability?explain=" + id, null);
        return id;
    }

    public record ExplainForm(@NotBlank @Size(min = 10, max = 4000) String explanation, @Size(max = 2000) String happened, @Size(max = 255) String happenedWhen, @Size(max = 500) String people, @Size(max = 80) String responseRef, @Size(max = 2000) String facts, @Size(max = 1000) String correctiveAction, @Size(max = 1000) String preventiveAction,
                              @Size(max = 500) String witnesses, @Size(max = 4000) String exculpatory) {}

    @Transactional(readOnly = true)
    public Row explanation(long id) {
        Row x = db.require("Explanation", EXPLANATIONS + " AND x.id = :id", map("id", id));
        if (!Objects.equals(x.lng("userId"), Principals.userIdOrNull()) && !Principals.can("accountability.review")) throw ApiException.notFound("Explanation");
        return x;
    }

    /** Written once, by the person themselves. */
    @Transactional
    public void explain(long id, ExplainForm f) {
        Row x = db.require("Explanation", "SELECT x.*, e.user_id FROM variance_explanations x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND x.id = :id FOR UPDATE OF x", map("id", id));
        if (Principals.userIdOrNull() == null || !Objects.equals(x.lng("userId"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_YOURS", "Only the person who was asked can answer.");
        if (!"REQUESTED".equals(x.str("status"))) throw ApiException.conflict("ALREADY_ANSWERED", "You have already answered.");
        db.update("""
                UPDATE variance_explanations SET status = 'AWAITING_REVIEW', explanation = :a, happened = :b, happened_when = :c, people = :d, response_ref = :e, facts = :f, corrective_action = :g, preventive_action = :h, witnesses = :i, exculpatory = :j, submitted_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""",
                map("a", f.explanation().trim(), "b", Clinic.text(f.happened()), "c", Clinic.text(f.happenedWhen()), "d", Clinic.text(f.people()), "e", Clinic.text(f.responseRef()), "f", Clinic.text(f.facts()), "g", Clinic.text(f.correctiveAction()), "h", Clinic.text(f.preventiveAction()), "i", Clinic.text(f.witnesses()), "j", Clinic.text(f.exculpatory()), "now", Clock.now(), "id", id));
        clinic.event("VARIANCE", x.lng("varianceId"), "EXPLAINED", null, null, "By " + staff.actor());
        if (x.lng("requestedBy") != null) notifications.sendTo(List.of(x.lng("requestedBy")), NotificationEvent.EXPLANATION_ANSWERED, "INFO", "A stock difference was explained", "By " + staff.actor() + ".", "/hospital/accountability?variance=" + x.lng("varianceId"), null);
    }

    @Transactional
    public void review(long id, String decision, String note) {
        Row x = db.require("Explanation", "SELECT x.*, e.user_id FROM variance_explanations x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND x.id = :id FOR UPDATE OF x", map("id", id));
        staff.notOwn(x);
        Row v = db.require("Difference", "SELECT warehouse_id FROM stock_variances WHERE tenant_id = :tenantId AND id = :id", map("id", x.lng("varianceId")));
        departmentAllowed(v.lng("warehouseId"));
        if (List.of("REQUESTED", "CLOSED").contains(x.str("status"))) throw ApiException.rule("NOT_ANSWERED", "REQUESTED".equals(x.str("status")) ? "The person has not answered yet." : "This is closed.");
        if (Clinic.text(note) == null || note.trim().length() < 5) throw ApiException.rule("REASON_REQUIRED", "Write the reason for your decision.");
        db.update("UPDATE variance_explanations SET status = :s, reviewed_by_name = :by, reviewed_at = :now, review_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", decision, "by", staff.actor(), "now", Clock.now(), "n", note.trim(), "id", id));
        clinic.event("VARIANCE", x.lng("varianceId"), "EXPLANATION_" + decision, null, null, note.trim());
        if (x.lng("userId") != null) notifications.sendTo(List.of(x.lng("userId")), NotificationEvent.EXPLANATION_REQUESTED, "INFO", "Your explanation was reviewed", decision.toLowerCase().replace('_', ' ') + ".", "/hospital/accountability?explain=" + id, null);
    }

    public record DetermineForm(@NotNull @Pattern(regexp = "RECORDING_ERROR|COUNT_ERROR|UNRECORDED_USE|DAMAGE|LOSS|THEFT|UNEXPLAINED") String determination, @NotBlank @Size(min = 10, max = 2000) String note, @Size(max = 1000) String correctiveAction, boolean adjust) {}

    /** The finding of the investigation. Only here is stock corrected, once, by a numbered adjustment. */
    @Transactional
    public DocRef determine(long id, DetermineForm f) {
        Row v = investigate(id);
        if (Objects.equals(v.lng("submittedBy"), Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "Somebody other than the person who counted must settle the difference.");
        Long me = staff.me().map(e -> e.lng("id")).orElse(null);
        if (me != null && db.count("SELECT COUNT(*) FROM variance_explanations WHERE tenant_id = :tenantId AND variance_id = :v AND employee_id = :e", map("v", id, "e", me)) > 0) throw ApiException.forbidden("OWN_RECORD", "You were asked about this difference, so somebody else must settle it.");
        boolean less = v.dec("quantity").signum() < 0;
        if ("COUNT_ERROR".equals(f.determination()) && f.adjust()) throw ApiException.rule("NO_ADJUSTMENT", "If the count was wrong, the stock records are right and nothing is corrected.");
        if (List.of("UNRECORDED_USE", "DAMAGE", "LOSS", "THEFT", "UNEXPLAINED").contains(f.determination()) && !f.adjust()) throw ApiException.rule("ADJUSTMENT_NEEDED", "The stock records must be corrected to what is on the shelf.");
        if (!less && List.of("UNRECORDED_USE", "DAMAGE", "LOSS", "THEFT").contains(f.determination())) throw ApiException.rule("MORE_THAN_EXPECTED", "More was found than expected, so it was not used, damaged or lost.");
        DocRef doc = null;
        if (f.adjust()) {
            String reason = less && List.of("DAMAGE", "LOSS", "THEFT").contains(f.determination()) ? f.determination() : "CORRECTION";
            doc = stores.adjust(new StoreService.AdjustForm(v.lng("warehouseId"), reason, !less, List.of(new StoreService.Line(v.lng("productId"), v.dec("quantity").abs(), null, v.str("batchNo"), null)), Clinic.cut("Settles " + v.str("varianceNo") + ": " + f.note().trim(), 500)));
        }
        db.update("""
                UPDATE stock_variances SET status = 'RESOLVED', determination = :d, determination_note = :n, corrective_action = :c, determined_by_name = :by, determined_at = :now, adjustment_id = :a, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""",
                map("d", f.determination(), "n", f.note().trim(), "c", Clinic.text(f.correctiveAction()), "by", staff.actor(), "now", Clock.now(), "a", doc == null ? null : doc.id(), "id", id));
        clinic.event("VARIANCE", id, "RESOLVED", v.str("status"), "RESOLVED", f.determination());
        audit.record("VARIANCE_SETTLED", "VARIANCE", id, staff.actor() + " settled " + v.str("varianceNo") + " as " + f.determination().toLowerCase().replace('_', ' ') + ": " + f.note().trim());
        return doc;
    }

    // ------------------------------------------------------------------ the command centre

    @Transactional(readOnly = true)
    public Map<String, Object> centre(LocalDate date) {
        LocalDate day = date == null ? staff.today() : date;
        var mine = staff.visibleDepartments();
        Map<String, Object> p = map("day", day, "since", day.minusDays(29), "now", Clock.now(), "all", mine == null, "deps", mine == null || mine.isEmpty() ? List.of(0L) : List.copyOf(mine));
        String dep = " AND (:all OR w.department_id IN (:deps))", vdep = " AND (:all OR v.department_id IN (:deps))";
        List<Row> owed = db.list("SELECT z.* FROM (SELECT DISTINCT w.id AS warehouse_id, w.name AS store_name, e.id AS employee_id, e.full_name AS employee_name, a.work_date AS report_date, a.status AS attendance_status, a.clock_out_at, x.kind AS exception_kind, x.reason AS exception_reason" + OWED.replace(" WHERE a.tenant_id", " LEFT JOIN clock_out_exceptions x ON x.tenant_id = a.tenant_id AND x.attendance_id = a.id WHERE a.tenant_id")
                + " AND d.id IS NULL AND a.work_date BETWEEN CAST(:day AS date) - 6 AND :day" + dep + ") z ORDER BY z.report_date DESC, z.store_name", p);
        return map("date", day, "owed", owed,
                "today", db.require("Reports", "SELECT COUNT(DISTINCT r.warehouse_id) AS required, COUNT(DISTINCT r.warehouse_id) FILTER (WHERE d.id IS NOT NULL) AS submitted" + OWED + " AND a.work_date = :day" + dep, p),
                "open", db.require("Differences", "SELECT COUNT(*) AS n, COALESCE(SUM(-v.value) FILTER (WHERE v.quantity < 0), 0) AS short_value, COALESCE(SUM(v.value) FILTER (WHERE v.quantity > 0), 0) AS over_value, COUNT(*) FILTER (WHERE v.status = 'ESCALATED') AS escalated FROM stock_variances v WHERE v.tenant_id = :tenantId AND v.status <> 'RESOLVED'" + vdep, p),
                "explanations", db.require("Explanations", "SELECT COUNT(*) FILTER (WHERE x.status = 'REQUESTED') AS waiting, COUNT(*) FILTER (WHERE x.status = 'REQUESTED' AND x.due_at < :now) AS late, COUNT(*) FILTER (WHERE x.status IN ('SUBMITTED','AWAITING_REVIEW')) AS to_review FROM variance_explanations x JOIN stock_variances v ON v.tenant_id = x.tenant_id AND v.id = x.variance_id WHERE x.tenant_id = :tenantId" + vdep, p),
                "exceptions", db.list("SELECT x.*, e.full_name AS employee_name, e.department_id FROM clock_out_exceptions x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = :tenantId AND (x.status = 'OPEN' OR x.approved_at IS NULL) AND (:all OR e.department_id IN (:deps)) ORDER BY x.id DESC LIMIT 50", p),
                "departments", db.list("""
                        SELECT w.id AS warehouse_id, w.name AS store_name, d.name AS department_name, (SELECT MAX(r.report_date) FROM day_reports r WHERE r.tenant_id = w.tenant_id AND r.warehouse_id = w.id AND r.status <> 'DRAFT') AS last_report, (SELECT COALESCE(SUM(b.total_value), 0) FROM stock_balances b WHERE b.tenant_id = w.tenant_id AND b.warehouse_id = w.id) AS stock_value,
                               (SELECT COALESCE(SUM(-m.value), 0) FROM stock_movements m WHERE m.tenant_id = w.tenant_id AND m.warehouse_id = w.id AND m.movement_date BETWEEN :since AND :day AND m.movement_type IN ('DISPENSE','PATIENT_USE','DEPARTMENT_USE','DEPARTMENT_ISSUE')) AS used_value,
                               (SELECT COALESCE(SUM(-m.value), 0) FROM stock_movements m WHERE m.tenant_id = w.tenant_id AND m.warehouse_id = w.id AND m.movement_date BETWEEN :since AND :day AND m.movement_type IN ('WASTAGE','DAMAGE')) AS wasted_value,
                               (SELECT COUNT(*) FROM stock_variances v WHERE v.tenant_id = w.tenant_id AND v.warehouse_id = w.id AND v.status <> 'RESOLVED') AS open_differences, (SELECT COALESCE(SUM(-v.value), 0) FROM stock_variances v WHERE v.tenant_id = w.tenant_id AND v.warehouse_id = w.id AND v.status <> 'RESOLVED' AND v.quantity < 0) AS short_value
                          FROM warehouses w LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE'""" + dep + " ORDER BY short_value DESC, w.name", p),
                "trend", db.list("SELECT r.report_date AS day, COALESCE(SUM(-v.value) FILTER (WHERE v.quantity < 0), 0) AS short_value, COALESCE(SUM(v.value) FILTER (WHERE v.quantity > 0), 0) AS over_value, COUNT(v.id) AS differences FROM day_reports r LEFT JOIN stock_variances v ON v.tenant_id = r.tenant_id AND v.report_id = r.id JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id WHERE r.tenant_id = :tenantId AND r.status <> 'DRAFT' AND r.report_date BETWEEN :since AND :day" + dep + " GROUP BY r.report_date ORDER BY r.report_date", p),
                "items", db.list("SELECT p.name AS product_name, u.code AS unit_code, COUNT(*) AS times, SUM(v.quantity) AS quantity, SUM(v.value) AS value FROM stock_variances v JOIN products p ON p.tenant_id = v.tenant_id AND p.id = v.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id WHERE v.tenant_id = :tenantId AND v.created_at >= :since AND v.quantity < 0" + vdep + " GROUP BY p.name, u.code ORDER BY SUM(v.value) LIMIT 15", p));
    }

    /** Run by the daily job: supervisors hear about yesterday's missing reports and late explanations, once. */
    @Transactional
    public void remind() {
        LocalDate day = staff.today().minusDays(1);
        for (Row o : db.list("SELECT w.id, w.name, string_agg(DISTINCT e.full_name, ', ') AS people" + OWED + " AND d.id IS NULL AND a.work_date = :d GROUP BY w.id, w.name", map("d", day))) {
            notifications.send(NotificationEvent.REPORT_OVERDUE, "WARNING", "No end-of-day report from " + o.str("name"), "For " + day + ". On duty: " + Clinic.cut(o.str("people"), 300) + ".", "/hospital/accountability", "report-overdue:" + o.lng("id") + ":" + day, null);
        }
        for (Row x : db.list(EXPLANATIONS + " AND x.status = 'REQUESTED' AND x.due_at < :now", map("now", Clock.now()))) {
            notifications.send(NotificationEvent.EXPLANATION_ANSWERED, "WARNING", "An explanation is overdue", x.str("varianceNo") + ", asked of " + x.str("employeeName") + ".", "/hospital/accountability?variance=" + x.lng("varianceId"), "explanation-late:" + x.lng("id"), null);
        }
    }
}
