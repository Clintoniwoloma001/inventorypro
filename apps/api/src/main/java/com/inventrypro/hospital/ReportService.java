package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Row;
import com.inventrypro.documents.Doc;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Hospital reports. Each is one table of named columns, so the screen, the spreadsheet and the PDF always show the same
 * figures. What a reader sees follows the same departments, branches and cost permissions as everywhere else.
 */
@Service("hospitalReports")
@RequiredArgsConstructor
public class ReportService {
    private static final int MAX_ROWS = 20_000;

    private final TenantDb db;
    private final AttendanceService attendance;
    private final AttendanceInsights insights;
    private final StoreService stores;
    private final Staff staff;
    private final OrgSettings settings;
    private final DocumentService documents;
    private final AuditService audit;

    /** type: text, date, time, number, money, percent. */
    public record Column(String key, String label, String type) {}

    public record Filter(LocalDate from, LocalDate to, Long departmentId, Long warehouseId, Long supplierId, Long employeeId, Long patientId, Long branchId) {}

    public record Report(String key, String title, List<Column> columns, List<? extends Map<String, Object>> rows, Map<String, Object> totals, Filter filter) {}

    public record Section(String title, List<Column> columns, List<? extends Map<String, Object>> rows) {}

    public record File(byte[] bytes, String name, String contentType) {}

    private enum Kind {
        ATTENDANCE_DAILY("Attendance register", "People", "hospital.attendance.view", true),
        ATTENDANCE_SUMMARY("Attendance summary", "People", "hospital.attendance.view", true),
        LATE_ARRIVALS("Late arrivals", "People", "hospital.attendance.view", true),
        ABSENTEEISM("Absenteeism", "People", "hospital.attendance.view", true),
        SHIFT_COMPLIANCE("Shift compliance by department", "People", "hospital.attendance.view", true),
        STAFF_REGISTER("Staff register", "People", "hospital.staff.view", false),
        LEAVE("Leave", "People", "hospital.staff.view", true),
        DISPENSING("Drugs and consumables given to patients", "Dispensing", "hospital.dispensing.view", true),
        EARLY_REFILLS("Dispensed before the refill date", "Dispensing", "hospital.dispensing.view", true),
        DEPARTMENT_ISSUES("Stock issued to departments", "Dispensing", "hospital.dispensing.view", true),
        STOCK_BALANCE("Stock balance", "Stores", "inventory.view", false),
        STOCK_MOVEMENT("Stock movement", "Stores", "inventory.movements", true),
        BATCH_EXPIRY("Batches and expiry", "Stores", "inventory.view", false),
        REQUISITIONS("Requisitions", "Procurement", "hospital.procurement.view_all", true),
        PURCHASE_ORDERS("Purchase orders", "Procurement", "purchases.view", true),
        SUPPLIER_PERFORMANCE("Supplier performance", "Procurement", "purchases.view", true),
        OUTSTANDING_INVOICES("Outstanding supplier invoices", "Procurement", "purchases.view", false),
        EXPENSES("Expense requests", "Money", "expenses.view", true),
        EXPENSES_BY_DEPARTMENT("Expenses by department", "Money", "expenses.view", true),
        MANAGEMENT_SUMMARY("Management summary", "Management", "dashboard.financial", true);

        final String title;
        final String group;
        final String permission;
        final boolean dated;

        Kind(String title, String group, String permission, boolean dated) {
            this.title = title;
            this.group = group;
            this.permission = permission;
            this.dated = dated;
        }

        /** Hospital-wide figures need the reports permission; a supervisor can always report on the area they run. */
        boolean allowed() {
            return Principals.can(permission) && (Principals.can("hospital.reports.view") || List.of("hospital.attendance.view", "hospital.dispensing.view", "hospital.staff.view").contains(permission));
        }
    }

    public List<Map<String, Object>> available() {
        return Arrays.stream(Kind.values()).filter(Kind::allowed).map(k -> map("key", k.name(), "title", k.title, "group", k.group, "dated", k.dated)).toList();
    }

    private static final String ATTENDANCE_COLUMNS = "expected:Expected days:number;completed:Days completed:number;half:Half days (left early):number;lateDays:Late days:number;lateMinutes:Late minutes:number;absent:Absent days:number;"
            + "missing:No clock-out:number;leaveDays:Leave days:number;attendanceRate:Attendance:percent;punctuality:Punctuality:percent";

    private static AttendanceInsights.Scope scope(Filter f) {
        return new AttendanceInsights.Scope(f.from(), f.to(), f.branchId(), f.departmentId(), f.employeeId());
    }

    public static List<Column> columns(String spec) {
        return Arrays.stream(spec.split(";")).map(s -> s.split(":")).map(a -> new Column(a[0], a[1], a.length > 2 ? a[2] : "text")).toList();
    }

