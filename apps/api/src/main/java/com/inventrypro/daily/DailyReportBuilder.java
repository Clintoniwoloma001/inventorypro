package com.inventrypro.daily;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.LossPrevention;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.AttendanceInsights;
import com.inventrypro.org.Organisation;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.sales.SoldCost;
import com.inventrypro.tenancy.TenantDb;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Works the report out from the records. It is read outside the application, so it never names a patient. */
@Service
@RequiredArgsConstructor
class DailyReportBuilder {
    private static final int LIST = 8;
    private final TenantDb db;
    private final OrgSettings settings;
    private final EntitlementService entitlements;
    private final AttendanceInsights attendance;

    /** Must run as the system inside the tenant, so that the figures cover every branch whoever asked. */
    @Transactional(readOnly = true)
    public DailyReport build(LocalDate day) {
        Organisation o = settings.current();
        ZoneId zone = ZoneId.of(o.getTimezone());
        Instant start = day.atStartOfDay(zone).toInstant(), end = day.plusDays(1).atStartOfDay(zone).toInstant();
        Map<String, Object> p = map("day", day, "start", start, "end", end);
        List<DailyReport.Section> out = new ArrayList<>();
        if (settings.hospital()) {
            if (entitlements.has(Feature.HOSPITAL_ATTENDANCE)) out.add(people(day));
            if (entitlements.has(Feature.HOSPITAL_DISPENSING)) out.add(drugs(p));
            if (entitlements.has(Feature.HOSPITAL_STORES)) out.add(stock("Stores", p, true));
            if (entitlements.has(Feature.HOSPITAL_PROCUREMENT) || entitlements.has(Feature.HOSPITAL_EXPENSES)) out.add(spending(p));
        } else {
            out.add(sales(p));
            out.add(stock("Stock", p, false));
            out.add(owed(p));
        }
        out.add(audit(p));
        return new DailyReport(day, o.getName(), out);
    }

    private static <T> List<String> top(List<T> rows, Function<T, String> text) {
        return rows.stream().limit(LIST).map(text).toList();
    }

    private DailyReport.Section people(LocalDate day) {
        AttendanceInsights.Summary s = attendance.summary(new AttendanceInsights.Scope(day, day, null, null, null));
        Function<String, Long> n = k -> ((Number) s.totals().get(k)).longValue();
        List<Row> late = s.staff().stream().filter(r -> r.lng("lateMinutes") > 0).sorted((a, b) -> Long.compare(b.lng("lateMinutes"), a.lng("lateMinutes"))).toList();
        List<Row> absent = s.staff().stream().filter(r -> r.lng("absent") > 0).toList();
        return new DailyReport.Section("Attendance").figure("Expected on duty", n.apply("expected"), false).figure("Came in", n.apply("attended"), false).watch("Late", n.apply("lateDays"))
                .figure("Minutes late in all", n.apply("lateMinutes"), false).watch("Absent", n.apply("absent")).watch("Half days (left early)", n.apply("half")).watch("Did not clock out", n.apply("missing"))
                .list("Late", top(late, r -> r.str("employeeName") + ", " + r.str("departmentName") + ": " + r.lng("lateMinutes") + " min"), late.size())
                .list("Absent", top(absent, r -> r.str("employeeName") + ", " + r.str("departmentName")), absent.size());
    }

    /** Reasons are left out: they are typed freely and could name the patient. */
    private DailyReport.Section drugs(Map<String, Object> p) {
        Row d = db.require("Dispensing", """
                SELECT COUNT(*) FILTER (WHERE kind = 'PATIENT') AS given, COUNT(DISTINCT patient_id) FILTER (WHERE kind = 'PATIENT') AS patients, COUNT(*) FILTER (WHERE early_refill) AS early,
                       COUNT(*) FILTER (WHERE kind = 'DEPARTMENT') AS issued, COUNT(*) FILTER (WHERE kind = 'RETURN') AS returned FROM dispensings WHERE tenant_id = :tenantId AND dispensed_on = :day""", p);
        Row r = db.require("Refills", """
                SELECT COUNT(DISTINCT patient_id) FILTER (WHERE next_refill_date = CAST(:day AS date) + 1) AS tomorrow, COUNT(DISTINCT patient_id) FILTER (WHERE next_refill_date BETWEEN CAST(:day AS date) - 14 AND :day) AS missed FROM (
                  SELECT DISTINCT ON (l.patient_id, l.product_id) l.patient_id, l.next_refill_date FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id AND d.kind = 'PATIENT'
                    JOIN patients t ON t.tenant_id = l.tenant_id AND t.id = l.patient_id AND t.status = 'ACTIVE'
                   WHERE l.tenant_id = :tenantId AND l.next_refill_date IS NOT NULL AND d.dispensed_on <= :day ORDER BY l.patient_id, l.product_id, l.id DESC) x""", p);
        List<Row> early = db.list("""
                SELECT d.dispense_no, d.given_by_name, l.product_name FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id
                 WHERE l.tenant_id = :tenantId AND l.early_refill AND d.dispensed_on = :day ORDER BY l.id""", p);
        return new DailyReport.Section("Drugs and consumables").figure("Dispensed to patients", d.lng("given"), false).figure("Patients served", d.lng("patients"), false).watch("Given before the refill date", d.lng("early"))
                .figure("Issued to departments", d.lng("issued"), false).figure("Returned", d.lng("returned"), false).figure("Refills due the next day", r.lng("tomorrow"), false).watch("Refills not collected (14 days)", r.lng("missed"))
                .list("Given early", top(early, x -> x.str("productName") + " by " + x.str("givenByName") + " (" + x.str("dispenseNo") + ")"), early.size());
    }

