package com.inventrypro.platform;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.sales.SoldCost;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static com.inventrypro.common.SqlRows.map;

/**
 * Everything one business has recorded, read-only, for platform staff. Queries go through {@link TenantDb} with that
 * business as the tenant, so they cannot reach another one. Opening a business's records is itself recorded in the
 * platform audit log (at most once an hour per administrator and business). Secrets are never selected.
 */
@Service
@RequiredArgsConstructor
public class TenantDataService {
    private static final String BALANCE = "COALESCE((SELECT SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END) FROM open_items o WHERE o.tenant_id = c.tenant_id AND o.%s = c.id), 0)";
    /** Each stocked product in each active shop and warehouse, with the reorder level that applies there. */
    private static final String STOCK = """
            FROM (SELECT p.id, p.sku, p.name, u.code AS unit_code, w.name AS location, w.kind, br.name AS branch_name, COALESCE(b.quantity, 0) AS quantity,
                         COALESCE(b.reserved_quantity, 0) AS reserved, COALESCE(b.total_value, 0) AS value, p.selling_price, r.level AS reorder_level, b.updated_at,
                         CASE WHEN COALESCE(b.quantity, 0) <= 0 THEN 'OUT' WHEN r.level > 0 AND b.quantity <= r.level THEN 'LOW' ELSE 'OK' END AS stock_status
                    FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                    JOIN warehouses w ON w.tenant_id = p.tenant_id AND w.status = 'ACTIVE' JOIN branches br ON br.tenant_id = w.tenant_id AND br.id = w.branch_id
                    LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = w.id
                    CROSS JOIN LATERAL (SELECT COALESCE(CASE WHEN w.kind = 'WAREHOUSE' THEN p.warehouse_reorder_level ELSE p.reorder_level END, 0) AS level) r
                   WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked AND (b.id IS NOT NULL OR r.level > 0)) x
             WHERE (:q = '' OR x.name ILIKE :like OR x.sku ILIKE :like OR x.location ILIKE :like)""";

    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final AuditService audit;

    // ------------------------------------------------------------------ overview

