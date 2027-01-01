package com.inventrypro.hospital.accountability;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Row;
import com.inventrypro.hospital.ReportService;
import com.inventrypro.hospital.ReportService.Section;
import com.inventrypro.hospital.Staff;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.TenantDb;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The sixteen sections management reads, each taken straight from the ledger and the records behind it. */
@Service
@RequiredArgsConstructor
public class ManagementReport {
    private final TenantDb db;
    private final Staff staff;
    private final OrgSettings settings;
    private final ReportService reports;

    public record Built(LocalDate from, LocalDate to, String scope, List<Section> sections) {}

    @Transactional(readOnly = true)
    public Built build(LocalDate from, LocalDate to, Long departmentId, Long warehouseId) {
        LocalDate b = to == null ? staff.today() : to, a = from == null ? b : from;
        if (a.isAfter(b)) a = b;
        var mine = staff.visibleDepartments();
        Map<String, Object> p = map("from", a, "to", b, "d", departmentId, "w", warehouseId, "all", mine == null, "deps", mine == null || mine.isEmpty() ? List.of(0L) : List.copyOf(mine));
        String at = " AND (CAST(:w AS bigint) IS NULL OR w.id = :w) AND (CAST(:d AS bigint) IS NULL OR w.department_id = :d) AND (:all OR w.department_id IN (:deps))";
        String people = " AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d) AND (:all OR e.department_id IN (:deps))";
        String moves = " FROM stock_movements m JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id JOIN products i ON i.tenant_id = m.tenant_id AND i.id = m.product_id JOIN units u ON u.tenant_id = i.tenant_id AND u.id = i.base_unit_id WHERE m.tenant_id = :tenantId" + at;
        String during = " AND m.movement_date BETWEEN :from AND :to";
        String handled = "SELECT h.*, i.name AS item, u.code AS unit, w.name AS store, ABS(h.quantity) AS amount, ABS(h.value) AS worth FROM (" + AccountabilityService.HANDLED + " AND m.movement_date BETWEEN :from AND :to) h JOIN warehouses w ON w.tenant_id = :tenantId AND w.id = h.warehouse_id JOIN products i ON i.tenant_id = :tenantId AND i.id = h.product_id JOIN units u ON u.tenant_id = :tenantId AND u.id = i.base_unit_id WHERE TRUE" + at;
        String lines = " FROM day_report_lines l JOIN day_reports r ON r.tenant_id = l.tenant_id AND r.id = l.report_id AND r.status <> 'DRAFT' JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id WHERE l.tenant_id = :tenantId AND r.report_date BETWEEN :from AND :to" + at;
        String variances = " FROM stock_variances v JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id JOIN warehouses w ON w.tenant_id = v.tenant_id AND w.id = v.warehouse_id JOIN products i ON i.tenant_id = v.tenant_id AND i.id = v.product_id JOIN units u ON u.tenant_id = i.tenant_id AND u.id = i.base_unit_id WHERE v.tenant_id = :tenantId AND r.report_date BETWEEN :from AND :to" + at;
        List<Section> s = List.of(
                section("Department summary", "store:Store;department:Department;opening:Opening value:money;received:Received:money;used:Used:money;wasted:Wasted:money;closing:Closing value:money;reports:Reports filed:number;differences:Differences:number",
                        "SELECT w.name AS store, d.name AS department, COALESCE(SUM(m.value) FILTER (WHERE m.movement_date < :from), 0) AS opening, COALESCE(SUM(m.value) FILTER (WHERE m.movement_date BETWEEN :from AND :to AND m.movement_type IN ('PURCHASE_RECEIPT','OPENING','TRANSFER_IN')), 0) AS received, COALESCE(-SUM(m.value) FILTER (WHERE m.movement_date BETWEEN :from AND :to AND m.movement_type IN ('DISPENSE','PATIENT_USE','DEPARTMENT_USE','DEPARTMENT_ISSUE')), 0) AS used,"
                                + " COALESCE(-SUM(m.value) FILTER (WHERE m.movement_date BETWEEN :from AND :to AND m.movement_type IN ('WASTAGE','DAMAGE')), 0) AS wasted, COALESCE(SUM(m.value) FILTER (WHERE m.movement_date <= :to), 0) AS closing, (SELECT COUNT(*) FROM day_reports r WHERE r.tenant_id = w.tenant_id AND r.warehouse_id = w.id AND r.status <> 'DRAFT' AND r.report_date BETWEEN :from AND :to) AS reports,"
                                + " (SELECT COUNT(*) FROM stock_variances v JOIN day_reports r ON r.tenant_id = v.tenant_id AND r.id = v.report_id WHERE v.tenant_id = w.tenant_id AND v.warehouse_id = w.id AND r.report_date BETWEEN :from AND :to) AS differences FROM warehouses w LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id LEFT JOIN stock_movements m ON m.tenant_id = w.tenant_id AND m.warehouse_id = w.id WHERE w.tenant_id = :tenantId" + at + " GROUP BY w.tenant_id, w.id, w.name, d.name ORDER BY w.name", p),
                section("Staff attendance", "day:Date:date;name:Name;department:Department;clockIn:Clocked in:time;clockOut:Clocked out:time;late:Minutes late:number;status:Status;exception:Left without report",
                        "SELECT a.work_date AS day, e.full_name AS name, d.name AS department, a.clock_in_at AS clock_in, a.clock_out_at AS clock_out, a.minutes_late AS late, a.status, x.reason AS exception FROM attendance_records a JOIN employees e ON e.tenant_id = a.tenant_id AND e.id = a.employee_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id LEFT JOIN clock_out_exceptions x ON x.tenant_id = a.tenant_id AND x.attendance_id = a.id WHERE a.tenant_id = :tenantId AND a.work_date BETWEEN :from AND :to" + people + " ORDER BY a.work_date, e.full_name LIMIT 2000", p),
                section("Opening inventory", "store:Store;item:Item;batchNo:Batch;quantity:Quantity:number;unit:Unit;value:Value:money", "SELECT w.name AS store, i.name AS item, m.batch_no, SUM(m.quantity) AS quantity, u.code AS unit, SUM(m.value) AS value" + moves + " AND m.movement_date < :from GROUP BY w.name, i.name, m.batch_no, u.code HAVING SUM(m.quantity) <> 0 ORDER BY w.name, i.name LIMIT 2000", p),
                section("Stock received", "at:When:time;store:Store;item:Item;batchNo:Batch;amount:Quantity:number;unit:Unit;worth:Value:money;number:Document;approvedBy:Approved by;receivedBy:Received by", rename(handled) + " AND h.movement_type IN ('PURCHASE_RECEIPT','OPENING') ORDER BY h.id LIMIT 2000", p),
                section("Stock issued", "at:When:time;store:From;item:Item;batchNo:Batch;amount:Quantity:number;unit:Unit;worth:Value:money;number:Document;issuedBy:Issued by;receivedBy:Received by", rename(handled) + " AND h.movement_type IN ('DISPENSE','DEPARTMENT_ISSUE','DEPARTMENT_USE') ORDER BY h.id LIMIT 2000", p),
                section("Patient-related consumption", "at:When:time;store:Store;patientNo:Patient ID;item:Item;batchNo:Batch;amount:Quantity:number;unit:Unit;worth:Value:money;number:Document;issuedBy:Given or used by", rename(handled) + " AND h.movement_type IN ('DISPENSE','PATIENT_USE') ORDER BY h.id LIMIT 2000", p),
                section("Interdepartmental transfers", "at:When:time;store:Store;direction:Direction;item:Item;batchNo:Batch;amount:Quantity:number;unit:Unit;number:Document;initiatedBy:Requested by;issuedBy:Sent by;receivedBy:Received by", rename(handled) + " AND h.movement_type IN ('TRANSFER_IN','TRANSFER_OUT') ORDER BY h.id LIMIT 2000", p),
                section("Wastage", "at:When:time;store:Store;item:Item;batchNo:Batch;amount:Quantity:number;unit:Unit;worth:Value:money;purpose:Kind;recordedBy:Recorded by;notes:Notes", rename(handled) + " AND h.movement_type IN ('WASTAGE','DAMAGE') ORDER BY h.id LIMIT 2000", p),
                section("Expected closing", "store:Store;item:Item;batchNo:Batch;opening:Opening:number;incoming:In:number;outgoing:Out:number;corrections:Corrections:number;expected:Expected:number;unit:Unit",
                        "SELECT w.name AS store, i.name AS item, m.batch_no, COALESCE(SUM(m.quantity) FILTER (WHERE m.movement_date < :from), 0) AS opening, COALESCE(SUM(m.quantity) FILTER (WHERE m.movement_date >= :from AND m.quantity > 0 AND m.movement_type NOT IN ('ADJUSTMENT_IN','STOCKTAKE')), 0) AS incoming, COALESCE(-SUM(m.quantity) FILTER (WHERE m.movement_date >= :from AND m.quantity < 0 AND m.movement_type NOT IN ('ADJUSTMENT_OUT','STOCKTAKE')), 0) AS outgoing,"
                                + " COALESCE(SUM(m.quantity) FILTER (WHERE m.movement_date >= :from AND m.movement_type IN ('ADJUSTMENT_IN','ADJUSTMENT_OUT','STOCKTAKE')), 0) AS corrections, SUM(m.quantity) AS expected, u.code AS unit" + moves + " AND m.movement_date <= :to GROUP BY w.name, i.name, m.batch_no, u.code HAVING SUM(m.quantity) <> 0 OR COUNT(*) FILTER (WHERE m.movement_date >= :from) > 0 ORDER BY w.name, i.name LIMIT 2000", p),
                section("Physical closing", "day:Date:date;store:Store;item:Item;batchNo:Batch;counted:Counted:number;unit:Unit;countedBy:Counted by;at:Submitted:time", "SELECT r.report_date AS day, w.name AS store, l.product_name AS item, l.batch_no, l.counted, l.unit_code AS unit, r.submitted_by_name AS counted_by, r.submitted_at AS at" + lines + " ORDER BY r.report_date, w.name, l.product_name LIMIT 3000", p),
                section("Stock variance", "day:Date:date;store:Store;item:Item;batchNo:Batch;expected:Expected:number;counted:Counted:number;variance:Difference:number;unit:Unit;note:What the counter wrote", "SELECT r.report_date AS day, w.name AS store, l.product_name AS item, l.batch_no, l.expected, l.counted, l.variance, l.unit_code AS unit, l.note" + lines + " AND l.variance <> 0 ORDER BY r.report_date, w.name, l.product_name LIMIT 2000", p),
                section("Financial variance", "store:Store;item:Item;shortQty:Short:number;shortValue:Short value:money;overQty:Over:number;overValue:Over value:money", "SELECT w.name AS store, i.name AS item, COALESCE(-SUM(v.quantity) FILTER (WHERE v.quantity < 0), 0) AS short_qty, COALESCE(-SUM(v.value) FILTER (WHERE v.quantity < 0), 0) AS short_value, COALESCE(SUM(v.quantity) FILTER (WHERE v.quantity > 0), 0) AS over_qty, COALESCE(SUM(v.value) FILTER (WHERE v.quantity > 0), 0) AS over_value" + variances + " GROUP BY w.name, i.name ORDER BY short_value DESC LIMIT 1000", p),
                section("Staff transaction accountability", "name:Name;store:Store;entries:Entries:number;issued:Taken out:money;received:Brought in:money;wasted:Wasted:money;corrected:Corrections:number", "SELECT COALESCE(c.full_name, 'InventryPro') AS name, w.name AS store, COUNT(*) AS entries, COALESCE(-SUM(m.value) FILTER (WHERE m.quantity < 0), 0) AS issued, COALESCE(SUM(m.value) FILTER (WHERE m.quantity > 0), 0) AS received, COALESCE(-SUM(m.value) FILTER (WHERE m.movement_type IN ('WASTAGE','DAMAGE')), 0) AS wasted, COUNT(*) FILTER (WHERE m.movement_type IN ('ADJUSTMENT_IN','ADJUSTMENT_OUT','STOCKTAKE')) AS corrected"
                        + moves.replace(" WHERE m.tenant_id", " LEFT JOIN users c ON c.tenant_id = m.tenant_id AND c.id = m.created_by WHERE m.tenant_id") + during + " GROUP BY c.full_name, w.name ORDER BY issued DESC LIMIT 500", p),
                section("Pending explanations", "varianceNo:Difference;store:Store;item:Item;name:Asked;askedBy:Asked by;due:Due:time;status:Status", "SELECT v.variance_no, w.name AS store, i.name AS item, e.full_name AS name, x.requested_by_name AS asked_by, x.due_at AS due, x.status" + variances.replace(" WHERE v.tenant_id", " JOIN variance_explanations x ON x.tenant_id = v.tenant_id AND x.variance_id = v.id JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE v.tenant_id") + " AND x.status IN ('REQUESTED','SUBMITTED','AWAITING_REVIEW','UNDER_INVESTIGATION','ESCALATED') ORDER BY x.due_at LIMIT 500", p),
                section("Investigation results", "varianceNo:Difference;store:Store;item:Item;quantity:Quantity:number;value:Value:money;status:Status;determination:Finding;note:Reason;by:Settled by;at:When:time", "SELECT v.variance_no, w.name AS store, i.name AS item, v.quantity, v.value, v.status, v.determination, v.determination_note AS note, v.determined_by_name AS by, v.determined_at AS at" + variances + " ORDER BY v.id LIMIT 1000", p),
                section("Corrective actions", "varianceNo:Difference;store:Store;item:Item;action:Action decided;staffAction:Action proposed by staff;prevention:To prevent it;by:By", "SELECT v.variance_no, w.name AS store, i.name AS item, v.corrective_action AS action, x.corrective_action AS staff_action, x.preventive_action AS prevention, COALESCE(v.determined_by_name, x.reviewed_by_name) AS by"
                        + variances.replace(" WHERE v.tenant_id", " LEFT JOIN variance_explanations x ON x.tenant_id = v.tenant_id AND x.variance_id = v.id WHERE v.tenant_id") + " AND (v.corrective_action IS NOT NULL OR x.corrective_action IS NOT NULL OR x.preventive_action IS NOT NULL) ORDER BY v.id LIMIT 500", p));
        String scope = warehouseId != null ? db.require("Store", "SELECT name FROM warehouses WHERE tenant_id = :tenantId AND id = :w", p).str("name") : departmentId != null ? db.require("Department", "SELECT name FROM departments WHERE tenant_id = :tenantId AND id = :d", p).str("name") : "All departments";
        return new Built(a, b, scope, s);
    }

    private static String rename(String handled) {
        return handled.replaceFirst("SELECT h\\.\\*", "SELECT h.created_at AS at, h.source_number AS number, h.batch_no, h.approved_by, h.received_by, h.issued_by, h.initiated_by, h.recorded_by, h.patient_no, h.purpose, h.notes, CASE WHEN h.quantity > 0 THEN 'In' ELSE 'Out' END AS direction");
    }

    private Section section(String title, String columns, String sql, Map<String, Object> p) {
        List<Row> rows = db.list(sql, p);
        for (Row r : rows) for (String k : List.of("status", "determination", "purpose")) if (r.get(k) instanceof String v) r.put(k, v.charAt(0) + v.substring(1).toLowerCase().replace('_', ' '));
        return new Section(title, ReportService.columns(columns), rows);
    }

    @Transactional
    public ReportService.File file(Built b, String format) {
        return reports.book("Departmental accountability report", settings.current().getName() + ", " + b.scope(), b.from(), b.to(), b.sections(), format);
    }
}