    private DailyReport.Section stock(String title, Map<String, Object> p, boolean hospital) {
        List<Row> items = db.list("""
                SELECT * FROM (SELECT p.name, p.reorder_level, u.code AS unit_code, COALESCE((SELECT SUM(b.quantity) FROM stock_balances b WHERE b.tenant_id = p.tenant_id AND b.product_id = p.id), 0) AS quantity,
                         EXISTS (SELECT 1 FROM stock_movements m WHERE m.tenant_id = p.tenant_id AND m.product_id = p.id) AS held
                    FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked) x
                 WHERE (quantity <= 0 AND (held OR reorder_level > 0)) OR (reorder_level > 0 AND quantity <= reorder_level) ORDER BY name""", p);
        List<Row> out = items.stream().filter(r -> r.dec("quantity").signum() <= 0).toList(), low = items.stream().filter(r -> r.dec("quantity").signum() > 0).toList();
        List<Row> received = db.list("""
                SELECT g.grn_no, s.name, u.full_name FROM goods_receipts g JOIN suppliers s ON s.tenant_id = g.tenant_id AND s.id = g.supplier_id LEFT JOIN users u ON u.tenant_id = g.tenant_id AND u.id = g.created_by
                 WHERE g.tenant_id = :tenantId AND g.created_at >= :start AND g.created_at < :end ORDER BY g.id""", p);
        long expired = db.count("""
                SELECT COUNT(*) FROM product_batches b WHERE b.tenant_id = :tenantId AND b.expiry_date <= CAST(:day AS date) + 30
                   AND (SELECT COALESCE(SUM(m.quantity), 0) FROM stock_movements m WHERE m.tenant_id = b.tenant_id AND m.product_id = b.product_id AND m.batch_no = b.batch_no) > 0""", p);
        DailyReport.Section s = new DailyReport.Section(title).watch("Out of stock", out.size()).watch("Running low", low.size()).watch("Batches expired or expiring in 30 days", expired).figure("Deliveries received", received.size(), false);
        if (hospital) {
            s.watch("Receipts not yet confirmed", db.count("""
                    SELECT (SELECT COUNT(*) FROM dispensings d WHERE d.tenant_id = :tenantId AND d.kind = 'DEPARTMENT' AND d.created_at < :end AND NOT EXISTS (SELECT 1 FROM receipt_confirmations c WHERE c.tenant_id = d.tenant_id AND c.document_type = 'DEPARTMENT' AND c.document_id = d.id))
                         + (SELECT COUNT(*) FROM goods_receipts g WHERE g.tenant_id = :tenantId AND g.created_at < :end AND NOT EXISTS (SELECT 1 FROM receipt_confirmations c WHERE c.tenant_id = g.tenant_id AND c.document_type = 'SUPPLIER' AND c.document_id = g.id))
                         + (SELECT COUNT(*) FROM stock_transfers t WHERE t.tenant_id = :tenantId AND t.status = 'RECEIVED' AND t.created_at < :end AND NOT EXISTS (SELECT 1 FROM receipt_confirmations c WHERE c.tenant_id = t.tenant_id AND c.document_type = 'TRANSFER' AND c.document_id = t.id))""", p));
            s.watch("Reported short", db.count("SELECT COUNT(*) FROM receipt_confirmations WHERE tenant_id = :tenantId AND NOT complete AND confirmed_at >= :start AND confirmed_at < :end", p));
        }
        return s.list("Out of stock", top(out, r -> r.str("name")), out.size()).list("Running low", top(low, r -> r.str("name") + ": " + plain(r, "quantity") + " " + r.str("unitCode")), low.size())
                .list("Received", top(received, r -> r.str("grnNo") + " from " + r.str("name") + (r.str("fullName") == null ? "" : ", by " + r.str("fullName"))), received.size());
    }