    public Map<String, Object> insights(long tenantId, LocalDate from, LocalDate to) {
        return as(tenantId, () -> {
            Map<String, Object> p = period(from, to);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", p.get("from"));
            out.put("to", p.get("to"));
            out.put("counts", one("""
                    SELECT (SELECT COUNT(*) FROM customers WHERE tenant_id = :tenantId) AS customers, (SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId) AS users,
                           (SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId) AS employees, (SELECT COUNT(*) FROM suppliers WHERE tenant_id = :tenantId) AS suppliers,
                           (SELECT COUNT(*) FROM branches WHERE tenant_id = :tenantId) AS branches,
                           (SELECT COUNT(*) FROM products WHERE tenant_id = :tenantId AND deleted_at IS NULL) AS products,
                           (SELECT COUNT(*) FROM warehouses WHERE tenant_id = :tenantId AND kind = 'WAREHOUSE') AS warehouses,
                           (SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :tenantId) AS audit_entries""", map()));
            out.put("sales", one("""
                    SELECT COUNT(*) FILTER (WHERE status = 'COMPLETED') AS count, COALESCE(SUM(total) FILTER (WHERE status = 'COMPLETED'), 0) AS total,
                           COALESCE(SUM(""" + SoldCost.PROFIT + """
                           ) FILTER (WHERE status = 'COMPLETED'), 0) AS gross_profit,
                           COALESCE(SUM(discount_total) FILTER (WHERE status = 'COMPLETED'), 0) AS discounts,
                           COALESCE(SUM(credit_amount) FILTER (WHERE status = 'COMPLETED'), 0) AS on_credit,
                           COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled_count, COALESCE(SUM(total) FILTER (WHERE status = 'CANCELLED'), 0) AS cancelled_total
                      FROM sales s WHERE tenant_id = :tenantId AND sale_date BETWEEN :from AND :to""", p));
            // Profit and loss from the ledger, so it matches the business's own statement.
            Row pl = one("""
                    SELECT COALESCE(SUM(l.credit - l.debit) FILTER (WHERE a.type = 'REVENUE'), 0) AS revenue,
                           COALESCE(SUM(l.debit - l.credit) FILTER (WHERE a.type = 'COGS'), 0) AS cost_of_sales,
                           COALESCE(SUM(l.debit - l.credit) FILTER (WHERE a.type = 'EXPENSE'), 0) AS expenses,
                           COALESCE(SUM(l.debit - l.credit) FILTER (WHERE a.system_key = 'STOCK_LOSS'), 0) AS stock_losses
                      FROM journal_lines l JOIN journal_entries e ON e.tenant_id = l.tenant_id AND e.id = l.journal_entry_id
                      JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id
                     WHERE l.tenant_id = :tenantId AND e.entry_date BETWEEN :from AND :to""", p);
            pl.put("netProfit", pl.dec("revenue").subtract(pl.dec("costOfSales")).subtract(pl.dec("expenses")));
            pl.put("tillShortages", db.decimal("""
                    SELECT COALESCE(SUM(-variance), 0) FROM till_sessions WHERE tenant_id = :tenantId AND status = 'CLOSED' AND variance < 0
                       AND closed_at >= :fromTs AND closed_at < :toTs""", p));
            out.put("profitAndLoss", pl);
            out.put("balances", one("""
                    SELECT COALESCE(SUM(CASE WHEN side = 'CHARGE' THEN open_amount ELSE -open_amount END) FILTER (WHERE customer_id IS NOT NULL), 0) AS owed_by_customers,
                           COALESCE(SUM(CASE WHEN side = 'CHARGE' THEN open_amount ELSE -open_amount END) FILTER (WHERE supplier_id IS NOT NULL), 0) AS owed_to_suppliers
                      FROM open_items WHERE tenant_id = :tenantId""", map()));
            out.put("stock", one("SELECT COALESCE(SUM(x.value), 0) AS value, COUNT(*) FILTER (WHERE x.stock_status = 'OUT') AS out_of_stock, "
                    + "COUNT(*) FILTER (WHERE x.stock_status = 'LOW') AS low_stock, COALESCE(SUM(x.value) FILTER (WHERE x.kind = 'WAREHOUSE'), 0) AS warehouse_value "
                    + STOCK, map("q", "", "like", "%")));
            Row w = one("""
                    SELECT COUNT(*) FILTER (WHERE status = 'SENT') AS sent, COUNT(*) FILTER (WHERE status = 'OPENED') AS opened,
                           COUNT(*) FILTER (WHERE status = 'FAILED') AS failed, COUNT(*) FILTER (WHERE status = 'SKIPPED') AS skipped,
                           COUNT(*) FILTER (WHERE status IN ('QUEUED', 'SENDING')) AS waiting, COUNT(DISTINCT campaign_id) AS campaigns
                      FROM whatsapp_messages WHERE tenant_id = :tenantId AND created_at >= :fromTs AND created_at < :toTs""", p);
            rates(w, w.lng("sent") + w.lng("opened"));
            out.put("whatsapp", w);
            Row e = one("""
                    SELECT COUNT(*) FILTER (WHERE status = 'SENT') AS sent, COUNT(*) FILTER (WHERE status = 'FAILED') AS failed,
                           COUNT(*) FILTER (WHERE status NOT IN ('SENT', 'FAILED')) AS waiting
                      FROM email_outbox WHERE tenant_id = :tenantId AND created_at >= :fromTs AND created_at < :toTs""", p);
            rates(e, e.lng("sent"));
            out.put("email", e);
            out.put("branches", db.list("""
                    SELECT b.id, b.name, b.city, b.status, COUNT(s.id) AS sales_count, COALESCE(SUM(s.total), 0) AS sales_total,
                           COALESCE(SUM(""" + SoldCost.PROFIT + """
                           ), 0) AS gross_profit
                      FROM branches b LEFT JOIN sales s ON s.tenant_id = b.tenant_id AND s.branch_id = b.id AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to
                     WHERE b.tenant_id = :tenantId GROUP BY b.id, b.name, b.city, b.status ORDER BY sales_total DESC, b.name""", p));
            out.put("topProducts", db.list("""
                    SELECT p.id, p.name, SUM(l.base_quantity - l.returned_base_quantity) AS quantity, SUM(l.net_amount - l.returned_net) AS net_sales,
                           SUM(l.net_amount - l.returned_net - """ + SoldCost.LINE + """
                           ) AS gross_profit
                      FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                     WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to
                     GROUP BY p.id, p.name ORDER BY net_sales DESC LIMIT 10""", p));
            return out;
        });
    }