    @Transactional(readOnly = true)
    public Report run(String key, Filter in) {
        Kind k;
        try {
            k = Kind.valueOf(key);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound("Report");
        }
        if (!k.allowed()) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot open this report.");
        LocalDate today = settings.today(), to = in.to() == null ? today : in.to(), from = in.from() == null ? to.withDayOfMonth(1) : in.from();
        if (to.isBefore(from) || from.plusDays(366).isBefore(to)) throw ApiException.badRequest("DATES", "Choose a period of up to one year.");
        Filter f = new Filter(from, to, in.departmentId(), in.warehouseId(), in.supplierId(), in.employeeId(), in.patientId(), in.branchId());
        Map<String, Object> p = BranchScope.params(staff.scope(map("from", from, "to", to, "d", f.departmentId(), "w", f.warehouseId(), "s", f.supplierId(), "e", f.employeeId(), "pt", f.patientId(), "today", today, "zone", staff.zone().getId())));
        boolean cost = Principals.can("products.view_cost");
        String cols;
        List<? extends Map<String, Object>> rows;
        switch (k) {
            case ATTENDANCE_DAILY -> {
                cols = "workDate:Date:date;employeeNo:Staff no;employeeName:Name;departmentName:Department;branchName:Branch;shiftName:Shift;clockInAt:In:time;clockOutAt:Out:time;minutesLate:Late (min):number;minutesEarly:Left early (min):number;hours:Hours:number;state:Status";
                rows = days(f);
            }
            case LATE_ARRIVALS -> {
                cols = "workDate:Date:date;employeeNo:Staff no;employeeName:Name;departmentName:Department;shiftName:Shift;startsAt:Expected:time;clockInAt:In:time;minutesLate:Late (min):number";
                rows = days(f).stream().filter(r -> r.get("minutesLate") != null && r.integer("minutesLate") > 0).toList();
            }
            case ABSENTEEISM -> {
                cols = "workDate:Date:date;employeeNo:Staff no;employeeName:Name;departmentName:Department;shiftName:Shift;state:Status";
                rows = days(f).stream().filter(r -> "ABSENT".equals(r.str("day")) || "LEAVE_PENDING".equals(r.str("day"))).toList();
            }
            case ATTENDANCE_SUMMARY -> {
                cols = "employeeNo:Staff no;employeeName:Name;departmentName:Department;branchName:Branch;" + ATTENDANCE_COLUMNS;
                AttendanceInsights.Summary sum = insights.summary(scope(f));
                return new Report(k.name(), k.title, columns(cols), sum.staff(), sum.totals(), f);
            }
            case SHIFT_COMPLIANCE -> {
                cols = "departmentName:Department;shifts:Shifts due:number;worked:Attended:number;onTime:On time:number;late:Late:number;absent:Absent:number;leave:On leave:number;rate:Attendance:percent;punctual:Punctuality:percent";
                rows = summary(f, true);
            }
            case STAFF_REGISTER -> {
                cols = "employeeNo:Staff no;fullName:Name;jobTitle:Job title;departmentName:Department;employmentType:Employment;phone:Phone;email:Email;hiredOn:Joined:date;licenceNo:Licence no;status:Status";
                rows = db.list("""
                        SELECT e.employee_no, e.full_name, e.job_title, d.name AS department_name, e.employment_type, e.phone, e.email, e.hired_on, e.licence_no, e.status FROM employees e
                          LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                         WHERE e.tenant_id = :tenantId AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d)""" + staff.clause("e") + " ORDER BY d.name, e.full_name", p);
            }
            case LEAVE -> {
                cols = "requestNo:Request;employeeName:Name;departmentName:Department;leaveType:Leave;fromDate:From:date;toDate:To:date;days:Days:number;status:Status;decidedByName:Decided by";
                rows = db.list("""
                        SELECT l.request_no, e.full_name AS employee_name, d.name AS department_name, t.name AS leave_type, l.from_date, l.to_date, l.days, l.status, u.full_name AS decided_by_name FROM leave_requests l
                          JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                          LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id LEFT JOIN users u ON u.tenant_id = l.tenant_id AND u.id = l.decided_by
                         WHERE l.tenant_id = :tenantId AND l.from_date <= :to AND l.to_date >= :from AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d) AND (CAST(:e AS bigint) IS NULL OR e.id = :e)"""
                        + staff.clause("e") + " ORDER BY l.from_date, e.full_name", p);
            }
            case DISPENSING, EARLY_REFILLS -> {
                boolean early = k == Kind.EARLY_REFILLS;
                cols = "createdAt:Time:time;dispenseNo:Record;patientNo:Patient ID;patientName:Patient;productName:Item;quantity:Quantity:number;unitCode:Unit;batchNo:Batch;nextRefillDate:Next refill:date;"
                        + (early ? "previousRefillDate:Was due:date;earlyReason:Reason;" : "returned:Returned:number;") + "givenByName:Given by;receivedByName:Taken by;receivedByRelation:Relation" + (cost && !early ? ";value:Value:money" : "");
                rows = db.list("""
                        SELECT d.created_at, d.dispense_no, d.patient_no, d.patient_name, l.product_name, l.quantity, l.unit_code, l.batch_no, l.next_refill_date, l.previous_refill_date, l.early_reason, d.given_by_name,
                               d.received_by_name, d.received_by_relation, l.value, COALESCE((SELECT SUM(r.quantity) FROM dispensing_lines r WHERE r.tenant_id = l.tenant_id AND r.original_line_id = l.id), 0) AS returned
                          FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id
                         WHERE l.tenant_id = :tenantId AND d.kind = 'PATIENT' AND d.dispensed_on BETWEEN :from AND :to AND (CAST(:w AS bigint) IS NULL OR d.warehouse_id = :w) AND (CAST(:pt AS bigint) IS NULL OR d.patient_id = :pt)"""
                        + (early ? " AND l.early_refill" : "") + BranchScope.clause("d.branch_id") + " ORDER BY d.id, l.line_no", p);
            }
            case DEPARTMENT_ISSUES -> {
                cols = "createdAt:Time:time;dispenseNo:Record;departmentName:Department;productName:Item;quantity:Quantity:number;unitCode:Unit;batchNo:Batch;givenByName:Issued by;receivedByName:Collected by" + (cost ? ";value:Value:money" : "");
                rows = db.list("""
                        SELECT d.created_at, d.dispense_no, d.department_name, l.product_name, l.quantity, l.unit_code, l.batch_no, d.given_by_name, d.received_by_name, l.value FROM dispensing_lines l
                          JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id
                         WHERE l.tenant_id = :tenantId AND d.kind = 'DEPARTMENT' AND d.dispensed_on BETWEEN :from AND :to AND (CAST(:w AS bigint) IS NULL OR d.warehouse_id = :w) AND (CAST(:d AS bigint) IS NULL OR d.department_id = :d)"""
                        + BranchScope.clause("d.branch_id") + " ORDER BY d.id, l.line_no", p);
            }
            case STOCK_BALANCE -> {
                cols = "sku:Code;name:Item;categoryName:Category;warehouseName:Store;quantity:Quantity:number;unitCode:Unit;reorderLevel:Reorder at:number" + (cost ? ";value:Value:money" : "");
                rows = db.list("""
                        SELECT p.sku, p.name, c.name AS category_name, w.name AS warehouse_name, b.quantity, u.code AS unit_code, p.reorder_level, b.total_value AS value FROM stock_balances b
                          JOIN products p ON p.tenant_id = b.tenant_id AND p.id = b.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                          LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                         WHERE b.tenant_id = :tenantId AND p.deleted_at IS NULL AND (CAST(:w AS bigint) IS NULL OR b.warehouse_id = :w)""" + BranchScope.clause("w.branch_id") + " ORDER BY p.name, w.name", p);
            }
            case STOCK_MOVEMENT -> {
                cols = "createdAt:Time:time;productName:Item;warehouseName:Store;movementType:Movement;sourceNumber:Document;batchNo:Batch;quantity:Quantity:number;balanceQuantity:Balance:number;createdByName:By" + (cost ? ";value:Value:money" : "");
                rows = db.list("""
                        SELECT m.created_at, p.name AS product_name, w.name AS warehouse_name, m.movement_type, m.source_number, m.batch_no, m.quantity, m.balance_quantity, m.value, u.full_name AS created_by_name FROM stock_movements m
                          JOIN products p ON p.tenant_id = m.tenant_id AND p.id = m.product_id JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id LEFT JOIN users u ON u.tenant_id = m.tenant_id AND u.id = m.created_by
                         WHERE m.tenant_id = :tenantId AND m.movement_date BETWEEN :from AND :to AND (CAST(:w AS bigint) IS NULL OR m.warehouse_id = :w)""" + BranchScope.clause("m.branch_id") + " ORDER BY m.id LIMIT " + (MAX_ROWS + 1), p);
            }
            case BATCH_EXPIRY -> {
                cols = "productName:Item;batchNo:Batch;warehouseName:Store;quantity:Quantity:number;unitCode:Unit;expiryDate:Expires:date;daysLeft:Days left:number;state:Status";
                rows = stores.batches(null, f.warehouseId(), null).stream().map(b -> {
                    Long left = b.get("expiryDate") == null ? null : java.time.temporal.ChronoUnit.DAYS.between(today, b.date("expiryDate"));
                    return b.with("daysLeft", left).with("state", left == null ? "No expiry date" : left < 0 ? "Expired" : left <= 90 ? "Expiring soon" : "In date");
                }).toList();
            }
            case REQUISITIONS -> {
                cols = "requisitionNo:Requisition;createdAt:Raised:time;title:For;categoryName:Category;departmentName:Department;requesterName:Raised by;amount:Amount:money;status:Status;approvedAt:Decided:time;orderNo:Order";
                rows = db.list("""
                        SELECT r.requisition_no, r.created_at, r.title, r.category AS category_name, d.name AS department_name, u.full_name AS requester_name, COALESCE(a.amount, r.estimated_total) AS amount, r.status, a.completed_at AS approved_at,
                               (SELECT STRING_AGG(o.order_no, ', ') FROM purchase_orders o WHERE o.tenant_id = r.tenant_id AND o.requisition_id = r.id) AS order_no FROM purchase_requisitions r
                          LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by
                          LEFT JOIN approval_requests a ON a.tenant_id = r.tenant_id AND a.document_type = 'REQUISITION' AND a.document_id = r.id
                         WHERE r.tenant_id = :tenantId AND CAST((r.created_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) BETWEEN :from AND :to AND (CAST(:d AS bigint) IS NULL OR r.department_id = :d)""" + BranchScope.clause("r.branch_id") + " ORDER BY r.id", p);
            }
            case PURCHASE_ORDERS -> {
                cols = "orderNo:Order;orderDate:Date:date;supplierName:Supplier;requisitionNo:Requisition;expectedDate:Expected:date;status:Status;received:Received:percent;total:Total:money";
                rows = db.list("""
                        SELECT o.order_no, o.order_date, s.name AS supplier_name, r.requisition_no, o.expected_date, o.status, o.total,
                               (SELECT ROUND(100 * SUM(l.received_quantity) / NULLIF(SUM(l.base_quantity), 0), 1) FROM purchase_order_lines l WHERE l.tenant_id = o.tenant_id AND l.order_id = o.id) AS received FROM purchase_orders o
                          JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id LEFT JOIN purchase_requisitions r ON r.tenant_id = o.tenant_id AND r.id = o.requisition_id
                         WHERE o.tenant_id = :tenantId AND o.order_date BETWEEN :from AND :to AND (CAST(:s AS bigint) IS NULL OR o.supplier_id = :s)""" + BranchScope.clause("o.branch_id") + " ORDER BY o.id", p);
            }
            case SUPPLIER_PERFORMANCE -> {
                cols = "supplierName:Supplier;orders:Orders:number;ordered:Ordered:money;delivered:Delivered:number;onTime:On time:number;onTimeRate:On time rate:percent;averageDays:Average days:number;quotations:Quotations:number;won:Won:number";
                rows = db.list("""
                        SELECT s.name AS supplier_name, COUNT(o.id) AS orders, COALESCE(SUM(o.total), 0) AS ordered, COUNT(g.last_on) AS delivered, COUNT(*) FILTER (WHERE g.last_on <= o.expected_date) AS on_time,
                               ROUND(100.0 * COUNT(*) FILTER (WHERE g.last_on <= o.expected_date) / NULLIF(COUNT(*) FILTER (WHERE g.last_on IS NOT NULL AND o.expected_date IS NOT NULL), 0), 1) AS on_time_rate,
                               ROUND(AVG(g.last_on - o.order_date), 1) AS average_days,
                               (SELECT COUNT(*) FROM supplier_quotations q WHERE q.tenant_id = s.tenant_id AND q.supplier_id = s.id AND q.quoted_on BETWEEN :from AND :to) AS quotations,
                               (SELECT COUNT(*) FROM supplier_quotations q JOIN purchase_requisitions r ON r.tenant_id = q.tenant_id AND r.quotation_id = q.id AND r.status = 'ORDERED' WHERE q.tenant_id = s.tenant_id AND q.supplier_id = s.id AND q.quoted_on BETWEEN :from AND :to) AS won
                          FROM suppliers s JOIN purchase_orders o ON o.tenant_id = s.tenant_id AND o.supplier_id = s.id AND o.status NOT IN ('DRAFT','CANCELLED') AND o.order_date BETWEEN :from AND :to
                          LEFT JOIN LATERAL (SELECT MAX(x.received_on) AS last_on FROM goods_receipts x WHERE x.tenant_id = o.tenant_id AND x.order_id = o.id AND NOT EXISTS
                               (SELECT 1 FROM purchase_order_lines l WHERE l.tenant_id = o.tenant_id AND l.order_id = o.id AND l.received_quantity < l.base_quantity)) g ON TRUE
                         WHERE s.tenant_id = :tenantId AND (CAST(:s AS bigint) IS NULL OR s.id = :s)""" + BranchScope.clause("o.branch_id") + " GROUP BY s.tenant_id, s.id, s.name ORDER BY s.name", p);
            }
            case OUTSTANDING_INVOICES -> {
                cols = "docNumber:Bill;supplierInvoiceNo:Supplier's no;supplierName:Supplier;docDate:Date:date;dueDate:Due:date;overdue:Days overdue:number;amount:Amount:money;openAmount:Outstanding:money";
                rows = db.list("""
                        SELECT i.doc_number, b.supplier_invoice_no, s.name AS supplier_name, i.doc_date, i.due_date, GREATEST(CAST(:today AS date) - i.due_date, 0) AS overdue, i.amount, i.open_amount FROM open_items i
                          JOIN suppliers s ON s.tenant_id = i.tenant_id AND s.id = i.supplier_id JOIN supplier_invoices b ON b.tenant_id = i.tenant_id AND b.bill_no = i.doc_number
                         WHERE i.tenant_id = :tenantId AND i.party_type = 'SUPPLIER' AND i.open_amount > 0 AND (CAST(:s AS bigint) IS NULL OR i.supplier_id = :s)""" + BranchScope.clause("i.branch_id") + " ORDER BY i.due_date, i.id", p);
            }
            case EXPENSES -> {
                cols = "requestNo:Request;createdAt:Raised:time;kind:Kind;departmentName:Department;categoryName:Category;description:Description;requesterName:Raised by;status:Status;paidAt:Paid:time;amount:Amount:money";
                rows = db.list("""
                        SELECT r.request_no, r.created_at, r.kind, d.name AS department_name, a.name AS category_name, r.description, u.full_name AS requester_name, r.status, r.paid_at, r.amount FROM expense_requests r
                          JOIN accounts a ON a.tenant_id = r.tenant_id AND a.id = r.expense_account_id LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by
                         WHERE r.tenant_id = :tenantId AND CAST((r.created_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) BETWEEN :from AND :to AND (CAST(:d AS bigint) IS NULL OR r.department_id = :d)""" + BranchScope.clause("r.branch_id") + " ORDER BY r.id", p);
            }
            case EXPENSES_BY_DEPARTMENT -> {
                cols = "departmentName:Department;categoryName:Category;requests:Requests:number;paid:Paid:money;approved:Approved, not paid:money;pending:Waiting for approval:money";
                rows = db.list("""
                        SELECT d.name AS department_name, a.name AS category_name, COUNT(*) AS requests, COALESCE(SUM(r.amount) FILTER (WHERE r.status = 'PAID'), 0) AS paid, COALESCE(SUM(r.amount) FILTER (WHERE r.status = 'APPROVED'), 0) AS approved,
                               COALESCE(SUM(r.amount) FILTER (WHERE r.status IN ('SUBMITTED','RETURNED')), 0) AS pending FROM expense_requests r JOIN accounts a ON a.tenant_id = r.tenant_id AND a.id = r.expense_account_id
                          LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id
                         WHERE r.tenant_id = :tenantId AND CAST((r.created_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) BETWEEN :from AND :to AND (CAST(:d AS bigint) IS NULL OR r.department_id = :d)""" + BranchScope.clause("r.branch_id") + " GROUP BY d.name, a.name ORDER BY d.name, a.name", p);
            }
            default -> {
                cols = "area:Area;measure:Measure;value:Value";
                rows = management(f, p);
            }
        }
        List<Column> columns = columns(cols);
        if (rows.size() > MAX_ROWS) throw ApiException.rule("REPORT_TOO_LARGE", "That is more than " + MAX_ROWS + " lines. Choose a shorter period.");
        Map<String, Object> totals = new LinkedHashMap<>();
        for (Column c : columns) {
            if (!"money".equals(c.type())) continue;
            totals.put(c.key(), rows.stream().map(r -> (BigDecimal) r.get(c.key())).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        return new Report(k.name(), k.title, columns, rows, totals, f);
    }

    private static final Map<String, String> DAYS = Map.of("PRESENT", "Present", "LATE", "Late", "LEFT_EARLY", "Left early", "ABSENT", "Absent", "ON_LEAVE", "On leave", "LEAVE_PENDING", "Absent, leave not approved", "MISSING_OUT", "No clock-out",
            "SCHEDULED", "Scheduled", "NOT_IN_YET", "Not in yet");

    private List<Row> days(Filter f) {
        if (f.employeeId() != null) staff.visible(f.employeeId());
        List<Row> out = attendance.days(f.from(), f.to(), f.branchId(), f.departmentId(), f.employeeId());
        for (Row r : out) {
            r.put("state", DAYS.getOrDefault(r.str("day"), r.str("day")) + (r.str("leaveType") == null ? "" : " (" + r.str("leaveType") + ")"));
            r.put("hours", hours(r.get("minutesWorked") == null ? 0 : r.integer("minutesWorked")));
        }
        return out;
    }

    private static BigDecimal hours(int minutes) {
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal percent(long part, long whole) {
        return whole == 0 ? null : BigDecimal.valueOf(100 * part).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }

    private List<Row> summary(Filter f, boolean byDepartment) {
        Map<String, List<Row>> groups = new LinkedHashMap<>();
        for (Row r : days(f)) {
            if (List.of("SCHEDULED", "NOT_IN_YET").contains(r.str("day"))) continue;
            groups.computeIfAbsent(byDepartment ? String.valueOf(r.str("departmentName")) : String.valueOf(r.lng("employeeId")), x -> new ArrayList<>()).add(r);
        }
        List<Row> out = new ArrayList<>();
        for (List<Row> g : groups.values()) {
            Row first = g.getFirst();
            long rostered = g.stream().filter(r -> r.lng("assignmentId") != null && !"ON_LEAVE".equals(r.str("day"))).count(), worked = g.stream().filter(r -> r.get("clockInAt") != null).count(),
                    due = g.stream().filter(r -> r.lng("assignmentId") != null && r.get("clockInAt") != null).count(), late = g.stream().filter(r -> r.get("minutesLate") != null && r.integer("minutesLate") > 0).count(),
                    absent = g.stream().filter(r -> List.of("ABSENT", "LEAVE_PENDING").contains(r.str("day"))).count();
            out.add(new Row().with("employeeNo", first.str("employeeNo")).with("employeeName", first.str("employeeName")).with("departmentName", first.str("departmentName") == null ? "No department" : first.str("departmentName"))
                    .with("shifts", rostered).with("worked", byDepartment ? due : worked).with("onTime", due - late < 0 ? 0 : due - late).with("late", late).with("absent", absent)
                    .with("minutesLate", g.stream().mapToInt(r -> r.get("minutesLate") == null ? 0 : r.integer("minutesLate")).sum())
                    .with("leave", g.stream().filter(r -> "ON_LEAVE".equals(r.str("day"))).count()).with("missing", g.stream().filter(r -> "MISSING_OUT".equals(r.str("day"))).count())
                    .with("hours", hours(g.stream().mapToInt(r -> r.get("minutesWorked") == null ? 0 : r.integer("minutesWorked")).sum())).with("rate", percent(due, rostered)).with("punctual", percent(Math.max(due - late, 0), due)));
        }
        out.sort(java.util.Comparator.comparing((Row r) -> r.str("departmentName")).thenComparing(r -> String.valueOf(r.str("employeeName"))));
        return out;
    }

    private List<Row> management(Filter f, Map<String, Object> p) {
        List<Row> out = new ArrayList<>();
        long rostered = 0, attended = 0, late = 0;
        for (Row r : summary(f, true)) {
            rostered += ((Number) r.get("shifts")).longValue();
            attended += ((Number) r.get("worked")).longValue();
            late += ((Number) r.get("late")).longValue();
        }
        add(out, "People", "Active staff", db.count("SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId AND status = 'ACTIVE'", map()));
        add(out, "People", "Shifts due / attended", rostered + " / " + attended);
        add(out, "People", "Attendance rate", percent(attended, rostered) == null ? "No shifts" : percent(attended, rostered) + "%");
        add(out, "People", "Late arrivals", late);
        add(out, "People", "Leave requests waiting", db.count("SELECT COUNT(*) FROM leave_requests WHERE tenant_id = :tenantId AND status = 'PENDING'", map()));
        String b = BranchScope.clause("w.branch_id");
        add(out, "Stores", "Stock value", money(db.decimal("SELECT COALESCE(SUM(b.total_value), 0) FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id WHERE b.tenant_id = :tenantId" + b, p)));
        for (String[] m : new String[][] {{"DISPENSE", "Given to patients"}, {"DEPARTMENT_ISSUE", "Issued to departments"}, {"DAMAGE", "Damaged or expired"}, {"PURCHASE_RECEIPT", "Received from suppliers"}}) {
            Map<String, Object> q = new java.util.HashMap<>(p);
            q.put("m", m[0]);
            add(out, "Stores", m[1], money(db.decimal("SELECT COALESCE(SUM(ABS(w.value)), 0) FROM stock_movements w WHERE w.tenant_id = :tenantId AND w.movement_type = :m AND w.movement_date BETWEEN :from AND :to" + b, q)));
        }
        add(out, "Dispensing", "Patients served", db.count("SELECT COUNT(DISTINCT w.patient_id) FROM dispensings w WHERE w.tenant_id = :tenantId AND w.kind = 'PATIENT' AND w.dispensed_on BETWEEN :from AND :to" + b, p));
        add(out, "Dispensing", "Dispensed before refill date", db.count("SELECT COUNT(*) FROM dispensings w WHERE w.tenant_id = :tenantId AND w.early_refill AND w.dispensed_on BETWEEN :from AND :to" + b, p));
        add(out, "Procurement", "Requisitions raised", db.count("SELECT COUNT(*) FROM purchase_requisitions w WHERE w.tenant_id = :tenantId AND CAST((w.created_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) BETWEEN :from AND :to" + b, p));
        add(out, "Procurement", "Waiting for approval", db.count("SELECT COUNT(*) FROM purchase_requisitions w WHERE w.tenant_id = :tenantId AND w.status = 'SUBMITTED'" + b, p));
        add(out, "Procurement", "Orders placed", money(db.decimal("SELECT COALESCE(SUM(w.total), 0) FROM purchase_orders w WHERE w.tenant_id = :tenantId AND w.status NOT IN ('DRAFT','CANCELLED') AND w.order_date BETWEEN :from AND :to" + b, p)));
        add(out, "Money", "Owed to suppliers", money(db.decimal("SELECT COALESCE(SUM(w.open_amount), 0) FROM open_items w WHERE w.tenant_id = :tenantId AND w.party_type = 'SUPPLIER' AND w.side = 'CREDIT'" + b, p)));
        add(out, "Money", "Expense requests paid", money(db.decimal("SELECT COALESCE(SUM(w.amount), 0) FROM expense_requests w WHERE w.tenant_id = :tenantId AND w.status = 'PAID' AND CAST((w.paid_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) BETWEEN :from AND :to" + b, p)));
        return out;
    }

    private static void add(List<Row> out, String area, String measure, Object value) {
        out.add(new Row().with("area", area).with("measure", measure).with("value", String.valueOf(value)));
    }

    private static String money(BigDecimal v) {
        return com.inventrypro.audit.LossPrevention.naira(v);
    }

    // ------------------------------------------------------------------ exports

    @Transactional
    public File export(String key, Filter in, String format) {
        Report r = run(key, in);
        String name = r.title().toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + r.filter().from() + "-to-" + r.filter().to();
        File f = switch (format) {
            case "csv" -> new File(csv(r), name + ".csv", "text/csv; charset=utf-8");
            case "xlsx" -> new File(xlsx(r), name + ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            case "pdf" -> {
                if (r.rows().size() > 3000) throw ApiException.rule("REPORT_TOO_LARGE", "A PDF holds up to 3,000 lines. Choose a shorter period, or export to Excel.");
                yield new File(pdf(r), name + ".pdf", "application/pdf");
            }
            default -> throw ApiException.badRequest("FORMAT", "Choose PDF, Excel or CSV.");
        };
        audit.record("REPORT_EXPORTED", "REPORT", null, staff.actor() + " exported " + r.title() + ", " + r.filter().from() + " to " + r.filter().to() + ", as " + format.toUpperCase());
        return f;
    }

    private String text(Column c, Object v) {
        return switch (v) {
            case null -> "";
            case Instant i -> DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone()).format(i);
            case BigDecimal b -> "money".equals(c.type()) ? b.setScale(2, RoundingMode.HALF_UP).toPlainString() : StoreService.plain(b) + ("percent".equals(c.type()) ? "%" : "");
            case Collection<?> x -> String.join(", ", x.stream().map(String::valueOf).toList());
            default -> words(c, String.valueOf(v)) + ("percent".equals(c.type()) ? "%" : "");
        };
    }

    /** Codes such as MEDICAL_SUPPLIES read as words. */
    private static String words(Column c, String s) {
        if (!List.of("status", "movementType", "categoryName", "kind", "employmentType").contains(c.key()) || !s.matches("[A-Z]+(_[A-Z]+)*")) return s;
        String t = s.toLowerCase().replace('_', ' ');
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private ZoneId zone() {
        return staff.zone();
    }

    byte[] csv(Report r) {
        StringBuilder out = new StringBuilder("\uFEFF");
        out.append(String.join(",", r.columns().stream().map(c -> cell(c.label())).toList())).append("\r\n");
        for (Map<String, Object> row : r.rows()) out.append(String.join(",", r.columns().stream().map(c -> number(c) ? text(c, row.get(c.key())) : cell(text(c, row.get(c.key())))).toList())).append("\r\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static boolean number(Column c) {
        return List.of("number", "money", "percent").contains(c.type());
    }

    /** Quoted, and never read by a spreadsheet as a formula. */
    static String cell(String s) {
        String v = !s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private String period(Report r) {
        return settings.current().getName() + ", " + day(r.filter().from()) + " to " + day(r.filter().to()) + about(r.filter());
    }

    private static String day(LocalDate d) {
        return DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH).format(d);
    }

    /** Which branch, department or person a report was narrowed to, so a printed copy says what it covers. */
    private String about(Filter f) {
        List<String> parts = new ArrayList<>();
        for (Object[] x : new Object[][] {{f.branchId(), "SELECT name FROM branches"}, {f.departmentId(), "SELECT name FROM departments"}, {f.employeeId(), "SELECT full_name AS name FROM employees"}}) {
            if (x[0] != null) db.one(x[1] + " WHERE tenant_id = :tenantId AND id = :id", map("id", x[0])).ifPresent(r -> parts.add(r.str("name")));
        }
        return parts.isEmpty() ? "" : ", " + String.join(", ", parts);
    }

    private byte[] xlsx(Report r) {
        try (ReportWorkbook wb = new ReportWorkbook(zone(), this::text)) {
            if (Kind.ATTENDANCE_SUMMARY.name().equals(r.key())) attendance(wb, r);
            else wb.sheet("Report", r.title(), period(r), r.columns(), r.rows(), r.totals());
            return wb.bytes();
        }
    }

    private static final List<Column> RANKED = columns("employeeName:Name;departmentName:Department;branchName:Branch;expected:Expected days:number;onTime:Days on time:number;score:On time:percent"),
            LATEST = columns("employeeName:Name;departmentName:Department;branchName:Branch;expected:Expected days:number;lateDays:Late days:number;lateMinutes:Late minutes:number");

    private static List<Row> scorecards(Map<String, Object> t) {
        return columns(ATTENDANCE_COLUMNS).stream().map(c -> new Row().with("measure", c.label()).with("value", t.get(c.key()) == null ? "None" : "percent".equals(c.type()) ? t.get(c.key()) + "%" : t.get(c.key()))).toList();
    }

    private void attendance(ReportWorkbook wb, Report r) {
        AttendanceInsights.Summary s = insights.summary(scope(r.filter()));
        String note = period(r);
        wb.sheet("Summary", "Attendance summary", note, columns("measure:Measure;value:Value:number"), scorecards(s.totals()), Map.of());
        wb.sheet("By staff", "Attendance by member of staff", note, r.columns(), r.rows(), r.totals());
        wb.sheet("By department", "Attendance by department", note, columns("departmentName:Department;staff:Staff:number;" + ATTENDANCE_COLUMNS), s.departments(), s.totals());
        wb.sheet("By branch", "Attendance by branch", note, columns("branchName:Branch;staff:Staff:number;" + ATTENDANCE_COLUMNS), s.branches(), s.totals());
        wb.sheet("By day", "Attendance by day", note, columns("workDate:Date:date;" + ATTENDANCE_COLUMNS.replace("leaveDays:Leave days:number;", "")), s.days(), s.totals());
        wb.sheet("Most punctual", "Most punctual staff", note, RANKED, s.punctual(), Map.of());
        wb.sheet("Most often late", "Staff most often late", note, LATEST, s.late(), Map.of());
    }

    /** Wide enough that no word in the heading is broken. */
    private static int wide(String label) {
        return 2 + Math.max(6, Arrays.stream(label.split(" ")).mapToInt(String::length).max().orElse(6));
    }

    private Doc.Block table(List<Column> columns, List<? extends Map<String, Object>> rows, Map<String, Object> totals) {
        List<Doc.Column> cols = columns.stream().map(c -> number(c) ? Doc.Column.right(c.label(), wide(c.label())) : Doc.Column.left(c.label(), "text".equals(c.type()) ? 16 : 13)).toList();
        List<Doc.Line> lines = new ArrayList<>();
        for (Map<String, Object> row : rows) lines.add(new Doc.Line(columns.stream().map(c -> cut(text(c, row.get(c.key())))).toList(), null));
        if (!totals.isEmpty() && !rows.isEmpty()) {
            List<String> t = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) t.add(totals.get(columns.get(i).key()) instanceof Number b ? text(columns.get(i), b) : i == 0 ? "Total" : "");
            lines.add(new Doc.Line(t, "TOTAL"));
        }
        return rows.isEmpty() ? Doc.Block.of("text").text("Nothing was recorded for this period.") : Doc.Block.of("table").table(cols, lines);
    }

    private byte[] attendancePdf(Report r) {
        AttendanceInsights.Summary s = insights.summary(scope(r.filter()));
        List<Doc.Block> b = new ArrayList<>();
        b.add(Doc.Block.of("stats").stats(scorecards(s.totals()).stream().filter(x -> !List.of("No clock-out", "Leave days").contains(x.str("measure"))).map(x -> new Doc.Stat(x.str("measure"), String.valueOf(x.get("value")), null)).toList()));
        for (String i : s.insights()) b.add(Doc.Block.of("text").text(i));
        b.add(Doc.Block.of("heading").text("By member of staff"));
        b.add(table(r.columns().stream().filter(c -> s.branches().size() > 1 || !"branchName".equals(c.key())).toList(), r.rows(), r.totals()));
        b.add(Doc.Block.of("heading").text("By department"));
        b.add(table(columns("departmentName:Department;staff:Staff:number;" + ATTENDANCE_COLUMNS), s.departments(), s.totals()));
        if (s.branches().size() > 1) {
            b.add(Doc.Block.of("heading").text("By branch"));
            b.add(table(columns("branchName:Branch;staff:Staff:number;" + ATTENDANCE_COLUMNS), s.branches(), s.totals()));
        }
        b.add(Doc.Block.of("heading").text("Most punctual staff"));
        b.add(table(RANKED, s.punctual(), Map.of()));
        b.add(Doc.Block.of("heading").text("Staff most often late"));
        b.add(table(LATEST, s.late(), Map.of()));
        return documents.report(new Doc("OTHER", r.title(), day(r.filter().from()) + " to " + day(r.filter().to()) + about(r.filter()), null, b, "LANDSCAPE")).bytes();
    }

    private byte[] pdf(Report r) {
        if (Kind.ATTENDANCE_SUMMARY.name().equals(r.key())) return attendancePdf(r);
        return documents.report(new Doc("OTHER", r.title(), day(r.filter().from()) + " to " + day(r.filter().to()) + about(r.filter()), null, List.of(table(r.columns(), r.rows(), r.totals())), r.columns().size() > 6 ? "LANDSCAPE" : "PORTRAIT")).bytes();
    }

    /** Several tables under one cover: a sheet each in Excel, a heading each in a PDF. */
    @Transactional
    public File book(String title, String about, LocalDate from, LocalDate to, List<Section> sections, String format) {
        String when = day(from) + (from.equals(to) ? "" : " to " + day(to)), name = title.toLowerCase().replaceAll("[^a-z0-9]+", "-") + "-" + from + "-to-" + to;
        File f = switch (format) {
            case "xlsx" -> {
                try (ReportWorkbook wb = new ReportWorkbook(zone(), this::text)) {
                    for (int i = 0; i < sections.size(); i++) {
                        Section s = sections.get(i);
                        String tab = (i + 1) + " " + s.title();
                        wb.sheet(tab.length() > 31 ? tab.substring(0, 31).trim() : tab, s.title(), about + ", " + when, s.columns(), s.rows(), Map.of());
                    }
                    yield new File(wb.bytes(), name + ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                }
            }
            case "pdf" -> {
                List<Doc.Block> b = new ArrayList<>();
                for (int i = 0; i < sections.size(); i++) {
                    Section s = sections.get(i);
                    b.add(Doc.Block.of("heading").text((i + 1) + ". " + s.title()));
                    b.add(table(s.columns(), s.rows().size() > 400 ? s.rows().subList(0, 400) : s.rows(), Map.of()));
                    if (s.rows().size() > 400) b.add(Doc.Block.of("text").text("The first 400 of " + s.rows().size() + " lines. The Excel file holds them all."));
                }
                yield new File(documents.report(new Doc("OTHER", title, about + ", " + when, null, b, "LANDSCAPE")).bytes(), name + ".pdf", "application/pdf");
            }
            default -> throw ApiException.badRequest("FORMAT", "Choose PDF or Excel.");
        };
        audit.record("REPORT_EXPORTED", "REPORT", null, staff.actor() + " exported " + title + ", " + from + " to " + to + ", as " + format.toUpperCase());
        return f;
    }

    private static String cut(String s) {
        return s.length() > 300 ? s.substring(0, 299) + "…" : s;
    }
}
