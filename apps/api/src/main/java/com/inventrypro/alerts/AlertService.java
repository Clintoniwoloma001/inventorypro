package com.inventrypro.alerts;

import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.sales.SoldCost;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Things that need someone's attention. {@link #live()} works them out on demand for the signed-in user's permissions;
 * {@link #scan()} runs from a job and turns them into notifications, each sent once (de-duplicated by key).
 */
@Service
@RequiredArgsConstructor
public class AlertService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final NotificationService notifications;

    private static String naira(BigDecimal v) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.UK);
        f.setMinimumFractionDigits(2);
        f.setMaximumFractionDigits(2);
        return "₦" + f.format(v);
    }

    private static Row alert(String key, String severity, String title, String body, String link, long count) {
        return new Row().with("key", key).with("severity", severity).with("title", title).with("body", body).with("link", link).with("count", count);
    }

    // ------------------------------------------------------------------ live, per user

    @Transactional(readOnly = true)
    public List<Row> live() {
        LocalDate today = settings.today();
        List<Row> out = new ArrayList<>();
        Map<String, Object> scope = BranchScope.params(map("today", today, "soon", today.plusDays(7), "expiry", today.plusDays(30)));
        if (Principals.can("inventory.view")) {
            List<Row> out0 = myStockAlerts(true);
            if (!out0.isEmpty()) {
                out.add(alert("OUT_OF_STOCK", "CRITICAL", out0.size() + (out0.size() == 1 ? " product is" : " products are") + " out of stock",
                        names(out0), "/app/stock?filter=out", out0.size()));
            }
            List<Row> low = myStockAlerts(false);
            if (!low.isEmpty()) {
                out.add(alert("LOW_STOCK", "WARNING", low.size() + (low.size() == 1 ? " product is" : " products are") + " running low",
                        names(low), "/app/stock?filter=low", low.size()));
            }
            Row exp = db.require("Batches", """
                    SELECT COUNT(*) AS n FROM product_batches pb WHERE pb.tenant_id = :tenantId AND pb.expiry_date IS NOT NULL AND pb.expiry_date <= :expiry
                       AND (SELECT COALESCE(SUM(m.quantity), 0) FROM stock_movements m WHERE m.tenant_id = pb.tenant_id AND m.product_id = pb.product_id AND m.batch_no = pb.batch_no) > 0""", scope);
            if (exp.lng("n") > 0) out.add(alert("BATCH_EXPIRY", "WARNING", exp.lng("n") + " batch(es) expire within 30 days", "Sell or write them off before they expire.", "/app/stock", exp.lng("n")));
        }
        if (Principals.can("customers.balances") || Principals.can("receipts.create")) {
            Row r = db.require("Receivables", """
                    SELECT COUNT(*) AS n, COALESCE(SUM(o.open_amount), 0) AS amount FROM open_items o
                     WHERE o.tenant_id = :tenantId AND o.party_type = 'CUSTOMER' AND o.side = 'CHARGE' AND o.open_amount > 0 AND o.due_date < :today""" + BranchScope.clause("o.branch_id"), scope);
            if (r.lng("n") > 0) out.add(alert("CUSTOMER_OVERDUE", "CRITICAL", r.lng("n") + " customer invoice(s) overdue",
                    naira(r.dec("amount")) + " is past due. Follow up and record the payments.", "/app/sales?status=OVERDUE", r.lng("n")));
        }
        if (Principals.can("warehouse.manage") && com.inventrypro.inventory.Locations.seesWarehouses()) {
            List<Row> wl = warehouseAlerts();
            if (!wl.isEmpty()) out.add(alert("WAREHOUSE_LOW", "WARNING", wl.size() + " product(s) low or finished in the warehouse", names(wl) + " Order from the supplier.",
                    "/app/warehouse", wl.size()));
            long asked = db.count("SELECT COUNT(*) FROM stock_transfers WHERE tenant_id = :tenantId AND status = 'REQUESTED'", map());
            if (asked > 0) out.add(alert("TRANSFER_REQUESTED", "WARNING", asked + " request(s) from shops for warehouse stock", "Send the goods, or withdraw the request.",
                    "/app/warehouse?tab=transfers", asked));
        }
        if (Principals.can("inventory.transfer")) {
            long incoming = db.count("""
                    SELECT COUNT(*) FROM stock_transfers t JOIN warehouses w ON w.tenant_id = t.tenant_id AND w.id = t.to_warehouse_id
                     WHERE t.tenant_id = :tenantId AND t.status = 'IN_TRANSIT' AND w.kind = 'SHOP'""" + BranchScope.clause("t.to_branch_id"), BranchScope.params(map()));
            if (incoming > 0) out.add(alert("TRANSFER_INCOMING", "INFO", incoming + " deliver" + (incoming == 1 ? "y" : "ies") + " from the warehouse to confirm",
                    "Count the goods when they arrive and confirm receipt.", "/app/stock?tab=transfers", incoming));
        }
        if (Principals.can("sales.view_all")) {
            long open = db.count("SELECT COUNT(*) FROM till_sessions t WHERE t.tenant_id = :tenantId AND t.status = 'OPEN' AND t.opened_at < :todayStart"
                    + BranchScope.clause("t.branch_id"), BranchScope.params(map("todayStart", today.atStartOfDay())));
            if (open > 0) out.add(alert("TILL_OPEN", "WARNING", open + " till(s) not closed since an earlier day",
                    "Cash has not been counted. Ask the cashier to close their till, or close it for them from Reports.", "/app/reports?section=tills", open));
        }
        if (Principals.can("supplier_payments.create") || Principals.can("suppliers.view")) {
            Row p = db.require("Payables", """
                    SELECT COUNT(*) AS n, COALESCE(SUM(o.open_amount), 0) AS amount, COALESCE(COUNT(*) FILTER (WHERE o.due_date < :today), 0) AS late FROM open_items o
                     WHERE o.tenant_id = :tenantId AND o.party_type = 'SUPPLIER' AND o.side = 'CHARGE' AND o.open_amount > 0 AND o.due_date <= :soon""" + BranchScope.clause("o.branch_id"), scope);
            if (p.lng("n") > 0) out.add(alert("SUPPLIER_PAYMENT_DUE", p.dec("late").signum() > 0 ? "CRITICAL" : "WARNING",
                    p.lng("n") + " supplier bill(s) due within 7 days",
                    naira(p.dec("amount")) + " to pay" + (p.dec("late").signum() > 0 ? ", " + p.dec("late").stripTrailingZeros().toPlainString() + " already overdue." : "."),
                    "/app/suppliers?owing=1", p.lng("n")));
        }
        if (Principals.can("purchases.approve")) {
            long n = db.count("SELECT COUNT(*) FROM purchase_orders o WHERE o.tenant_id = :tenantId AND o.status = 'DRAFT'" + BranchScope.clause("o.branch_id"), scope);
            if (n > 0) out.add(alert("PURCHASE_APPROVAL", "INFO", n + " purchase order(s) awaiting approval", "Approve them so the goods can be received.", "/app/purchasing?status=DRAFT", n));
        }
        if (Principals.can("purchases.view")) {
            long n = db.count("""
                    SELECT COUNT(*) FROM purchase_orders o WHERE o.tenant_id = :tenantId AND o.status IN ('APPROVED','PARTIALLY_RECEIVED')
                       AND o.expected_date IS NOT NULL AND o.expected_date < :today""" + BranchScope.clause("o.branch_id"), scope);
            if (n > 0) out.add(alert("PURCHASE_OVERDUE", "WARNING", n + " supplier deliver" + (n == 1 ? "y is" : "ies are") + " late",
                    "The expected delivery date has passed. Contact the supplier or update the order.", "/app/purchasing?status=APPROVED", n));
        }
        if (Principals.can("billing.manage")) {
            db.one("""
                    SELECT status, billing_cycle, trial_ends_at, current_period_end, grace_ends_at FROM subscriptions WHERE tenant_id = :tenantId""", map()).ifPresent(s -> {
                String st = s.str("status");
                if ("PAST_DUE".equals(st)) out.add(alert("SUBSCRIPTION", "CRITICAL", "Subscription payment overdue", "Renew to keep recording sales.", "/app/billing", 1));
                else if ("EXPIRED".equals(st) || "CANCELLED".equals(st) || "PENDING_PAYMENT".equals(st)) {
                    out.add(alert("SUBSCRIPTION", "CRITICAL", "Subscription not active", "Your records are safe, but nothing new can be saved until you renew.", "/app/billing", 1));
                } else if ("TRIALING".equals(st) && s.get("trialEndsAt") != null) {
                    long days = ChronoUnit.DAYS.between(java.time.Instant.now(), s.instant("trialEndsAt"));
                    if (days <= 7) out.add(alert("SUBSCRIPTION", "WARNING", "Free trial ends in " + Math.max(days, 0) + " day(s)", "Choose a plan to keep using InventryPro.", "/app/billing", 1));
                }
            });
        }
        return out;
    }

    private List<Row> stockAlerts(boolean out) {
        String cond = out
                ? "COALESCE(t.qty, 0) <= 0 AND (p.reorder_level > 0 OR EXISTS (SELECT 1 FROM stock_movements m JOIN warehouses mw ON mw.tenant_id = m.tenant_id"
                  + " AND mw.id = m.warehouse_id WHERE m.tenant_id = p.tenant_id AND m.product_id = p.id AND mw.kind = 'SHOP'))"
                : "p.reorder_level > 0 AND COALESCE(t.qty, 0) > 0 AND t.qty <= p.reorder_level";
        // Shop stock: what can be sold. The warehouse has its own alerts, for the owner.
        return db.list("""
                SELECT p.id, p.name, COALESCE(t.qty, 0) AS quantity, p.reorder_level FROM products p
                  LEFT JOIN (SELECT b.product_id, SUM(b.quantity) AS qty FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                              WHERE b.tenant_id = :tenantId AND w.kind = 'SHOP' GROUP BY b.product_id) t ON t.product_id = p.id
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked""" + " AND " + cond + " ORDER BY p.name LIMIT 200");
    }

    /**
     * Stock alerts for one branch: products that branch has carried (any stock movement there) and now has none of, or that are at
     * or below their reorder level there.
     */
    private List<Row> stockAlerts(boolean out, long branchId) {
        String cond = out
                ? "COALESCE(t.qty, 0) <= 0 AND EXISTS (SELECT 1 FROM stock_movements m JOIN warehouses mw ON mw.tenant_id = m.tenant_id AND mw.id = m.warehouse_id"
                  + " WHERE m.tenant_id = p.tenant_id AND m.product_id = p.id AND m.branch_id = :branch AND mw.kind = 'SHOP')"
                : "p.reorder_level > 0 AND COALESCE(t.qty, 0) > 0 AND t.qty <= p.reorder_level";
        return db.list("""
                SELECT p.id, p.name, COALESCE(t.qty, 0) AS quantity, p.reorder_level FROM products p
                  LEFT JOIN (SELECT b.product_id, SUM(b.quantity) AS qty FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                              WHERE b.tenant_id = :tenantId AND w.branch_id = :branch AND w.kind = 'SHOP' GROUP BY b.product_id) t ON t.product_id = p.id
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked""" + " AND " + cond + " ORDER BY p.name LIMIT 200",
                map("branch", branchId));
    }

    /** Products at or below their warehouse reorder level (or finished) in any warehouse. For the owner only. */
    private List<Row> warehouseAlerts() {
        return db.list("""
                SELECT p.id, CONCAT(p.name, ' (', w.name, ')') AS name, b.quantity FROM stock_balances b
                  JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                  JOIN products p ON p.tenant_id = b.tenant_id AND p.id = b.product_id
                 WHERE b.tenant_id = :tenantId AND w.kind = 'WAREHOUSE' AND w.status = 'ACTIVE' AND p.deleted_at IS NULL AND p.status = 'ACTIVE'
                   AND (b.quantity <= 0 OR (COALESCE(p.warehouse_reorder_level, 0) > 0 AND b.quantity <= p.warehouse_reorder_level))
                 ORDER BY b.quantity > 0, p.name LIMIT 200""");
    }

    /** Whole-business stock for people who see every branch; their own branches' stock for everyone else. */
    private List<Row> myStockAlerts(boolean out) {
        AuthPrincipal me = Principals.require();
        if (me.allBranches()) return stockAlerts(out);
        Map<Long, Row> seen = new java.util.LinkedHashMap<>();
        for (Long b : me.branchIds()) for (Row r : stockAlerts(out, b)) seen.putIfAbsent(r.lng("id"), r);
        return new ArrayList<>(seen.values());
    }

    private static String names(List<Row> rows) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(rows.size(), 4); i++) b.append(i == 0 ? "" : ", ").append(rows.get(i).str("name"));
        if (rows.size() > 4) b.append(" and ").append(rows.size() - 4).append(" more");
        return b.append(".").toString();
    }

    // ------------------------------------------------------------------ scheduled scan, per tenant

    private void stockScan(List<Row> out, List<Row> low, String prefix, String keySuffix, LocalDate today, Long branchId) {
        if (!out.isEmpty()) {
            notifications.send(NotificationEvent.OUT_OF_STOCK, "CRITICAL", prefix + out.size() + " product(s) out of stock", names(out) + " Re-order to keep selling.",
                    "/app/stock?filter=out", "out-of-stock" + keySuffix + ":" + today, branchId);
        }
        if (!low.isEmpty()) {
            notifications.send(NotificationEvent.LOW_STOCK, "WARNING", prefix + low.size() + " product(s) at or below their reorder level", names(low),
                    "/app/stock?filter=low", "low-stock" + keySuffix + ":" + today, branchId);
        }
    }

    /** Sends each condition once. Keys include the date or the document, so a reminder repeats daily at most. */
    @Transactional
    public void scan() {
        LocalDate today = settings.today();
        // One business-wide alert for a single-branch business; with several branches, one per branch, sent only to the people of
        // that branch (and those who see every branch), so a Lekki cashier is not rung about Ikeja's stock.
        List<Row> branches = db.list("SELECT id, name FROM branches WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY id");
        List<Row> wl = warehouseAlerts();
        if (!wl.isEmpty()) {
            notifications.send(NotificationEvent.WAREHOUSE_LOW, "WARNING", wl.size() + " product(s) low or finished in the warehouse",
                    names(wl) + " Order from the supplier.", "/app/warehouse", "warehouse-low:" + today, null);
        }
        if (branches.size() <= 1) {
            stockScan(stockAlerts(true), stockAlerts(false), "", "", today, null);
        } else {
            for (Row b : branches) {
                long id = b.lng("id");
                stockScan(stockAlerts(true, id), stockAlerts(false, id), b.str("name") + ": ", ":" + id, today, id);
            }
        }
        for (Row o : db.list("""
                SELECT o.id, o.doc_id, o.doc_number, o.due_date, o.open_amount, o.branch_id, c.name FROM open_items o JOIN customers c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
                 WHERE o.tenant_id = :tenantId AND o.party_type = 'CUSTOMER' AND o.side = 'CHARGE' AND o.open_amount > 0 AND o.due_date < :today ORDER BY o.due_date LIMIT 100""",
                map("today", today))) {
            long days = ChronoUnit.DAYS.between(o.date("dueDate"), today);
            notifications.send(NotificationEvent.CUSTOMER_OVERDUE, "WARNING", "Invoice " + o.str("docNumber") + " from " + o.str("name") + " is overdue",
                    naira(o.dec("openAmount")) + " was due on " + o.date("dueDate") + " (" + days + " day" + (days == 1 ? "" : "s") + " ago).",
                    "/app/sales/" + o.lng("docId"), "overdue:" + o.lng("id") + ":" + (days / 7), o.lng("branchId"));
        }
        for (Row o : db.list("""
                SELECT o.id, o.doc_id, o.doc_number, o.due_date, o.open_amount, o.branch_id, s.name, b.order_id, b.supplier_invoice_no FROM open_items o
                  JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id
                  LEFT JOIN supplier_invoices b ON b.tenant_id = o.tenant_id AND b.id = o.doc_id AND o.doc_type = 'SUPPLIER_BILL'
                 WHERE o.tenant_id = :tenantId AND o.party_type = 'SUPPLIER' AND o.side = 'CHARGE' AND o.open_amount > 0 AND o.due_date <= :soon ORDER BY o.due_date LIMIT 100""",
                map("soon", today.plusDays(3)))) {
            boolean late = o.date("dueDate").isBefore(today);
            notifications.send(NotificationEvent.SUPPLIER_PAYMENT_DUE, late ? "CRITICAL" : "WARNING",
                    (late ? "Overdue: pay " : "Due soon: pay ") + o.str("name"),
                    naira(o.dec("openAmount")) + " on invoice " + (o.str("supplierInvoiceNo") == null ? o.str("docNumber") : o.str("supplierInvoiceNo")) + " is due on " + o.date("dueDate") + ".",
                    o.lng("orderId") == null ? "/app/suppliers" : "/app/purchasing/" + o.lng("orderId"), "bill-due:" + o.lng("id") + (late ? ":late" : ""), o.lng("branchId"));
        }
        for (Row po : db.list("""
                SELECT o.id, o.order_no, o.expected_date, o.branch_id, s.name FROM purchase_orders o JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id
                 WHERE o.tenant_id = :tenantId AND o.status IN ('APPROVED','PARTIALLY_RECEIVED') AND o.expected_date IS NOT NULL AND o.expected_date < :today LIMIT 100""",
                map("today", today))) {
            notifications.send(NotificationEvent.PURCHASE_OVERDUE, "WARNING", "Delivery late: " + po.str("orderNo"),
                    po.str("name") + " was expected to deliver on " + po.date("expectedDate") + ".", "/app/purchasing/" + po.lng("id"), "po-late:" + po.lng("id"), po.lng("branchId"));
        }
        for (Row b : db.list("""
                SELECT pb.id, pb.batch_no, pb.expiry_date, p.name FROM product_batches pb JOIN products p ON p.tenant_id = pb.tenant_id AND p.id = pb.product_id
                 WHERE pb.tenant_id = :tenantId AND pb.expiry_date IS NOT NULL AND pb.expiry_date <= :expiry
                   AND (SELECT COALESCE(SUM(m.quantity), 0) FROM stock_movements m WHERE m.tenant_id = pb.tenant_id AND m.product_id = pb.product_id AND m.batch_no = pb.batch_no) > 0
                 LIMIT 100""", map("expiry", today.plusDays(30)))) {
            boolean expired = !b.date("expiryDate").isAfter(today);
            notifications.send(NotificationEvent.BATCH_EXPIRY, expired ? "CRITICAL" : "WARNING",
                    (expired ? "Expired: " : "Expiring soon: ") + b.str("name") + " batch " + b.str("batchNo"),
                    "Expiry date " + b.date("expiryDate") + ". Sell or write off the remaining stock.", "/app/stock",
                    "batch-expiry:" + b.lng("id") + (expired ? ":expired" : ""), null);
        }
    }

    // ------------------------------------------------------------------ dashboard

    @Transactional(readOnly = true)
    public Map<String, Object> dashboard() {
        LocalDate today = settings.today();
        LocalDate month = today.withDayOfMonth(1);
        Map<String, Object> p = BranchScope.params(map("today", today, "month", month, "from", today.minusDays(13), "soon", today.plusDays(7)));
        String scope = BranchScope.clause("s.branch_id");
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        boolean financial = Principals.can("dashboard.financial");
        boolean mine = !Principals.can("sales.view_all");
        if (mine) {
            scope += " AND s.created_by = :me";
            p.put("me", Principals.userIdOrNull());
        }
        Row t = db.require("Sales", "SELECT COUNT(*) AS count, COALESCE(SUM(total), 0) AS total FROM sales s WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date = :today" + scope, p);
        Row m = db.require("Sales", """
                SELECT COUNT(*) AS count, COALESCE(SUM(total), 0) AS total, COALESCE(SUM(""" + SoldCost.PROFIT + """
                ), 0) AS gross_profit
                  FROM sales s WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date >= :month""" + scope, p);
        out.put("salesToday", t);
        if (!financial) m.remove("grossProfit");
        out.put("salesMonth", m);
        out.put("mineOnly", mine);
        out.put("series", db.list("""
                SELECT s.sale_date AS day, COUNT(*) AS count, COALESCE(SUM(s.total), 0) AS total FROM sales s
                 WHERE s.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date >= :from""" + scope + " GROUP BY s.sale_date ORDER BY s.sale_date", p));
        out.put("recentSales", db.list("""
                SELECT s.id, s.invoice_no, s.sale_date, s.total, s.status, s.created_at, COALESCE(c.name, 'Walk-in customer') AS customer_name
                  FROM sales s LEFT JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                 WHERE s.tenant_id = :tenantId""" + scope + " ORDER BY s.id DESC LIMIT 8", p));
        out.put("topProducts", db.list("""
                SELECT p.id, p.name, SUM(l.quantity) AS quantity, SUM(l.gross_amount) AS revenue FROM sale_lines l
                  JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                 WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date >= :month""" + scope + " GROUP BY p.id ORDER BY revenue DESC LIMIT 5", p));
        if (Principals.can("inventory.view")) {
            Row st = db.require("Stock", """
                    SELECT COUNT(*) AS products, COALESCE(COUNT(*) FILTER (WHERE COALESCE(t.qty, 0) <= 0 AND (p.reorder_level > 0 OR t.product_id IS NOT NULL)), 0) AS out_of_stock,
                           COALESCE(COUNT(*) FILTER (WHERE p.reorder_level > 0 AND t.qty > 0 AND t.qty <= p.reorder_level), 0) AS low_stock, COALESCE(SUM(t.value), 0) AS value
                      FROM products p LEFT JOIN (SELECT b.product_id, SUM(b.quantity) AS qty, SUM(b.total_value) AS value FROM stock_balances b
                                                   JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                                                  WHERE b.tenant_id = :tenantId""" + BranchScope.clause("w.branch_id") + com.inventrypro.inventory.Locations.shopsOnly("w") + """
                                                  GROUP BY b.product_id) t
                        ON t.product_id = p.id
                     WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked""", BranchScope.params(map()));
            if (Principals.can("warehouse.manage") && com.inventrypro.inventory.Locations.seesWarehouses()) {
                Row wh = db.require("Warehouse", """
                        SELECT COUNT(DISTINCT w.id) AS warehouses, COALESCE(SUM(GREATEST(b.quantity, 0)), 0) AS units, COALESCE(SUM(b.total_value), 0) AS value
                          FROM warehouses w LEFT JOIN stock_balances b ON b.tenant_id = w.tenant_id AND b.warehouse_id = w.id
                         WHERE w.tenant_id = :tenantId AND w.kind = 'WAREHOUSE' AND w.status = 'ACTIVE'""", map());
                if (wh.lng("warehouses") > 0) st.put("warehouse", wh);
            }
            if (!Principals.can("products.view_cost")) st.remove("value");
            out.put("stock", st);
        }
        if (financial || Principals.can("customers.balances")) {
            out.put("receivables", db.require("Receivables", """
                    SELECT COALESCE(SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END), 0) AS total,
                           COALESCE(SUM(CASE WHEN o.side = 'CHARGE' AND o.due_date < :today THEN o.open_amount ELSE 0 END), 0) AS overdue
                      FROM open_items o WHERE o.tenant_id = :tenantId AND o.party_type = 'CUSTOMER'""" + BranchScope.clause("o.branch_id"), p));
        }
        if (financial || Principals.can("suppliers.view")) {
            out.put("payables", db.require("Payables", """
                    SELECT COALESCE(SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END), 0) AS total,
                           COALESCE(SUM(CASE WHEN o.side = 'CHARGE' AND o.due_date <= :soon THEN o.open_amount ELSE 0 END), 0) AS due_soon
                      FROM open_items o WHERE o.tenant_id = :tenantId AND o.party_type = 'SUPPLIER'""" + BranchScope.clause("o.branch_id"), p));
        }
        boolean wholeBusiness = Principals.current().map(AuthPrincipal::allBranches).orElse(true);
        if (financial && wholeBusiness) {
            out.put("cash", db.decimal("""
                    SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN money_accounts m ON m.tenant_id = l.tenant_id AND m.gl_account_id = l.account_id
                     WHERE l.tenant_id = :tenantId""", map()));
        }
        if (financial) {
            out.put("expensesMonth", db.decimal("SELECT COALESCE(SUM(e.total), 0) FROM expenses e WHERE e.tenant_id = :tenantId AND e.status = 'POSTED' AND e.expense_date >= :month"
                    + BranchScope.clause("e.branch_id"), p));
        }
        out.put("alerts", live());
        return out;
    }
}
