package com.inventrypro.reports;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.sales.SoldCost;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Figures for the owner's reports: each branch side by side, each member of staff, best sellers, money taken by method,
 * stock movement and activity. Everything respects the reader's branches and permissions: a section the reader may not
 * see is left out, and cost and profit only appear for people allowed to see costs.
 */
@Service
@RequiredArgsConstructor
public class ReportService {
    private static final int MAX_DAYS = 366;

    private final TenantDb db;
    private final OrgSettings settings;
    private final PricingReport pricing;

    @Transactional(readOnly = true)
    public Map<String, Object> overview(LocalDate from, LocalDate to, Long branchId) {
        LocalDate end = to == null ? settings.today() : to;
        LocalDate start = from == null ? end.withDayOfMonth(1) : from;
        if (start.isAfter(end)) throw ApiException.rule("DATE_RANGE", "The start date must be on or before the end date.");
        if (ChronoUnit.DAYS.between(start, end) >= MAX_DAYS) throw ApiException.rule("DATE_RANGE", "Choose a period of at most one year.");
        if (branchId != null) Principals.requireBranch(branchId);

        Map<String, Object> p = BranchScope.params(map("from", start, "to", end, "branch", branchId));
        boolean sales = Principals.can("reports.sales");
        boolean stock = Principals.can("reports.inventory");
        boolean buying = Principals.can("reports.procurement");
        boolean expenses = Principals.can("reports.accounting") || Principals.can("expenses.view");
        boolean costs = Principals.can("products.view_cost") || Principals.can("reports.accounting") || Principals.can("dashboard.financial");
        boolean activity = Principals.can("audit.view");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", start);
        out.put("to", end);
        out.put("sections", map("sales", sales, "stock", stock, "purchasing", buying, "expenses", expenses, "costs", costs, "activity", activity));

        // One row per branch, filled in by each section.
        List<Row> branches = db.list("SELECT b.id, b.code, b.name, b.status, b.is_head_office AS head_office FROM branches b WHERE b.tenant_id = :tenantId"
                + scope("b.id", branchId) + " ORDER BY b.is_head_office DESC, b.name", p);
        Map<Long, Row> byBranch = branches.stream().collect(Collectors.toMap(b -> b.lng("id"), Function.identity(), (a, b) -> a, LinkedHashMap::new));
        for (Row b : branches) {
            b.put("staff", db.count("""
                    SELECT COUNT(*) FROM users u WHERE u.tenant_id = :tenantId AND u.status <> 'DISABLED'
                       AND (u.all_branches OR u.is_owner OR EXISTS (SELECT 1 FROM user_branches ub WHERE ub.tenant_id = u.tenant_id AND ub.user_id = u.id AND ub.branch_id = :b))""",
                    map("b", b.lng("id"))));
        }

        if (sales) {
            merge(byBranch, db.list("""
                    SELECT s.branch_id,
                           COALESCE(COUNT(*) FILTER (WHERE s.status = 'COMPLETED'), 0) AS sales_count,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.total ELSE 0 END), 0) AS sales_total,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.net_total ELSE 0 END), 0) AS net_sales,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.tax_total ELSE 0 END), 0) AS tax,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.discount_total ELSE 0 END), 0) AS discounts,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.cost_total + """ + SoldCost.LATE_SALE + """
                           ELSE 0 END), 0) AS cost,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN """ + SoldCost.PROFIT + """
                           ELSE 0 END), 0) AS gross_profit,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.credit_amount ELSE 0 END), 0) AS credit_sales,
                           COALESCE(SUM(CASE WHEN s.status = 'COMPLETED' THEN s.returned_total ELSE 0 END), 0) AS returns,
                           COALESCE(COUNT(*) FILTER (WHERE s.status = 'CANCELLED'), 0) AS cancelled_count,
                           COALESCE(SUM(CASE WHEN s.status = 'CANCELLED' THEN s.total ELSE 0 END), 0) AS cancelled_total,
                           COUNT(DISTINCT CASE WHEN s.status = 'COMPLETED' THEN s.customer_id ELSE NULL END) AS customers
                      FROM sales s WHERE s.tenant_id = :tenantId AND s.sale_date BETWEEN :from AND :to""" + scope("s.branch_id", branchId)
                    + " GROUP BY s.branch_id", p), "branchId");
            // Bargaining: how far below the list price goods were sold, by agreement with the customer.
            merge(byBranch, db.list("""
                    SELECT s.branch_id, COALESCE(SUM(""" + SoldCost.BARGAINED + """
                    ), 0) AS bargained,
                           COALESCE(COUNT(*) FILTER (WHERE """ + SoldCost.LISTED + """
                           > l.unit_price), 0) AS bargained_lines
                      FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id
                      JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                     WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to""" + scope("s.branch_id", branchId)
                    + " GROUP BY s.branch_id", p), "branchId");
            merge(byBranch, db.list("""
                    SELECT y.branch_id, COALESCE(SUM(y.amount), 0) AS money_in FROM payments y
                     WHERE y.tenant_id = :tenantId AND y.direction = 'IN' AND y.status = 'POSTED' AND y.payment_date BETWEEN :from AND :to"""
                    + scope("y.branch_id", branchId) + " GROUP BY y.branch_id", p), "branchId");

            out.put("daily", db.list("""
                    SELECT s.sale_date AS day, s.branch_id, COUNT(*) AS sales_count, SUM(s.total) AS sales_total, SUM(""" + SoldCost.PROFIT + """
                    ) AS gross_profit
                      FROM sales s WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to"""
                    + scope("s.branch_id", branchId) + " GROUP BY s.sale_date, s.branch_id ORDER BY s.sale_date", p));
            out.put("staff", staff(p, branchId, activity));
            out.put("products", db.list("""
                    SELECT p.id, p.name, p.sku, u.code AS unit_code, SUM(l.base_quantity - l.returned_base_quantity) AS quantity,
                           SUM(l.gross_amount) AS sales_total, SUM(l.net_amount - l.returned_net) AS net_sales,
                           SUM(l.net_amount - l.returned_net - """ + SoldCost.LINE + """
                           ) AS gross_profit, COUNT(DISTINCT s.id) AS sales_count,
                           COUNT(DISTINCT s.customer_id) AS customers, SUM(""" + SoldCost.BARGAINED + """
                           ) AS bargained
                      FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id
                      JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                      JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                     WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to"""
                    + scope("s.branch_id", branchId) + " GROUP BY p.id, p.name, p.sku, u.code ORDER BY net_sales DESC LIMIT 15", p));
            // The most sold by quantity (which can differ from the biggest earners).
            out.put("productsByQuantity", db.list("""
                    SELECT p.id, p.name, p.sku, u.code AS unit_code, SUM(l.base_quantity - l.returned_base_quantity) AS quantity,
                           SUM(l.gross_amount) AS sales_total, COUNT(DISTINCT s.id) AS sales_count
                      FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id
                      JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                      JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                     WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to"""
                    + scope("s.branch_id", branchId) + " GROUP BY p.id, p.name, p.sku, u.code ORDER BY quantity DESC, sales_total DESC LIMIT 10", p));
            out.putAll(customers(p, branchId));
            if (costs) out.put("pricing", pricing.compare(p, scope("s.branch_id", branchId)));
            out.put("payments", db.list("""
                    SELECT y.method, y.branch_id, COUNT(*) AS count, SUM(y.amount) AS amount FROM payments y
                     WHERE y.tenant_id = :tenantId AND y.direction = 'IN' AND y.status = 'POSTED' AND y.payment_date BETWEEN :from AND :to"""
                    + scope("y.branch_id", branchId) + " GROUP BY y.method, y.branch_id ORDER BY amount DESC", p));
        }

        if (stock) {
            merge(byBranch, db.list("""
                    SELECT x.branch_id, COUNT(*) AS products,
                           COALESCE(COUNT(*) FILTER (WHERE x.qty <= 0 AND (p.reorder_level > 0 OR x.tracked)), 0) AS out_of_stock,
                           COALESCE(COUNT(*) FILTER (WHERE p.reorder_level > 0 AND x.qty > 0 AND x.qty <= p.reorder_level), 0) AS low_stock,
                           COALESCE(SUM(GREATEST(x.qty, 0)), 0) AS units, COALESCE(SUM(x.val), 0) AS stock_value
                      FROM (SELECT w.branch_id, pr.id AS product_id, COALESCE(SUM(b.quantity), 0) AS qty, COALESCE(SUM(b.total_value), 0) AS val,
                                   COUNT(b.id) > 0 AS tracked
                              FROM products pr JOIN warehouses w ON w.tenant_id = pr.tenant_id AND w.status = 'ACTIVE' AND w.kind = 'SHOP'
                              LEFT JOIN stock_balances b ON b.tenant_id = pr.tenant_id AND b.product_id = pr.id AND b.warehouse_id = w.id
                             WHERE pr.tenant_id = :tenantId AND pr.deleted_at IS NULL AND pr.status = 'ACTIVE' AND pr.is_stocked"""
                    + scope("w.branch_id", branchId) + """
                             GROUP BY w.branch_id, pr.id) x
                      JOIN products p ON p.tenant_id = :tenantId AND p.id = x.product_id
                     GROUP BY x.branch_id""", p), "branchId");
            out.put("movements", db.list("""
                    SELECT m.branch_id, m.movement_type, COUNT(*) AS count, SUM(m.quantity) AS quantity, SUM(m.value) AS value FROM stock_movements m
                      JOIN warehouses mw ON mw.tenant_id = m.tenant_id AND mw.id = m.warehouse_id
                     WHERE m.tenant_id = :tenantId AND m.movement_date BETWEEN :from AND :to""" + scope("m.branch_id", branchId)
                    + com.inventrypro.inventory.Locations.visible("mw")
                    + " GROUP BY m.branch_id, m.movement_type ORDER BY m.movement_type", p));
        }

        if (buying) {
            merge(byBranch, db.list("""
                    SELECT g.branch_id, COUNT(*) AS receipts, COALESCE(SUM(g.total_cost), 0) AS purchases_received FROM goods_receipts g
                     WHERE g.tenant_id = :tenantId AND g.received_on BETWEEN :from AND :to""" + scope("g.branch_id", branchId) + " GROUP BY g.branch_id", p), "branchId");
        }

        if (expenses) {
            merge(byBranch, db.list("""
                    SELECT e.branch_id, COUNT(*) AS expense_count, COALESCE(SUM(e.total), 0) AS expenses FROM expenses e
                     WHERE e.tenant_id = :tenantId AND e.status = 'POSTED' AND e.expense_date BETWEEN :from AND :to"""
                    + scope("e.branch_id", branchId) + " GROUP BY e.branch_id", p), "branchId");
        }

        if (activity) {
            merge(byBranch, db.list("""
                    SELECT a.branch_id, COUNT(*) AS activity FROM audit_logs a
                     WHERE a.tenant_id = :tenantId AND a.created_at >= :from AND a.created_at < (CAST(:to AS date) + 1)
                       AND a.action NOT IN ('LOGIN', 'LOGIN_FAILED')""" + scope("a.branch_id", branchId) + " GROUP BY a.branch_id", p), "branchId");
        }

        if (sales) {
            out.put("tills", db.list("""
                    SELECT t.id, t.branch_id, b.name AS branch_name, t.user_id, u.full_name, t.status, t.opened_at, t.closed_at, t.opening_float, t.auto_opened,
                           t.cash_sales, t.cash_received, t.cash_paid_out, t.cancelled_cash, t.expected_cash, t.counted_cash, t.variance, t.notes
                      FROM till_sessions t JOIN branches b ON b.tenant_id = t.tenant_id AND b.id = t.branch_id JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.user_id
                     WHERE t.tenant_id = :tenantId AND (t.status = 'OPEN' OR (t.closed_at >= :from AND t.closed_at < (CAST(:to AS date) + 1)))"""
                    + scope("t.branch_id", branchId) + " ORDER BY t.status = 'OPEN' DESC, t.closed_at DESC LIMIT 200", p));
        }
        if (activity) {
            out.put("flags", db.list("""
                    SELECT a.id, a.action, a.summary, a.actor_name, a.user_id, a.branch_id, b.name AS branch_name, a.entity_type, a.entity_id, a.created_at
                      FROM audit_logs a LEFT JOIN branches b ON b.tenant_id = a.tenant_id AND b.id = a.branch_id
                     WHERE a.tenant_id = :tenantId AND a.created_at >= :from AND a.created_at < (CAST(:to AS date) + 1)
                       AND (a.action LIKE 'FLAG\\_%' OR a.action IN ('SALE_CANCELLED', 'CART_CLEARED', 'CART_ITEM_REMOVED', 'RECEIPT_REPRINTED', 'PASSWORD_RESET_BY_MANAGER'))"""
                    + scope("a.branch_id", branchId) + " ORDER BY a.id DESC LIMIT 300", p));
        }
        if (!costs) {
            for (Row b : branches) List.of("cost", "grossProfit", "stockValue").forEach(b::remove);
            if (out.get("daily") instanceof List<?> l) l.forEach(r -> ((Row) r).remove("grossProfit"));
            if (out.get("products") instanceof List<?> l) l.forEach(r -> ((Row) r).remove("grossProfit"));
            if (out.get("staff") instanceof List<?> l) l.forEach(r -> ((Row) r).remove("grossProfit"));
            if (out.get("movements") instanceof List<?> l) l.forEach(r -> ((Row) r).remove("value"));
        }
        // The owner also sees what sits in the warehouse (not counted in the branches' shop stock above).
        if (stock && com.inventrypro.inventory.Locations.seesWarehouses() && Principals.can("warehouse.manage")) {
            Row wh = db.require("Warehouse", """
                    SELECT COUNT(DISTINCT w.id) AS warehouses, COALESCE(SUM(GREATEST(b.quantity, 0)), 0) AS units, COALESCE(SUM(b.total_value), 0) AS value,
                           (SELECT COUNT(*) FROM stock_transfers t WHERE t.tenant_id = :tenantId AND t.status = 'RECEIVED' AND t.received_on BETWEEN :from AND :to) AS transfers_received,
                           (SELECT COALESCE(SUM(t.shortage_value), 0) FROM stock_transfers t WHERE t.tenant_id = :tenantId AND t.status = 'RECEIVED' AND t.received_on BETWEEN :from AND :to) AS transfer_shortages
                      FROM warehouses w LEFT JOIN stock_balances b ON b.tenant_id = w.tenant_id AND b.warehouse_id = w.id
                     WHERE w.tenant_id = :tenantId AND w.kind = 'WAREHOUSE' AND w.status = 'ACTIVE'""", p);
            if (wh.lng("warehouses") > 0) out.put("warehouse", wh);
        }
        out.put("branches", branches);
        out.put("totals", totals(branches));
        return out;
    }