    /** Of the messages that were attempted, how many went out and how many failed. Null when none were attempted. */
    private static void rates(Row r, long good) {
        long bad = r.lng("failed"), tried = good + bad;
        r.put("sendRate", tried == 0 ? null : BigDecimal.valueOf(good * 100).divide(BigDecimal.valueOf(tried), 1, RoundingMode.HALF_UP));
        r.put("failRate", tried == 0 ? null : BigDecimal.valueOf(bad * 100).divide(BigDecimal.valueOf(tried), 1, RoundingMode.HALF_UP));
    }

    // ------------------------------------------------------------------ lists

    /** Lists with dates show the chosen period (everything when none is chosen); the others show what exists now. */
    public PageResult section(long tenantId, String section, String q, LocalDate from, LocalDate to, int page, int size) {
        return as(tenantId, () -> {
            Map<String, Object> p = period(from == null ? LocalDate.of(2000, 1, 1) : from, to);
            p.put("q", q.trim());
            p.put("like", "%" + q.trim() + "%");
            return switch (section) {
                case "sales" -> db.page("s.id, s.invoice_no, s.receipt_no, s.channel, s.sale_date, s.status, b.name AS branch_name, c.name AS customer_name, u.full_name AS sold_by, "
                                + "s.total, " + SoldCost.PROFIT + " AS gross_profit, s.discount_total, s.credit_amount, s.returned_total, s.created_at", """
                        FROM sales s JOIN branches b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id LEFT JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                        LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.created_by
                        WHERE s.tenant_id = :tenantId AND s.sale_date BETWEEN :from AND :to
                          AND (:q = '' OR s.invoice_no ILIKE :like OR s.receipt_no ILIKE :like OR c.name ILIKE :like OR u.full_name ILIKE :like)""", "s.id DESC", p, page, size);
                case "orders" -> db.page("o.id, o.order_no, o.customer_name, o.customer_phone, o.delivery_address, o.status, o.status_reason, o.total, o.created_at, o.proof_at, w.name AS location, s.invoice_no", """
                        FROM online_orders o JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id LEFT JOIN sales s ON s.tenant_id = o.tenant_id AND s.id = o.sale_id
                        WHERE o.tenant_id = :tenantId AND o.created_at >= :fromTs AND o.created_at < :toTs
                          AND (:q = '' OR o.order_no ILIKE :like OR o.customer_name ILIKE :like OR o.customer_phone ILIKE :like)""", "o.id DESC", p, page, size);
                case "customers" -> db.page("c.id, c.code, c.name, c.phone, c.email, c.contact_person, c.address_line, c.city, c.state, c.status, c.credit_limit, c.created_at, "
                                + BALANCE.formatted("customer_id") + " AS balance, "
                                + "(SELECT COUNT(*) FROM sales s WHERE s.tenant_id = c.tenant_id AND s.customer_id = c.id AND s.status = 'COMPLETED') AS purchases, "
                                + "(SELECT COALESCE(SUM(s.total), 0) FROM sales s WHERE s.tenant_id = c.tenant_id AND s.customer_id = c.id AND s.status = 'COMPLETED') AS spent, "
                                + "(SELECT MAX(s.sale_date) FROM sales s WHERE s.tenant_id = c.tenant_id AND s.customer_id = c.id AND s.status = 'COMPLETED') AS last_purchase",
                        "FROM customers c WHERE c.tenant_id = :tenantId AND (:q = '' OR c.name ILIKE :like OR c.phone ILIKE :like OR c.email ILIKE :like OR c.code ILIKE :like)",
                        "c.name, c.id", p, page, size);
                case "suppliers" -> db.page("c.id, c.code, c.name, c.phone, c.email, c.city, c.state, c.status, " + BALANCE.formatted("supplier_id") + " AS balance",
                        "FROM suppliers c WHERE c.tenant_id = :tenantId AND (:q = '' OR c.name ILIKE :like OR c.phone ILIKE :like OR c.code ILIKE :like)", "c.name, c.id", p, page, size);
                // People with a sign-in, then employees on record without one.
                case "staff" -> db.page("x.*", """
                        FROM (SELECT 'u' || u.id AS id, u.full_name, u.email, u.phone, u.status, u.is_owner AS owner, TRUE AS can_sign_in, u.last_login_at, u.created_at,
                                     (SELECT string_agg(r.name, ', ' ORDER BY r.name) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
                                       WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id) AS roles,
                                     CASE WHEN u.all_branches THEN 'All branches' ELSE (SELECT string_agg(b.name, ', ' ORDER BY b.name) FROM user_branches ub
                                       JOIN branches b ON b.tenant_id = ub.tenant_id AND b.id = ub.branch_id WHERE ub.tenant_id = u.tenant_id AND ub.user_id = u.id) END AS branches,
                                     (SELECT COUNT(*) FROM sales s WHERE s.tenant_id = u.tenant_id AND s.created_by = u.id AND s.status = 'COMPLETED') AS sales_count,
                                     (SELECT COALESCE(SUM(s.total), 0) FROM sales s WHERE s.tenant_id = u.tenant_id AND s.created_by = u.id AND s.status = 'COMPLETED') AS sales_total
                                FROM users u WHERE u.tenant_id = :tenantId
                              UNION ALL
                              SELECT 'e' || e.id, e.full_name, e.email, e.phone, e.status, FALSE, FALSE, NULL, e.created_at, e.job_title, b.name, 0, 0
                                FROM employees e LEFT JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id WHERE e.tenant_id = :tenantId AND e.user_id IS NULL) x
                        WHERE (:q = '' OR x.full_name ILIKE :like OR x.email ILIKE :like OR x.phone ILIKE :like OR x.roles ILIKE :like)""",
                        "x.owner DESC, x.can_sign_in DESC, x.full_name, x.id", p, page, size);
                case "stock" -> db.page("x.*", STOCK, "x.name, x.location", p, page, size);
                case "stock-outs" -> db.page("x.*", STOCK + " AND x.stock_status <> 'OK'", "x.stock_status DESC, x.name, x.location", p, page, size);
                case "warehouses" -> db.page("w.id, w.code, w.name, w.kind, w.status, b.name AS branch_name, "
                                + "(SELECT COUNT(*) FROM stock_balances s WHERE s.tenant_id = w.tenant_id AND s.warehouse_id = w.id AND s.quantity > 0) AS products, "
                                + "(SELECT COALESCE(SUM(s.quantity), 0) FROM stock_balances s WHERE s.tenant_id = w.tenant_id AND s.warehouse_id = w.id) AS units, "
                                + "(SELECT COALESCE(SUM(s.total_value), 0) FROM stock_balances s WHERE s.tenant_id = w.tenant_id AND s.warehouse_id = w.id) AS value",
                        "FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id WHERE w.tenant_id = :tenantId AND (:q = '' OR w.name ILIKE :like OR b.name ILIKE :like)",
                        "w.kind DESC, w.name", p, page, size);
                case "transfers" -> db.page("t.id, t.transfer_no, t.status, f.name AS from_name, d.name AS to_name, t.total_value, t.shortage_value, t.created_at, t.dispatched_at, t.received_at", """
                        FROM stock_transfers t JOIN warehouses f ON f.tenant_id = t.tenant_id AND f.id = t.from_warehouse_id JOIN warehouses d ON d.tenant_id = t.tenant_id AND d.id = t.to_warehouse_id
                        WHERE t.tenant_id = :tenantId AND t.created_at >= :fromTs AND t.created_at < :toTs AND (:q = '' OR t.transfer_no ILIKE :like OR f.name ILIKE :like OR d.name ILIKE :like)""",
                        "t.id DESC", p, page, size);
                case "movements" -> db.page("m.id, m.movement_type, m.movement_date, p.name AS product_name, w.name AS location, m.quantity, m.value, m.balance_quantity, m.source_number, m.notes, "
                                + "u.full_name AS made_by, m.created_at", """
                        FROM stock_movements m JOIN products p ON p.tenant_id = m.tenant_id AND p.id = m.product_id JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id
                        LEFT JOIN users u ON u.tenant_id = m.tenant_id AND u.id = m.created_by
                        WHERE m.tenant_id = :tenantId AND m.movement_date BETWEEN :from AND :to
                          AND (:q = '' OR p.name ILIKE :like OR m.source_number ILIKE :like OR m.movement_type ILIKE :like OR w.name ILIKE :like)""", "m.id DESC", p, page, size);
                case "purchases" -> db.page("o.id, o.order_no, o.order_date, o.status, s.name AS supplier_name, b.name AS branch_name, o.total", """
                        FROM purchase_orders o JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id JOIN branches b ON b.tenant_id = o.tenant_id AND b.id = o.branch_id
                        WHERE o.tenant_id = :tenantId AND o.order_date BETWEEN :from AND :to AND (:q = '' OR o.order_no ILIKE :like OR s.name ILIKE :like)""", "o.id DESC", p, page, size);
                case "payments" -> db.page("y.id, y.payment_no, y.payment_date, y.direction, y.method, y.amount, y.status, COALESCE(c.name, s.name) AS party_name, u.full_name AS made_by", """
                        FROM payments y LEFT JOIN customers c ON c.tenant_id = y.tenant_id AND c.id = y.customer_id LEFT JOIN suppliers s ON s.tenant_id = y.tenant_id AND s.id = y.supplier_id
                        LEFT JOIN users u ON u.tenant_id = y.tenant_id AND u.id = y.created_by
                        WHERE y.tenant_id = :tenantId AND y.payment_date BETWEEN :from AND :to AND (:q = '' OR y.payment_no ILIKE :like OR c.name ILIKE :like OR s.name ILIKE :like)""",
                        "y.id DESC", p, page, size);
                case "expenses" -> db.page("e.id, e.expense_no, e.expense_date, e.description, e.payee, a.name AS account_name, b.name AS branch_name, e.total, e.status", """
                        FROM expenses e JOIN accounts a ON a.tenant_id = e.tenant_id AND a.id = e.expense_account_id JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id
                        WHERE e.tenant_id = :tenantId AND e.expense_date BETWEEN :from AND :to
                          AND (:q = '' OR e.expense_no ILIKE :like OR e.description ILIKE :like OR e.payee ILIKE :like OR a.name ILIKE :like)""", "e.id DESC", p, page, size);
                case "messages" -> db.page("m.id, m.recipient_name, m.phone, m.body, m.provider, m.status, m.error, m.sent_at, m.created_at, c.name AS campaign_name, u.full_name AS sent_by", """
                        FROM whatsapp_messages m LEFT JOIN whatsapp_campaigns c ON c.tenant_id = m.tenant_id AND c.id = m.campaign_id
                        LEFT JOIN users u ON u.tenant_id = m.tenant_id AND u.id = m.created_by
                        WHERE m.tenant_id = :tenantId AND m.created_at >= :fromTs AND m.created_at < :toTs
                          AND (:q = '' OR m.recipient_name ILIKE :like OR m.phone ILIKE :like OR m.body ILIKE :like OR m.status ILIKE :like OR c.name ILIKE :like)""", "m.id DESC", p, page, size);
                // What the business's people did, together with what platform staff did to the business.
                case "audit" -> db.page("x.*", """
                        FROM (SELECT 'b' || a.id AS id, a.created_at, a.actor_name, a.actor_type, a.action, a.entity_type, a.entity_id, a.summary, a.details, a.ip_address,
                                     a.user_agent, b.name AS branch_name
                                FROM audit_logs a LEFT JOIN branches b ON b.tenant_id = a.tenant_id AND b.id = a.branch_id WHERE a.tenant_id = :tenantId
                              UNION ALL
                              SELECT 'p' || l.id, l.created_at, l.actor_name, 'PLATFORM_ADMIN', l.action, l.entity_type, l.entity_id, l.summary, l.details, l.ip_address, NULL, NULL
                                FROM platform_audit_logs l WHERE l.tenant_id = :tenantId) x
                        WHERE x.created_at >= :fromTs AND x.created_at < :toTs
                          AND (:q = '' OR x.summary ILIKE :like OR x.actor_name ILIKE :like OR x.action ILIKE :like OR x.ip_address ILIKE :like)""", "x.created_at DESC, x.id DESC", p, page, size);
                default -> throw ApiException.notFound("Section");
            };
        });
    }

