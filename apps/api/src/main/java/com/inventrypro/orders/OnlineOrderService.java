package com.inventrypro.orders;

import com.inventrypro.tax.TaxService;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.documents.LetterheadImages;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.org.Organisation;
import com.inventrypro.sales.SaleService;
import com.inventrypro.security.Principals;
import com.inventrypro.security.Tokens;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import com.inventrypro.whatsapp.PhoneNumbers;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Products sent to customers on WhatsApp and the orders that come back. See V17__online_orders.sql. The methods customers
 * reach (shop, order, view, proof, receipt) run without a signed-in user, so they select only what a customer may see:
 * never cost prices or stock figures.
 */
@Service
@RequiredArgsConstructor
public class OnlineOrderService {
    public static final int MAX_PRODUCTS = 20;
    private static final String PROOF = "PAYMENT_PROOF";

    private final TenantDb db;
    private final OrgSettings settings;
    private final TaxService tax;
    private final Numbers numbers;
    private final StoredFileService files;
    private final SaleService sales;
    private final DocumentService documents;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AppProperties props;

    public record AccountForm(@NotBlank @Size(max = 120) String bankName, @NotBlank @Size(max = 160) String accountName,
                              @NotBlank @Size(max = 40) String accountNumber, @Size(max = 500) String instructions) {}

    public record Item(@NotNull Long productId, @NotNull @DecimalMin("0.0001") @DecimalMax("1000000") BigDecimal quantity) {}

    public record OrderForm(@NotEmpty @Size(max = MAX_PRODUCTS) List<@NotNull @Valid Item> items, @NotBlank @Size(max = 160) String name, @NotBlank @Size(max = 40) String phone,
                            @Size(max = 500) String address, @Size(max = 500) String note) {}

    public record Placed(String token, String orderNo) {}

    // ------------------------------------------------------------------ the account customers pay into

    @Transactional(readOnly = true)
    public Row account() {
        return db.one("SELECT bank_name, account_name, account_number, instructions, updated_at FROM online_store_settings WHERE tenant_id = :tenantId", map()).orElse(new Row());
    }

    /** Only the owner: whoever controls this account number receives the customers' money. */
    @Transactional
    public Row saveAccount(AccountForm f) {
        if (!Principals.require().owner()) throw ApiException.forbidden("OWNER_ONLY", "Only the business owner can change the account customers pay into.");
        Row before = account();
        db.update("""
                INSERT INTO online_store_settings (tenant_id, bank_name, account_name, account_number, instructions, updated_by, created_at, updated_at)
                VALUES (:tenantId, :b, :n, :a, :i, :u, :now, :now)
                ON CONFLICT (tenant_id) DO UPDATE SET bank_name = :b, account_name = :n, account_number = :a, instructions = :i, updated_by = :u, updated_at = :now""",
                map("b", f.bankName().trim(), "n", f.accountName().trim(), "a", f.accountNumber().trim(), "i", blank(f.instructions()) ? null : f.instructions().trim(),
                        "u", Principals.userIdOrNull(), "now", Clock.now()));
        audit.record("PAYMENT_ACCOUNT_SAVED", "ORGANISATION", null, "Set the account customers pay online orders into: " + f.bankName().trim() + " " + f.accountNumber().trim(), null,
                map("before", before.str("accountNumber"), "after", f.accountNumber().trim()));
        return account();
    }

    // ------------------------------------------------------------------ links in messages