    /** Everyone the reader can see, with what they sold, cancelled and collected, and how much they did in the app. */
    /** The customers who bought the most in the period, what each bought most, and how much came from walk-in customers. */
    private Map<String, Object> customers(Map<String, Object> p, Long branchId) {
        List<Row> top = db.list("""
                SELECT c.id, c.code, c.name, c.phone, COUNT(*) AS visits, SUM(s.total) AS total, SUM(s.credit_amount) AS on_credit,
                       MIN(s.sale_date) AS first_visit, MAX(s.sale_date) AS last_visit, COUNT(DISTINCT s.branch_id) AS branches
                  FROM sales s JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                 WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to"""
                + scope("s.branch_id", branchId) + " GROUP BY c.id, c.code, c.name, c.phone ORDER BY total DESC LIMIT 20", p);
        if (!top.isEmpty()) {
            Map<String, Object> q = new java.util.HashMap<>(p);
            q.put("ids", top.stream().map(c -> c.lng("id")).toList());
            Map<Long, List<Row>> bought = db.list("""
                    SELECT s.customer_id, p.id AS product_id, p.name, u.code AS unit_code, SUM(l.base_quantity - l.returned_base_quantity) AS quantity,
                           SUM(l.gross_amount) AS amount, COUNT(DISTINCT s.id) AS times
                      FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id
                      JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                     WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to AND s.customer_id IN (:ids)"""
                    + scope("s.branch_id", branchId) + " GROUP BY s.customer_id, p.id, p.name, u.code ORDER BY s.customer_id, quantity DESC, amount DESC", q)
                    .stream().collect(Collectors.groupingBy(r -> r.lng("customerId"), LinkedHashMap::new, Collectors.toList()));
            for (Row c : top) {
                List<Row> theirs = bought.getOrDefault(c.lng("id"), List.of());
                theirs.forEach(r -> r.remove("customerId"));
                c.put("products", theirs.stream().limit(5).toList());
                c.put("productCount", theirs.size());
            }
        }
        Row walkIn = db.require("Walk-in", """
                SELECT COUNT(*) AS visits, COALESCE(SUM(s.total), 0) AS total FROM sales s
                 WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.customer_id IS NULL AND s.sale_date BETWEEN :from AND :to"""
                + scope("s.branch_id", branchId), p);
        return map("customers", top, "walkIn", walkIn);
    }

