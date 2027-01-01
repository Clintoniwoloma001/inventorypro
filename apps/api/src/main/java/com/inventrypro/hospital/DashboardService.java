package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The hospital's dashboard. Each part appears only for people whose role covers it and when the plan includes it. */
@Service("hospitalDashboard")
@RequiredArgsConstructor
public class DashboardService {
    private final TenantDb db;
    private final Staff staff;
    private final AttendanceService attendance;
    private final ApprovalService approvals;
    private final StoreService stores;
    private final EntitlementService entitlements;
    private final OrgSettings settings;

    private boolean on(Feature f, String permission) {
        return entitlements.has(f) && Principals.can(permission);
    }

    @Transactional
    public Map<String, Object> view() {
        LocalDate today = settings.today();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today);
        staff.me().ifPresent(me -> {
            out.put("me", me);
            if (entitlements.has(Feature.HOSPITAL_ATTENDANCE) && Principals.can("hospital.attendance.self") && "ACTIVE".equals(me.str("status"))) out.put("clock", attendance.today());
        });
        if (on(Feature.HOSPITAL_ATTENDANCE, "hospital.attendance.view")) {
            Map<String, Long> n = new LinkedHashMap<>();
            for (String s : List.of("PRESENT", "LATE", "NOT_IN_YET", "ABSENT", "ON_LEAVE", "SCHEDULED")) n.put(s, 0L);
            List<Row> days = attendance.days(today, today, null, null, null);
            for (Row r : days) n.merge(switch (r.str("day")) {
                case "LEFT_EARLY", "MISSING_OUT" -> "PRESENT";
                case "LEAVE_PENDING" -> "ABSENT";
                default -> r.str("day");
            }, 1L, Long::sum);
            out.put("attendance", n);
            out.put("inNow", days.stream().filter(r -> "OPEN".equals(r.str("status"))).count());
            LocalDate from = today.minusDays(6);
            Map<LocalDate, long[]> week = new java.util.TreeMap<>();
            for (LocalDate d = from; !d.isAfter(today); d = d.plusDays(1)) week.put(d, new long[3]);
            for (Row r : attendance.days(from, today, null, null, null)) {
                long[] w = week.get(r.date("workDate"));
                if (r.get("clockInAt") != null) w[r.integer("minutesLate") > 0 ? 1 : 0]++;
                else if (List.of("ABSENT", "LEAVE_PENDING").contains(r.str("day"))) w[2]++;
            }
            out.put("week", week.entrySet().stream().map(e -> map("date", e.getKey(), "onTime", e.getValue()[0], "late", e.getValue()[1], "absent", e.getValue()[2])).toList());
        }
        if (on(Feature.HOSPITAL_STAFF, "hospital.staff.view")) {
            out.put("staff", db.count("SELECT COUNT(*) FROM employees e WHERE e.tenant_id = :tenantId AND e.status = 'ACTIVE'" + staff.clause("e"), staff.scope(map())));
        }
        if (on(Feature.HOSPITAL_LEAVE, "hospital.leave.approve")) {
            out.put("leaveWaiting", db.count("SELECT COUNT(*) FROM leave_requests l JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id WHERE l.tenant_id = :tenantId AND l.status = 'PENDING'" + staff.clause("e"), staff.scope(map())));
        }
        if (entitlements.has(Feature.HOSPITAL_PROCUREMENT) || entitlements.has(Feature.HOSPITAL_EXPENSES)) {
            List<Row> inbox = approvals.inbox();
            out.put("approvalsWaiting", inbox.size());
            out.put("approvals", inbox.stream().limit(5).toList());
        }
        if (on(Feature.HOSPITAL_STORES, "inventory.view")) {
            Map<String, Object> p = BranchScope.params(map("today", today, "soon", today.plusDays(90)));
            Row s = db.require("Stock", """
                    SELECT COUNT(*) AS items, COUNT(*) FILTER (WHERE q <= 0) AS out_of_stock, COUNT(*) FILTER (WHERE q > 0 AND reorder_level > 0 AND q <= reorder_level) AS low, COALESCE(SUM(v), 0) AS value FROM (
                      SELECT p.id, p.reorder_level, COALESCE(SUM(b.quantity), 0) AS q, COALESCE(SUM(b.total_value), 0) AS v FROM products p
                        LEFT JOIN (stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id""" + BranchScope.clause("w.branch_id") + """
                    ) ON b.tenant_id = p.tenant_id AND b.product_id = p.id
                       WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.is_stocked AND p.status = 'ACTIVE' GROUP BY p.id, p.reorder_level) x""", p);
            if (!Principals.can("products.view_cost")) s.remove("value");
            out.put("stock", s);
            List<Row> batches = stores.batches(null, null, 90);
            out.put("expired", batches.stream().filter(b -> b.date("expiryDate").isBefore(today)).count());
            out.put("expiring", batches.stream().filter(b -> !b.date("expiryDate").isBefore(today)).count());
            out.put("expiringNext", batches.stream().limit(5).toList());
        }
        if (on(Feature.HOSPITAL_DISPENSING, "hospital.dispensing.view")) {
            out.put("dispensing", db.require("Dispensing", """
                    SELECT COUNT(*) FILTER (WHERE d.kind = 'PATIENT' AND d.dispensed_on = :today) AS today, COUNT(DISTINCT d.patient_id) FILTER (WHERE d.kind = 'PATIENT' AND d.dispensed_on = :today) AS patients,
                           COUNT(*) FILTER (WHERE d.early_refill) AS early FROM dispensings d WHERE d.tenant_id = :tenantId AND d.dispensed_on >= :from""" + BranchScope.clause("d.branch_id"), BranchScope.params(map("today", today, "from", today.minusDays(29)))));
        }
        if (on(Feature.HOSPITAL_PROCUREMENT, "purchases.view")) {
            Map<String, Object> p = BranchScope.params(map("month", today.withDayOfMonth(1), "today", today));
            out.put("orders", db.require("Orders", """
                    SELECT COUNT(*) FILTER (WHERE o.status IN ('APPROVED','PARTIALLY_RECEIVED')) AS outstanding, COUNT(*) FILTER (WHERE o.status IN ('APPROVED','PARTIALLY_RECEIVED') AND o.expected_date < :today) AS late,
                           COALESCE(SUM(o.total) FILTER (WHERE o.status NOT IN ('DRAFT','CANCELLED') AND o.order_date >= :month), 0) AS month_total FROM purchase_orders o WHERE o.tenant_id = :tenantId""" + BranchScope.clause("o.branch_id"), p));
            if (!Principals.can("dashboard.financial")) ((Row) out.get("orders")).remove("monthTotal");
        }
        if (entitlements.has(Feature.HOSPITAL_EXPENSES) && Principals.can("hospital.expenses.pay")) {
            out.put("toPay", db.require("Expenses", "SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0) AS total FROM expense_requests r WHERE r.tenant_id = :tenantId AND r.status = 'APPROVED'" + BranchScope.clause("r.branch_id"), BranchScope.params(map())));
        }
        if (Principals.can("hospital.workflows.manage") || Principals.can("org.manage")) {
            out.put("setup", map("departments", db.count("SELECT COUNT(*) FROM departments WHERE tenant_id = :tenantId", map()), "staff", db.count("SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId", map()),
                    "locations", db.count("SELECT COUNT(*) FROM attendance_locations WHERE tenant_id = :tenantId", map()), "workflows", db.count("SELECT COUNT(*) FROM approval_workflows WHERE tenant_id = :tenantId AND status = 'ACTIVE'", map()),
                    "items", db.count("SELECT COUNT(*) FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL", map()),
                    "beds", entitlements.has(Feature.HOSPITAL_CLINICAL) && Principals.can("clinical.settings") ? db.count("SELECT COUNT(*) FROM beds WHERE tenant_id = :tenantId AND status = 'ACTIVE'", map()) : null));
        }
        return out;
    }
}