    /** Makes a link to these products in one shop and returns the lines to add under a WhatsApp message. */
    @Transactional
    public String messageLines(List<Long> productIds, Long warehouseId) {
        List<Long> ids = productIds.stream().distinct().toList();
        if (ids.size() > MAX_PRODUCTS) throw ApiException.badRequest("TOO_MANY_PRODUCTS", "Add at most " + MAX_PRODUCTS + " products to a message.");
        if (warehouseId == null) throw ApiException.badRequest("SHOP_REQUIRED", "Choose the shop that sells these products.");
        settings.shop(warehouseId);
        if (account().get("accountNumber") == null) {
            throw ApiException.rule("PAYMENT_ACCOUNT_MISSING", "The business owner must first set the account customers pay into, under Settings, Online orders.");
        }
        Map<Long, Row> found = products(ids, warehouseId);
        for (Long id : ids) {
            Row p = found.get(id);
            if (p == null) throw ApiException.rule("PRODUCT_NOT_SOLD_ONLINE", "One of these products has no selling price, is not active, or is sold by serial or batch number, so it cannot be ordered online.");
            if (!p.bool("inStock")) throw ApiException.rule("OUT_OF_STOCK", p.str("name") + " is out of stock in this shop.");
        }
        String token = Tokens.random();
        long link = db.insertDoc("product_links", map("token", token, "warehouse_id", warehouseId));
        int n = 1;
        for (Long id : ids) db.insert("product_link_items", map("link_id", link, "product_id", id, "line_no", n++));
        String base = props.webUrl().replaceAll("/+$", "") + "/shop/" + token;
        StringBuilder out = new StringBuilder(ids.size() == 1 ? "Tap to see it and order:" : "Tap a product to see it and order:");
        for (Long id : ids) out.append("\n\n*").append(found.get(id).str("name")).append("* ").append(naira(found.get(id).dec("price"))).append('\n').append(base).append('/').append(id);
        if (ids.size() > 1) out.append("\n\nSee everything: ").append(base);
        return out.toString();
    }

    /** Products as a customer sees them: price including VAT, and whether there is any left. Those with no price yet are not offered. */
    private Map<Long, Row> products(List<Long> ids, long warehouseId) {
        Organisation org = settings.current();
        Map<Long, Row> out = new LinkedHashMap<>();
        for (Row p : db.list("""
                SELECT p.id, p.name, p.description, p.brand, p.selling_price, p.tax_code_id, p.is_stocked, u.code AS unit_code, u.allows_fraction, c.name AS category_name,
                       COALESCE(b.quantity - b.reserved_quantity, 0) AS available
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.id IN (:ids) AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.selling_price > 0 AND NOT p.track_serial AND NOT p.track_batch""",
                map("ids", ids.isEmpty() ? List.of(0L) : ids, "w", warehouseId))) {
            p.put("price", gross(org, p, BigDecimal.ONE));
            p.put("inStock", !p.bool("isStocked") || p.dec("available").signum() > 0);
            out.put(p.lng("id"), p);
        }
        return out;
    }

    private BigDecimal gross(Organisation org, Row p, BigDecimal quantity) {
        TaxService.Rule rule = tax.outputRule(org, p.lng("taxCodeId"), settings.today());
        return TaxService.compute(Money.times(p.dec("sellingPrice"), quantity), rule.rate(), org.isPricesIncludeTax()).gross();
    }

    // ------------------------------------------------------------------ what customers see and do

    @Transactional(readOnly = true)
    public Map<String, Object> shop(String token) {
        Row link = link(token);
        Map<Long, Row> found = products(linked(link.lng("id")), link.lng("warehouseId"));
        List<Row> items = linked(link.lng("id")).stream().map(found::get).filter(java.util.Objects::nonNull)
                .map(p -> new Row().with("id", p.lng("id")).with("name", p.str("name")).with("description", p.str("description")).with("brand", p.str("brand"))
                        .with("categoryName", p.str("categoryName")).with("unitCode", p.str("unitCode")).with("allowsFraction", p.bool("allowsFraction"))
                        .with("price", p.dec("price")).with("inStock", p.bool("inStock"))).toList();
        return map("business", business(link.lng("branchId")), "products", items);
    }

