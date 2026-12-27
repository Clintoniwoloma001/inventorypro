package com.inventrypro.reports;

import com.inventrypro.common.Row;
import com.inventrypro.sales.SoldCost;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * What goods sold for, against what they cost and their selling price. For readers allowed to see costs. Profit is before
 * VAT, as everywhere else; the comparison with the selling price uses the price the customer agreed, after discounts.
 */
@Component
@RequiredArgsConstructor
class PricingReport {
    private final TenantDb db;

    /** One row per line sold, with its cost and selling price as known today. */
    private static final String LINES = " FROM (SELECT l.product_id, l.sale_id, s.invoice_no, s.sale_date, s.created_by, p.name, p.sku, p.category_id, p.base_unit_id, p.selling_price, p.purchase_price, "
            + SoldCost.KEPT + " AS qty, l.net_amount - l.returned_net AS net, " + SoldCost.KNOWN + " AS known, "
            + "CASE WHEN " + SoldCost.KNOWN + " THEN " + SoldCost.LINE + " END AS cost, " + SoldCost.LATE_LINE + " AS late, "
            + "ROUND((l.unit_price * l.quantity - l.discount_amount) * " + SoldCost.KEPT + " / l.base_quantity, 2) AS sold, "
            + "ROUND(" + SoldCost.LISTED + " * " + SoldCost.KEPT + ", 2) AS listed, l.unit_price "
            + "FROM sale_lines l JOIN sales s ON s.tenant_id = l.tenant_id AND s.id = l.sale_id JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id "
            + "WHERE l.tenant_id = :tenantId AND s.status = 'COMPLETED' AND s.sale_date BETWEEN :from AND :to AND " + SoldCost.KEPT + " > 0";

    private static final String FIGURES = """
            COALESCE(SUM(x.net) FILTER (WHERE x.known), 0) AS net_sales, COALESCE(SUM(x.cost), 0) AS cost, COALESCE(SUM(x.net - x.cost), 0) AS profit,
             COALESCE(SUM(x.cost - x.net) FILTER (WHERE x.net < x.cost), 0) AS loss, COALESCE(SUM(x.cost) FILTER (WHERE x.net < x.cost), 0) AS loss_cost,
             COUNT(*) FILTER (WHERE x.net < x.cost) AS loss_lines, COUNT(*) AS lines,
             COALESCE(SUM(x.listed - x.sold) FILTER (WHERE x.sold < x.listed), 0) AS below_list, COUNT(*) FILTER (WHERE x.sold < x.listed) AS below_list_lines,
             COALESCE(SUM(x.sold - x.listed) FILTER (WHERE x.sold > x.listed), 0) AS above_list, COUNT(*) FILTER (WHERE x.sold > x.listed) AS above_list_lines,
             COUNT(*) FILTER (WHERE NOT x.known) AS no_cost_lines, COALESCE(SUM(x.net) FILTER (WHERE NOT x.known), 0) AS no_cost_sales,
             COUNT(*) FILTER (WHERE x.listed IS NULL) AS no_list_lines, COALESCE(SUM(x.late), 0) AS late_cost""";

    Map<String, Object> compare(Map<String, Object> p, String scope) {
        String from = LINES + scope + ") x";
        Row totals = db.require("Prices", "SELECT " + FIGURES + from, p);
        return map("totals", totals,
                "products", db.list("SELECT x.product_id AS id, x.name, x.sku, u.code AS unit_code, c.name AS category, x.selling_price, x.purchase_price, SUM(x.qty) AS quantity, "
                        + "ROUND(SUM(x.sold) / SUM(x.qty), 2) AS average_price, MIN(x.unit_price) AS lowest_price, MAX(x.unit_price) AS highest_price, "
                        + "ROUND(SUM(x.cost) / NULLIF(SUM(x.qty) FILTER (WHERE x.known), 0), 2) AS average_cost, " + FIGURES + from
                        + " JOIN units u ON u.tenant_id = :tenantId AND u.id = x.base_unit_id LEFT JOIN product_categories c ON c.tenant_id = :tenantId AND c.id = x.category_id"
                        + " GROUP BY x.product_id, x.name, x.sku, u.code, c.name, x.selling_price, x.purchase_price ORDER BY loss DESC, below_list DESC, net_sales DESC, x.name LIMIT 500", p),
                "categories", db.list("SELECT COALESCE(c.name, 'No category') AS name, " + FIGURES + from
                        + " LEFT JOIN product_categories c ON c.tenant_id = :tenantId AND c.id = x.category_id GROUP BY c.name ORDER BY profit DESC LIMIT 50", p),
                "staff", db.list("SELECT x.created_by AS user_id, COALESCE(u.full_name, 'System') AS full_name, " + FIGURES + from
                        + " LEFT JOIN users u ON u.tenant_id = :tenantId AND u.id = x.created_by GROUP BY x.created_by, u.full_name ORDER BY loss DESC, below_list DESC, u.full_name LIMIT 100", p),
                "losses", db.list("SELECT x.sale_id, x.invoice_no, x.sale_date, x.name, x.qty AS quantity, uc.code AS unit_code, x.net, x.cost, x.cost - x.net AS loss, x.late > 0 AS cost_added_later, "
                        + "u.full_name AS sold_by" + from + " JOIN units uc ON uc.tenant_id = :tenantId AND uc.id = x.base_unit_id LEFT JOIN users u ON u.tenant_id = :tenantId AND u.id = x.created_by"
                        + " WHERE x.net < x.cost ORDER BY loss DESC, x.sale_id DESC LIMIT 100", p));
    }
}