    private List<Row> staff(Map<String, Object> p, Long branchId, boolean activity) {
        List<Row> people = db.list("""
                SELECT u.id AS user_id, u.full_name, u.status, u.is_owner AS owner, u.all_branches, u.last_login_at,
                       (SELECT string_agg(r.name, ', ' ORDER BY r.name) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
                         WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id) AS roles,
                       (SELECT string_agg(b.name, ', ' ORDER BY b.name) FROM user_branches ub JOIN branches b ON b.tenant_id = ub.tenant_id AND b.id = ub.branch_id
                         WHERE ub.tenant_id = u.tenant_id AND ub.user_id = u.id) AS branches
                  FROM users u WHERE u.tenant_id = :tenantId ORDER BY u.is_owner DESC, u.full_name""", p);
        boolean all = Principals.require().allBranches();
        Map<Long, Row> byUser = new LinkedHashMap<>();
        for (Row u : people) {
            if (!u.bool("allBranches") && !u.bool("owner")) {
                List<Long> theirs = db.list("SELECT branch_id FROM user_branches WHERE tenant_id = :tenantId AND user_id = :u", map("u", u.lng("userId")))
                        .stream().map(r -> r.lng("branchId")).toList();
                if (branchId != null && !theirs.contains(branchId)) continue;
                if (!all && !Principals.require().branchIds().containsAll(theirs)) continue;
            } else if (!all || branchId != null) {
                u.put("acrossBranches", true);
            }
            byUser.put(u.lng("userId"), u);
        }
        merge(byUser, db.list("""
                SELECT s.created_by AS user_id, COUNT(*) AS sales_count, SUM(s.total) AS sales_total, SUM(""" + SoldCost.PROFIT + """
                ) AS gross_profit,
                       SUM(s.discount_total) AS discounts, SUM(s.returned_total) AS returns, MAX(s.created_at) AS last_sale_at
                  FROM sales s WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to AND s.created_by IS NOT NULL"""
                + scope("s.branch_id", branchId) + " GROUP BY s.created_by", p), "userId");
        merge(byUser, db.list("""
                SELECT s.created_by AS user_id, COALESCE(SUM(""" + SoldCost.BARGAINED + """
                ), 0) AS bargained,
                       COALESCE(COUNT(*) FILTER (WHERE """ + SoldCost.LISTED + """
                       > l.unit_price), 0) AS bargained_lines
                  FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id
                  JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                 WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to AND s.created_by IS NOT NULL"""
                + scope("s.branch_id", branchId) + " GROUP BY s.created_by", p), "userId");
        merge(byUser, db.list("""
                SELECT s.cancelled_by AS user_id, COUNT(*) AS cancelled_count, SUM(s.total) AS cancelled_total
                  FROM sales s WHERE s.tenant_id = :tenantId AND s.status = 'CANCELLED' AND s.sale_date BETWEEN :from AND :to AND s.cancelled_by IS NOT NULL"""
                + scope("s.branch_id", branchId) + " GROUP BY s.cancelled_by", p), "userId");
        merge(byUser, db.list("""
                SELECT y.created_by AS user_id, SUM(y.amount) AS money_in FROM payments y
                 WHERE y.tenant_id = :tenantId AND y.direction = 'IN' AND y.status = 'POSTED' AND y.payment_date BETWEEN :from AND :to AND y.created_by IS NOT NULL"""
                + scope("y.branch_id", branchId) + " GROUP BY y.created_by", p), "userId");
        merge(byUser, db.list("""
                SELECT t.user_id, COUNT(*) AS tills_closed, COALESCE(COUNT(*) FILTER (WHERE t.variance < 0), 0) AS tills_short,
                       COALESCE(SUM(LEAST(t.variance, 0)), 0) AS till_shortage, COALESCE(SUM(t.variance), 0) AS till_variance
                  FROM till_sessions t WHERE t.tenant_id = :tenantId AND t.status = 'CLOSED'
                   AND t.closed_at >= :from AND t.closed_at < (CAST(:to AS date) + 1)""" + scope("t.branch_id", branchId) + " GROUP BY t.user_id", p), "userId");
        if (activity) {
            merge(byUser, db.list("""
                    SELECT a.user_id, COUNT(*) FILTER (WHERE a.action NOT IN ('LOGIN', 'LOGIN_FAILED')) AS activity, COUNT(*) FILTER (WHERE a.action = 'LOGIN') AS sign_ins,
                           COUNT(*) FILTER (WHERE a.action = 'LOGIN_FAILED') AS failed_sign_ins, MAX(a.created_at) AS last_activity_at,
                           COUNT(*) FILTER (WHERE a.action IN ('CART_CLEARED', 'CART_ITEM_REMOVED')) AS voids,
                           COALESCE(SUM(CASE WHEN a.action IN ('CART_CLEARED', 'CART_ITEM_REMOVED') THEN CAST(a.details->>'value' AS DECIMAL(19,2)) ELSE 0 END), 0) AS void_value,
                           COUNT(*) FILTER (WHERE a.action = 'RECEIPT_REPRINTED') AS reprints, COUNT(*) FILTER (WHERE a.action LIKE 'FLAG\\_%' AND a.action <> 'FLAG_ACCOUNT_LOCKED') AS flags
                      FROM audit_logs a WHERE a.tenant_id = :tenantId AND a.user_id IS NOT NULL
                       AND a.created_at >= :from AND a.created_at < (CAST(:to AS date) + 1)""" + scope("a.branch_id", branchId)
                    + " GROUP BY a.user_id", p), "userId");
        }
        List<Row> list = new ArrayList<>(byUser.values());
        list.sort((a, b) -> num(b, "salesTotal").compareTo(num(a, "salesTotal")));
        return list;
    }

    /** The reader's branches, narrowed to one branch when chosen. */
    private static String scope(String column, Long branchId) {
        return BranchScope.clause(column) + (branchId == null ? "" : " AND " + column + " = :branch");
    }

    private static void merge(Map<Long, Row> into, List<Row> rows, String key) {
        for (Row r : rows) {
            Row target = into.get(r.lng(key));
            if (target == null) continue;
            r.forEach((k, v) -> { if (!k.equals(key)) target.put(k, v); });
        }
    }

    private static BigDecimal num(Row r, String k) {
        return r.get(k) == null ? BigDecimal.ZERO : r.dec(k);
    }

    private static Row totals(List<Row> branches) {
        Row t = new Row();
        for (Row b : branches) {
            b.forEach((k, v) -> {
                if (v instanceof Number n && !List.of("id").contains(k)) {
                    BigDecimal add = new BigDecimal(n.toString());
                    t.merge(k, add, (x, y) -> ((BigDecimal) x).add((BigDecimal) y));
                }
            });
        }
        return t;
    }
}
