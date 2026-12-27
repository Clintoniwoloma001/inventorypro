package com.inventrypro.sales;

/**
 * What goods cost and what they were listed at, for reports. The figures recorded at the sale always win. Where none was
 * recorded because the product had no cost or selling price yet, the product's price today is used, so a price added
 * later also explains the sales made before it. Nothing is written back: sales and the accounts keep what was recorded.
 */
public final class SoldCost {
    private SoldCost() {}

    /** Quantity the customer kept. Needs sale_lines as l. */
    public static final String KEPT = "(l.base_quantity - l.returned_base_quantity)";

    /** Cost of one line (sale_lines l, products p) that comes from a cost price added after the sale; 0 when a cost was recorded. */
    public static final String LATE_LINE = "(CASE WHEN l.cost_amount = 0 THEN ROUND(p.purchase_price * " + KEPT + ", 2) ELSE 0 END)";

    /** Cost of one line, from the sale or added later. */
    public static final String LINE = "(l.cost_amount - l.returned_cost + " + LATE_LINE + ")";

    /** Whether a line's cost is known. A service that keeps no stock has none to know. */
    public static final String KNOWN = "(l.cost_amount > 0 OR p.purchase_price > 0 OR NOT p.is_stocked)";

    /** Selling price one line is compared with: the one at the sale, else the one added later; NULL when there is none. */
    public static final String LISTED = "(COALESCE(NULLIF(l.list_price, 0), NULLIF(p.selling_price, 0)))";

    /** How far below the selling price a line went by agreement. */
    public static final String BARGAINED = "(GREATEST(COALESCE(" + LISTED + ", l.unit_price) - l.unit_price, 0) * l.quantity)";

    /** Costs added later, for a whole sale (sales as s). */
    public static final String LATE_SALE = """
            COALESCE((SELECT SUM(ROUND(px.purchase_price * (lx.base_quantity - lx.returned_base_quantity), 2)) FROM sale_lines lx
               JOIN products px ON px.tenant_id = lx.tenant_id AND px.id = lx.product_id
              WHERE lx.tenant_id = s.tenant_id AND lx.sale_id = s.id AND lx.cost_amount = 0), 0)""";

    /** Gross profit of a whole sale (sales as s). */
    public static final String PROFIT = "(s.net_total - s.cost_total - " + LATE_SALE + ")";
}