    public Map<String, Object> sale(long tenantId, long saleId) {
        return as(tenantId, () -> map(
                "sale", db.require("Sale", """
                        SELECT s.id, s.invoice_no, s.receipt_no, s.sale_date, s.due_date, s.status, s.subtotal, s.discount_total, s.tax_total, s.total, s.cost_total + """ + SoldCost.LATE_SALE + """
                        AS cost_total,
                               """ + SoldCost.PROFIT + """
                               AS gross_profit, s.paid_at_sale, s.credit_amount, s.notes, s.cancel_reason, s.cancelled_at, s.created_at,
                               c.name AS customer_name, c.phone AS customer_phone, b.name AS branch_name, u.full_name AS sold_by
                          FROM sales s JOIN branches b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id LEFT JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                          LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.created_by WHERE s.tenant_id = :tenantId AND s.id = :s""", map("s", saleId)),
                "lines", db.list("""
                        SELECT l.id, p.name AS product_name, p.sku, un.code AS unit_code, l.quantity, l.unit_price, l.discount_amount, l.gross_amount, """ + SoldCost.LINE + """
                        AS cost_amount
                          FROM sale_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units un ON un.tenant_id = l.tenant_id AND un.id = l.unit_id
                         WHERE l.tenant_id = :tenantId AND l.sale_id = :s ORDER BY l.line_no""", map("s", saleId))));
    }