    @Transactional
    public Placed place(String token, OrderForm f) {
        Row link = link(token);
        Organisation org = settings.current();
        Row account = account();
        if (account.get("accountNumber") == null || !link.bool("open")) throw ApiException.rule("NOT_TAKING_ORDERS", "This shop is not taking online orders now. Please contact them.");
        String phone = PhoneNumbers.normalise(f.phone(), countryCode());
        if (phone == null) throw ApiException.badRequest("PHONE", "Enter a phone number the shop can reach you on.");
        List<Long> allowed = linked(link.lng("id"));
        Map<Long, BigDecimal> wanted = new LinkedHashMap<>();
        for (Item i : f.items()) wanted.merge(i.productId(), Money.qty(i.quantity()), BigDecimal::add);
        Map<Long, Row> found = products(allowed, link.lng("warehouseId"));
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal total = Money.ZERO;
        for (var w : wanted.entrySet()) {
            Row p = found.get(w.getKey());
            if (p == null) throw ApiException.rule("NOT_AVAILABLE", "One of these products is no longer on sale. Reload the page to see what is.");
            BigDecimal qty = w.getValue();
            if (!p.bool("allowsFraction") && !Money.whole(qty)) throw ApiException.rule("WHOLE_UNITS", p.str("name") + " is sold in whole units.");
            if (p.bool("isStocked") && p.dec("available").compareTo(qty) < 0) {
                throw ApiException.rule("NOT_ENOUGH", p.dec("available").signum() <= 0 ? p.str("name") + " is out of stock."
                        : "Only " + p.dec("available").stripTrailingZeros().toPlainString() + " of " + p.str("name") + " left.", map("productId", p.lng("id")));
            }
            BigDecimal amount = gross(org, p, qty);
            total = total.add(amount);
            lines.add(map("line_no", lines.size() + 1, "product_id", p.lng("id"), "name", p.str("name"), "unit_code", p.str("unitCode"), "quantity", qty,
                    "list_price", p.dec("sellingPrice"), "unit_price", p.dec("price"), "amount", amount));
        }
        if (total.signum() <= 0) throw ApiException.rule("NO_PRICE", "These products have no price yet. Please contact the shop.");
        String orderToken = Tokens.random(), no = numbers.next(DocType.ONLINE_ORDER);
        long id = db.insertDoc("online_orders", map("order_no", no, "token", orderToken, "link_id", link.lng("id"), "branch_id", link.lng("branchId"), "warehouse_id", link.lng("warehouseId"),
                "customer_name", f.name().trim(), "customer_phone", phone, "delivery_address", blank(f.address()) ? null : f.address().trim(), "note", blank(f.note()) ? null : f.note().trim(),
                "status", "AWAITING_PAYMENT", "total", total, "currency", org.getCurrency(), "bank_name", account.str("bankName"), "account_name", account.str("accountName"),
                "account_number", account.str("accountNumber"), "pay_instructions", account.str("instructions")));
        for (Map<String, Object> l : lines) {
            l.put("order_id", id);
            db.insert("online_order_lines", l);
        }
        audit.record("ONLINE_ORDER_PLACED", "ONLINE_ORDER", id, f.name().trim() + " (+" + phone + ") placed order " + no + " for " + naira(total), link.lng("branchId"), null);
        return new Placed(orderToken, no);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> customerView(String token) {
        Row o = byToken(token, false);
        boolean unpaid = "AWAITING_PAYMENT".equals(o.str("status"));
        Row shown = new Row().with("orderNo", o.str("orderNo")).with("status", o.str("status")).with("statusReason", o.str("statusReason")).with("total", o.dec("total"))
                .with("customerName", o.str("customerName")).with("customerPhone", o.str("customerPhone")).with("deliveryAddress", o.str("deliveryAddress")).with("note", o.str("note"))
                .with("createdAt", o.get("createdAt")).with("proofAt", o.get("proofAt"));
        return map("business", business(o.lng("branchId")), "order", shown, "lines", lines(o.lng("id")),
                "account", unpaid ? new Row().with("bankName", o.str("bankName")).with("accountName", o.str("accountName")).with("accountNumber", o.str("accountNumber"))
                        .with("instructions", o.str("payInstructions")) : null,
                "letterhead", !unpaid && documents.receiptLetterhead() != null);
    }

    /** The customer's picture of the payment. The business is told now, with both receipts one tap away. */
    @Transactional
    public Map<String, Object> proof(String token, String fileName, byte[] bytes) {
        Row o = byToken(token, true);
        if (!"AWAITING_PAYMENT".equals(o.str("status"))) throw ApiException.rule("ALREADY_SENT", "The shop already has your payment receipt for this order.");
        LetterheadImages.Prepared image = LetterheadImages.screenshot(bytes);
        long file = files.save(PROOF, fileName, image.contentType(), image.extension(), image.bytes()).id();
        db.update("UPDATE online_orders SET status = 'PAYMENT_SENT', status_reason = NULL, proof_file_id = :f, proof_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("f", file, "now", Clock.now(), "id", o.lng("id")));
        String items = lines(o.lng("id")).stream().map(l -> l.dec("quantity").stripTrailingZeros().toPlainString() + " × " + l.str("name")).collect(Collectors.joining(", "));
        String phone = "+" + o.str("customerPhone");
        notifications.send(NotificationEvent.ONLINE_ORDER, "SUCCESS", "New order " + o.str("orderNo") + ": " + naira(o.dec("total")),
                clip(o.str("customerName") + " (" + phone + ") ordered " + items + " and uploaded a payment receipt. Check that the money has arrived, confirm the order, then call "
                        + phone + " to arrange delivery" + (o.str("deliveryAddress") == null ? "." : " to " + o.str("deliveryAddress") + "."), 1000),
                "/app/orders?id=" + o.lng("id"), null, o.lng("branchId"));
        audit.record("ONLINE_ORDER_PROOF", "ONLINE_ORDER", o.lng("id"), o.str("customerName") + " (" + phone + ") uploaded a payment receipt for order " + o.str("orderNo"), o.lng("branchId"), null);
        return customerView(token);
    }

    @Transactional(readOnly = true)
    public DocumentService.Pdf customerReceipt(String token) {
        return receipt(byToken(token, false));
    }

    @Transactional(readOnly = true)
    public byte[] customerLetterhead(String token) {
        Row o = byToken(token, false);
        byte[] image = "AWAITING_PAYMENT".equals(o.str("status")) ? null : documents.receiptLetterhead();
        if (image == null) throw ApiException.notFound("Letterhead");
        return image;
    }

    // ------------------------------------------------------------------ the business

    @Transactional(readOnly = true)
    public PageResult list(String status, String q, int page, int size) {
        return db.page("o.id, o.order_no, o.customer_name, o.customer_phone, o.status, o.total, o.created_at, o.proof_at, w.name AS shop_name, "
                        + "(SELECT COUNT(*) FROM online_order_lines l WHERE l.tenant_id = o.tenant_id AND l.order_id = o.id) AS items",
                "FROM online_orders o JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id WHERE o.tenant_id = :tenantId AND (:s = '' OR o.status = :s)"
                        + " AND (:q = '' OR o.order_no ILIKE :like OR o.customer_name ILIKE :like OR o.customer_phone LIKE :like)" + BranchScope.clause("o.branch_id"),
                "o.id DESC", BranchScope.params(map("s", status, "q", q.trim(), "like", "%" + q.trim() + "%")), page, size);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row o = require(id, false);
        o.remove("token");
        return o.with("lines", lines(id));
    }

    @Transactional(readOnly = true)
    public byte[] proofImage(long id) {
        Row o = require(id, false);
        if (o.get("proofFileId") == null) throw ApiException.notFound("Payment receipt");
        return files.read(o.lng("proofFileId"), PROOF);
    }

    @Transactional(readOnly = true)
    public DocumentService.Pdf receiptFor(long id) {
        return receipt(require(id, false));
    }

    /** The money has arrived: records the sale, which takes the goods out of stock and posts to the books. */
    @Transactional
    public Row confirm(long id) {
        Row o = require(id, true);
        expect(o, "PAYMENT_SENT");
        Map<Long, Row> now = new HashMap<>();
        List<Row> lines = lines(id);
        db.list("SELECT id, selling_price FROM products WHERE tenant_id = :tenantId AND id IN (:ids)", map("ids", lines.stream().map(l -> l.lng("productId")).toList()))
                .forEach(p -> now.put(p.lng("id"), p));
        // The customer pays the price they were shown, even if it has changed since.
        List<SaleService.Line> items = lines.stream().map(l -> new SaleService.Line(l.lng("productId"), l.dec("quantity"),
                now.get(l.lng("productId")).dec("sellingPrice").compareTo(l.dec("listPrice")) == 0 ? null : l.dec("listPrice"), null, null)).toList();
        DocRef sale = sales.create(new SaleService.SaleRequest(o.lng("warehouseId"), customer(o.str("customerPhone")), null, null, "POS", items,
                List.of(new SaleService.Tender("BANK_TRANSFER", o.dec("total"), null, o.str("orderNo"))), null,
                "Online order " + o.str("orderNo") + " from " + o.str("customerName") + ", +" + o.str("customerPhone")));
        db.update("UPDATE online_orders SET status = 'CONFIRMED', status_reason = NULL, sale_id = :s, confirmed_by = :u, confirmed_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", sale.id(), "u", Principals.userIdOrNull(), "now", Clock.now(), "id", id));
        audit.record("ONLINE_ORDER_CONFIRMED", "ONLINE_ORDER", id, "Confirmed payment for order " + o.str("orderNo") + ", sale " + sale.number(), o.lng("branchId"), null);
        return get(id);
    }

    /** The money has not arrived, or the picture is wrong: the customer's page asks for the payment again. */
    @Transactional
    public Row rejectPayment(long id, String reason) {
        Row o = require(id, true);
        expect(o, "PAYMENT_SENT");
        return move(o, "AWAITING_PAYMENT", reason, "ONLINE_ORDER_PAYMENT_REJECTED", "Asked for payment again on order " + o.str("orderNo") + ": " + reason);
    }

    @Transactional
    public Row cancel(long id, String reason) {
        Row o = require(id, true);
        if (!List.of("AWAITING_PAYMENT", "PAYMENT_SENT").contains(o.str("status"))) {
            throw ApiException.rule("ORDER_STATUS", "This order is already a sale. Cancel or refund the sale instead.");
        }
        return move(o, "CANCELLED", reason, "ONLINE_ORDER_CANCELLED", "Cancelled order " + o.str("orderNo") + ": " + reason);
    }

    @Transactional
    public Row delivered(long id) {
        Row o = require(id, true);
        expect(o, "CONFIRMED");
        db.update("UPDATE online_orders SET delivered_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        return move(o, "DELIVERED", null, "ONLINE_ORDER_DELIVERED", "Order " + o.str("orderNo") + " delivered");
    }

    // ------------------------------------------------------------------ helpers

    private Row move(Row o, String status, String reason, String action, String summary) {
        db.update("UPDATE online_orders SET status = :s, status_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", status, "r", reason, "now", Clock.now(), "id", o.lng("id")));
        audit.record(action, "ONLINE_ORDER", o.lng("id"), summary, o.lng("branchId"), null);
        return get(o.lng("id"));
    }

    private static void expect(Row o, String status) {
        if (!status.equals(o.str("status"))) throw ApiException.rule("ORDER_STATUS", "This order has moved on since you opened it. Reload to see where it is.");
    }

    private Row require(long id, boolean lock) {
        Row o = db.require("Order", """
                SELECT o.id, o.order_no, o.token, o.branch_id, o.warehouse_id, w.name AS shop_name, o.customer_name, o.customer_phone, o.delivery_address, o.note, o.status, o.status_reason,
                       o.total, o.bank_name, o.account_name, o.account_number, o.pay_instructions, o.proof_file_id, o.proof_at, o.sale_id, s.invoice_no, u.full_name AS confirmed_by_name,
                       o.confirmed_at, o.delivered_at, o.created_at
                  FROM online_orders o JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id
                  LEFT JOIN sales s ON s.tenant_id = o.tenant_id AND s.id = o.sale_id LEFT JOIN users u ON u.tenant_id = o.tenant_id AND u.id = o.confirmed_by
                 WHERE o.tenant_id = :tenantId AND o.id = :id""" + (lock ? " FOR UPDATE OF o" : ""), map("id", id));
        Principals.requireBranch(o.lng("branchId"));
        return o;
    }

    private Row byToken(String token, boolean lock) {
        return require(db.require("Order", "SELECT id FROM online_orders WHERE tenant_id = :tenantId AND token = :t", map("t", token)).lng("id"), lock);
    }

    private Row link(String token) {
        return db.require("Page", """
                SELECT l.id, l.warehouse_id, w.branch_id, w.kind = 'SHOP' AND w.status = 'ACTIVE' AND b.status = 'ACTIVE' AS open
                  FROM product_links l JOIN warehouses w ON w.tenant_id = l.tenant_id AND w.id = l.warehouse_id JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE l.tenant_id = :tenantId AND l.token = :t""", map("t", token));
    }

    private List<Long> linked(long linkId) {
        return db.list("SELECT product_id FROM product_link_items WHERE tenant_id = :tenantId AND link_id = :l ORDER BY line_no", map("l", linkId)).stream().map(r -> r.lng("productId")).toList();
    }

    private List<Row> lines(long orderId) {
        return db.list("SELECT product_id, name, unit_code, quantity, list_price, unit_price, amount FROM online_order_lines WHERE tenant_id = :tenantId AND order_id = :o ORDER BY line_no", map("o", orderId));
    }

    private Row business(long branchId) {
        return db.require("Business profile", """
                SELECT o.name, o.phone, o.address_line, o.city, o.state, o.currency, b.name AS branch_name FROM organisations o JOIN branches b ON b.tenant_id = o.tenant_id AND b.id = :b
                 WHERE o.tenant_id = :tenantId""", map("b", branchId));
    }

    private DocumentService.Pdf receipt(Row o) {
        if ("AWAITING_PAYMENT".equals(o.str("status"))) throw ApiException.rule("NOT_PAID", "The receipt is ready once a payment receipt has been uploaded.");
        return documents.orderReceipt(o.with("lines", lines(o.lng("id"))));
    }

    /** The customer on record with this number. Wholesale customers are left off: their price list differs from what was charged. */
    private Long customer(String phone) {
        String cc = countryCode();
        return db.list("""
                SELECT c.id, c.phone FROM customers c LEFT JOIN customer_categories g ON g.tenant_id = c.tenant_id AND g.id = c.category_id
                 WHERE c.tenant_id = :tenantId AND c.status = 'ACTIVE' AND right(regexp_replace(c.phone, '[^0-9]', '', 'g'), 7) = :tail AND COALESCE(g.price_tier, '') <> 'WHOLESALE'
                 ORDER BY c.id""", map("tail", phone.substring(phone.length() - 7))).stream()
                .filter(c -> phone.equals(PhoneNumbers.normalise(c.str("phone"), cc))).findFirst().map(c -> c.lng("id")).orElse(null);
    }

    private String countryCode() {
        return db.one("SELECT default_country_code FROM whatsapp_settings WHERE tenant_id = :tenantId", map()).map(r -> r.str("defaultCountryCode")).orElse("234");
    }

    private String naira(BigDecimal v) {
        String c = settings.current().getCurrency();
        return (c == null || "NGN".equals(c) ? "₦" : c + " ") + String.format(Locale.ROOT, "%,.2f", v);
    }

    private static String clip(String s, int max) {
        return s.length() > max ? s.substring(0, max - 3) + "..." : s;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