    private DailyReport.Section spending(Map<String, Object> p) {
        Row a = db.require("Approvals", """
                SELECT COUNT(*) FILTER (WHERE status IN ('PENDING', 'INFO_REQUESTED')) AS waiting, COUNT(*) FILTER (WHERE submitted_at >= :start AND submitted_at < :end) AS asked,
                       COALESCE(SUM(amount) FILTER (WHERE status = 'APPROVED' AND completed_at >= :start AND completed_at < :end), 0) AS approved FROM approval_requests WHERE tenant_id = :tenantId""", p);
        Row e = db.require("Expenses", """
                SELECT COALESCE(SUM(amount) FILTER (WHERE status = 'PAID' AND paid_at >= :start AND paid_at < :end), 0) AS paid, COUNT(*) FILTER (WHERE status = 'APPROVED') AS to_pay FROM expense_requests WHERE tenant_id = :tenantId""", p);
        return new DailyReport.Section("Purchases and expenses").figure("New requests", a.lng("asked"), false).figure("Approved", LossPrevention.naira(a.dec("approved")), false).watch("Waiting for approval", a.lng("waiting"))
                .figure("Expenses paid", LossPrevention.naira(e.dec("paid")), false).watch("Approved, not yet paid", e.lng("toPay")).watch("Deliveries late", late(p));
    }

    private long late(Map<String, Object> p) {
        return db.count("SELECT COUNT(*) FROM purchase_orders WHERE tenant_id = :tenantId AND status IN ('APPROVED','PARTIALLY_RECEIVED') AND expected_date < :day", p);
    }

    private DailyReport.Section sales(Map<String, Object> p) {
        Row s = db.require("Sales", """
                SELECT COUNT(*) AS count, COALESCE(SUM(total), 0) AS total, COALESCE(SUM(""" + SoldCost.PROFIT + """
                ), 0) AS profit FROM sales s WHERE tenant_id = :tenantId AND status = 'COMPLETED' AND sale_date = :day""", p);
        List<Row> best = db.list("""
                SELECT p.name, SUM(l.quantity) AS quantity, SUM(l.gross_amount) AS revenue FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                 WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date = :day GROUP BY p.id, p.name ORDER BY revenue DESC LIMIT 5""", p);
        long cancelled = db.count("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :tenantId AND action = 'SALE_CANCELLED' AND created_at >= :start AND created_at < :end", p);
        long atLoss = db.count("SELECT COUNT(*) FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id "
                + "WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date = :day AND l.net_amount - l.returned_net < " + SoldCost.LINE, p);
        return new DailyReport.Section("Sales").figure("Sales", s.lng("count"), false).figure("Sold", LossPrevention.naira(s.dec("total")), false).figure("Gross profit", LossPrevention.naira(s.dec("profit")), s.dec("profit").signum() < 0).watch("Sales cancelled", cancelled).watch("Items sold below cost", atLoss)
                .list("Sold most", top(best, r -> r.str("name") + ": " + plain(r, "quantity") + ", " + LossPrevention.naira(r.dec("revenue"))), best.size());
    }

    private DailyReport.Section owed(Map<String, Object> p) {
        Row o = db.require("Balances", """
                SELECT COALESCE(SUM(open_amount) FILTER (WHERE party_type = 'CUSTOMER' AND due_date < :day), 0) AS overdue, COALESCE(SUM(open_amount) FILTER (WHERE party_type = 'SUPPLIER' AND due_date <= CAST(:day AS date) + 7), 0) AS due
                  FROM open_items WHERE tenant_id = :tenantId AND side = 'CHARGE' AND open_amount > 0""", p);
        return new DailyReport.Section("Money owed").figure("Overdue from customers", LossPrevention.naira(o.dec("overdue")), o.dec("overdue").signum() > 0).figure("Due to suppliers within 7 days", LossPrevention.naira(o.dec("due")), false).watch("Deliveries late", late(p));
    }

    private DailyReport.Section audit(Map<String, Object> p) {
        List<Row> flags = db.list("SELECT actor_name, summary FROM audit_logs WHERE tenant_id = :tenantId AND action LIKE 'FLAG\\_%' AND created_at >= :start AND created_at < :end ORDER BY id DESC", p);
        long all = db.count("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :tenantId AND created_at >= :start AND created_at < :end", p);
        return new DailyReport.Section("Audit trail").figure("Actions recorded", all, false).watch("Possible losses flagged", flags.size()).list("Flagged", top(flags, r -> r.str("actorName") + ": " + r.str("summary")), flags.size());
    }

    private static String plain(Row r, String key) {
        return r.dec(key).stripTrailingZeros().toPlainString();
    }
}