    // ------------------------------------------------------------------ helpers

    private <T> T as(long tenantId, Supplier<T> work) {
        Row t = jdbc.query("SELECT name FROM tenants WHERE id = :id", Map.of("id", tenantId), SqlRows.MAPPER).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Business"));
        long recent = jdbc.queryForObject("""
                SELECT COUNT(*) FROM platform_audit_logs WHERE tenant_id = :t AND admin_id = :a AND action = 'TENANT_DATA_VIEWED' AND created_at > :since""",
                SqlRows.bind(map("t", tenantId, "a", Principals.require().adminId(), "since", Clock.now().minus(Duration.ofHours(1)))), Long.class);
        if (recent == 0) audit.platform("TENANT_DATA_VIEWED", tenantId, "TENANT", tenantId, "Opened the records of " + t.str("name"), null);
        return TenantContext.callAs(tenantId, work);
    }

    private Row one(String sql, Map<String, ?> p) {
        return db.require("Figures", sql, p);
    }

    /** Dates, and the matching instants in the business's own time zone. Defaults to the last 30 days. */
    private Map<String, Object> period(LocalDate from, LocalDate to) {
        ZoneId zone = ZoneId.of(db.one("SELECT timezone FROM organisations WHERE tenant_id = :tenantId", map()).map(r -> r.str("timezone")).orElse("Africa/Lagos"));
        LocalDate end = to == null ? LocalDate.now(zone) : to;
        LocalDate start = from == null ? end.minusDays(29) : from;
        if (start.isAfter(end)) throw ApiException.rule("DATE_RANGE", "The start date must be on or before the end date.");
        return map("from", start, "to", end, "fromTs", start.atStartOfDay(zone).toInstant(), "toTs", end.plusDays(1).atStartOfDay(zone).toInstant());
    }
}
