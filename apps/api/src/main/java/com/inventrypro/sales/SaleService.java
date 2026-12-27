package com.inventrypro.sales;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.OpenItems;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.banking.MoneyAccountService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.StockLedger;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.org.Organisation;
import com.inventrypro.security.Principals;
import com.inventrypro.tax.TaxService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Sales at the counter (POS) and invoices to customers. A sale issues stock at average cost, posts revenue, VAT and cost
 * of sales in one balanced journal, records each tender, and leaves any unpaid part on the customer's account.
 */
@Service
@RequiredArgsConstructor
public class SaleService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final StockLedger ledger;
    private final PostingService posting;
    private final TaxService tax;
    private final OpenItems openItems;
    private final Numbers numbers;
    private final MoneyAccountService moneyAccounts;
    private final NotificationService notifications;
    private final AuditService audit;
    private final TillService tills;
    private final com.inventrypro.audit.LossPrevention flags;

    /** unitPrice: what it was sold for, when not the listed price. unitCost: used only when the product has no cost on record. */
    public record Line(@NotNull Long productId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity,
                       @DecimalMin("0") BigDecimal unitPrice, @DecimalMin("0") BigDecimal discount, @DecimalMin("0") BigDecimal unitCost) {}

    public record Tender(@NotNull @Pattern(regexp = "CASH|BANK_TRANSFER|CARD|CHEQUE") String method,
                         @NotNull @DecimalMin("0.01") BigDecimal amount, Long moneyAccountId, @Size(max = 100) String reference) {}

    public record SaleRequest(@NotNull Long warehouseId, Long customerId, LocalDate date, LocalDate dueDate,
                              @Pattern(regexp = "POS|INVOICE") String channel,
                              @NotEmpty @Size(max = 300) List<@Valid Line> lines, @Size(max = 10) List<@Valid Tender> payments,
                              @DecimalMin("0") BigDecimal amountTendered, @Size(max = 1000) String notes) {}

    public record CancelRequest(@NotBlank @Size(max = 500) String reason) {}

    private static String naira(BigDecimal v) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.UK);
        f.setMinimumFractionDigits(2);
        f.setMaximumFractionDigits(2);
        return "₦" + f.format(v);
    }

    @Transactional
    public DocRef create(SaleRequest r) {
        Organisation org = settings.current();
        LocalDate date = settings.postingDate(r.date());
        if (date.isBefore(settings.today())) Principals.requirePermission("sales.backdate", "Your role cannot record sales with an earlier date.");
        Row wh = settings.shop(r.warehouseId());
        long branch = wh.lng("branchId");
        String channel = r.channel() == null ? "POS" : r.channel();

        Row customer = null;
        boolean wholesale = false;
        if (r.customerId() != null) {
            customer = openItems.lockParty(OpenItems.Party.CUSTOMER, r.customerId());
            if (!"ACTIVE".equals(customer.str("status"))) throw ApiException.rule("CUSTOMER_INACTIVE", customer.str("name") + " is not active.");
            wholesale = customer.lng("categoryId") != null && db.count("SELECT COUNT(*) FROM customer_categories WHERE tenant_id = :tenantId AND id = :id AND price_tier = 'WHOLESALE'",
                    map("id", customer.lng("categoryId"))) > 0;
        }
        if ("INVOICE".equals(channel) && customer == null) throw ApiException.rule("CUSTOMER_REQUIRED", "Choose the customer to invoice.");

        List<Long> ids = r.lines().stream().map(Line::productId).distinct().toList();
        Map<Long, Row> products = db.list("""
                SELECT p.id, p.name, p.sku, p.base_unit_id, p.selling_price, p.purchase_price, p.wholesale_price, p.min_price, p.tax_code_id, p.is_stocked, p.status, p.track_serial, p.track_batch,
                       u.code AS unit_code, u.allows_fraction
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE p.tenant_id = :tenantId AND p.id IN (:ids) AND p.deleted_at IS NULL""", map("ids", ids))
                .stream().collect(Collectors.toMap(x -> x.lng("id"), Function.identity()));
        for (Long id : ids) {
            Row p = products.get(id);
            if (p == null) throw ApiException.notFound("Product");
            if (!"ACTIVE".equals(p.str("status"))) throw ApiException.rule("PRODUCT_INACTIVE", p.str("name") + " is not active, so it cannot be sold.");
            if (p.bool("trackSerial") || p.bool("trackBatch")) throw ApiException.rule("TRACKED_PRODUCT", p.str("name") + " needs serial or batch numbers, which this screen does not take.");
        }
        // Stock rows first, in a fixed order, then document numbers.
        ledger.lock(ids.stream().filter(id -> products.get(id).bool("isStocked")).map(id -> new StockLedger.Key(id, r.warehouseId())).toList());

        boolean inclusive = org.isPricesIncludeTax();
        // What the owner is told about afterwards: price cuts, discounts over the limit, sales below cost, earlier dates.
        List<String> concerns = new ArrayList<>();
        boolean belowCost = false;
        if (date.isBefore(settings.today())) concerns.add("dated " + date + " instead of today");
        BigDecimal maxDiscount = org.getMaxDiscountPercent() == null ? BigDecimal.ZERO : org.getMaxDiscountPercent();
        record Priced(Line in, Row product, BigDecimal qty, BigDecimal listPrice, BigDecimal price, BigDecimal amount, BigDecimal discount, BigDecimal discountNet,
                      TaxService.Rule rule, TaxService.Amounts a) {}
        List<Priced> priced = new ArrayList<>();
        BigDecimal subtotal = Money.ZERO, discountTotal = Money.ZERO, discountNet = Money.ZERO, netTotal = Money.ZERO, taxTotal = Money.ZERO, total = Money.ZERO;
        for (Line l : r.lines()) {
            Row p = products.get(l.productId());
            BigDecimal qty = Money.qty(l.quantity());
            if (!p.bool("allowsFraction") && !Money.whole(qty)) {
                throw ApiException.rule("WHOLE_UNITS", p.str("name") + " is sold in whole " + p.str("unitCode") + "; enter a whole number.");
            }
            BigDecimal listPrice = wholesale && p.get("wholesalePrice") != null && p.dec("wholesalePrice").signum() > 0 ? p.dec("wholesalePrice") : p.dec("sellingPrice");
            BigDecimal price = l.unitPrice() == null ? listPrice : Money.of(l.unitPrice());
            // No price on record yet: whoever sells it says what it was sold for.
            boolean unpriced = listPrice.signum() == 0;
            if (unpriced && price.signum() <= 0) {
                throw ApiException.rule("PRICE_REQUIRED", p.str("name") + " has no selling price yet. Enter the price it was sold for.", map("productId", p.lng("id")));
            }
            if (price.compareTo(listPrice) != 0) {
                // Bargaining: the price agreed with the customer, down to the product's lowest price. Lower needs a manager.
                boolean override = Principals.can("sales.price_override");
                if (!unpriced && !override && !Principals.can("sales.negotiate")) {
                    throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot change the price of " + p.str("name") + ".");
                }
                BigDecimal floor = p.get("minPrice") == null ? null : p.dec("minPrice");
                if (floor != null && price.compareTo(floor) < 0) {
                    if (!override) {
                        throw ApiException.rule("BELOW_LOWEST_PRICE", "The lowest price for " + p.str("name") + " is " + naira(floor)
                                + ". A manager must approve a lower price.", map("productId", p.lng("id"), "lowestPrice", floor));
                    }
                    concerns.add(p.str("name") + " sold at " + naira(price) + ", below its lowest price of " + naira(floor) + (unpriced ? "" : " (list price " + naira(listPrice) + ")"));
                }
            }
            BigDecimal amount = Money.times(price, qty);
            BigDecimal discount = Money.of(l.discount());
            if (discount.compareTo(amount) > 0) throw ApiException.rule("DISCOUNT_TOO_HIGH", "The discount on " + p.str("name") + " is more than the line amount.");
            if (discount.signum() > 0 && amount.signum() > 0
                    && discount.multiply(new BigDecimal("100")).divide(amount, 2, RoundingMode.HALF_UP).compareTo(maxDiscount) > 0) {
                Principals.requirePermission("sales.discount_override", "Discounts above " + maxDiscount.stripTrailingZeros().toPlainString() + "% need a manager.");
                concerns.add(naira(discount) + " discount on " + p.str("name") + " (over the " + maxDiscount.stripTrailingZeros().toPlainString() + "% limit)");
            }
            TaxService.Rule rule = tax.outputRule(org, p.lng("taxCodeId"), date);
            TaxService.Amounts a = TaxService.compute(amount.subtract(discount), rule.rate(), inclusive);
            BigDecimal dNet = inclusive ? Money.netOfInclusive(discount, rule.rate()) : discount;
            priced.add(new Priced(l, p, qty, listPrice, price, amount, discount, dNet, rule, a));
            subtotal = subtotal.add(amount);
            discountTotal = discountTotal.add(discount);
            discountNet = discountNet.add(dNet);
            netTotal = netTotal.add(a.net());
            taxTotal = taxTotal.add(a.tax());
            total = total.add(a.gross());
        }

        // Tenders: cash may be over-tendered (change is given); other methods must not exceed what is due.
        List<Tender> tenders = r.payments() == null ? List.of() : r.payments();
        BigDecimal paid = tenders.stream().map(t -> Money.of(t.amount())).reduce(Money.ZERO, BigDecimal::add);
        if (paid.compareTo(total) > 0) throw ApiException.rule("OVERPAID", "Payments (" + naira(paid) + ") are more than the total (" + naira(total) + "). Enter the change as cash tendered instead.");
        BigDecimal cash = tenders.stream().filter(t -> "CASH".equals(t.method())).map(t -> Money.of(t.amount())).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal tendered = r.amountTendered() == null ? cash : Money.of(r.amountTendered());
        if (tendered.compareTo(cash) < 0) throw ApiException.rule("TENDER_SHORT", "Cash tendered is less than the cash payment.");
        BigDecimal change = tendered.subtract(cash);
        BigDecimal credit = total.subtract(paid);
        LocalDate due = null;
        if (credit.signum() > 0) {
            if (customer == null) throw ApiException.rule("CUSTOMER_REQUIRED", "Choose a customer to leave " + naira(credit) + " unpaid on their account, or take full payment.");
            Principals.requirePermission("sales.credit", "Your role cannot sell on credit. Take full payment.");
            BigDecimal limit = customer.dec("creditLimit");
            BigDecimal owed = openItems.balance(OpenItems.Party.CUSTOMER, customer.lng("id"));
            if (limit.signum() > 0 && owed.add(credit).compareTo(limit) > 0) {
                throw ApiException.rule("CREDIT_LIMIT", customer.str("name") + " already owes " + naira(owed) + ". Adding " + naira(credit)
                        + " would pass the credit limit of " + naira(limit) + ".", map("owed", owed, "limit", limit));
            }
            int terms = customer.integer("paymentTermsDays") > 0 ? customer.integer("paymentTermsDays") : org.getDefaultCreditDays();
            due = r.dueDate() != null ? r.dueDate() : date.plusDays(terms);
            if (due.isBefore(date)) throw ApiException.rule("DUE_DATE", "The due date cannot be before the invoice date.");
        }
        List<Row> accounts = new ArrayList<>();
        for (Tender t : tenders) accounts.add(moneyAccounts.resolve(t.moneyAccountId(), t.method(), branch));

        String invoiceNo = numbers.next(DocType.INVOICE);
        String receiptNo = paid.signum() > 0 ? numbers.next(DocType.RECEIPT) : null;
        Long customerId = customer == null ? null : customer.lng("id");
        long saleId = db.insertDoc("sales", map("invoice_no", invoiceNo, "receipt_no", receiptNo, "channel", channel, "branch_id", branch,
                "warehouse_id", r.warehouseId(), "customer_id", customerId, "sale_date", date, "due_date", due, "status", "COMPLETED",
                "subtotal", subtotal, "discount_total", discountTotal, "net_total", netTotal, "tax_total", taxTotal, "total", total,
                "paid_at_sale", paid, "credit_amount", credit, "amount_tendered", tendered.add(paid.subtract(cash)), "change_given", change,
                "cost_total", 0, "currency", org.getCurrency(), "notes", r.notes()));
        StockLedger.Source src;
        BigDecimal costTotal = Money.ZERO, unvalued = Money.ZERO;
        int n = 1;
        for (Priced x : priced) {
            long lineId = db.insert("sale_lines", map("sale_id", saleId, "line_no", n++, "product_id", x.product().lng("id"), "unit_id", x.product().lng("baseUnitId"),
                    "quantity", x.qty(), "base_quantity", x.qty(), "unit_price", x.price(), "list_price", x.listPrice(), "discount_amount", x.discount(), "discount_net", x.discountNet(),
                    "tax_code_id", x.rule().codeId(), "tax_treatment", x.rule().treatment(), "tax_rate", x.rule().rate(), "tax_inclusive", inclusive,
                    "net_amount", x.a().net(), "tax_amount", x.a().tax(), "gross_amount", x.a().gross(), "cost_amount", 0));
            if (x.product().bool("isStocked")) {
                src = new StockLedger.Source("SALE", saleId, lineId, invoiceNo);
                BigDecimal cost = ledger.issue("SALE", x.product().lng("id"), r.warehouseId(), x.qty(), date, src, null, null, null);
                if (cost.signum() == 0) {
                    // The stock was entered before its cost was known: use the product's cost price, or the one typed at the sale.
                    BigDecimal each = x.product().dec("purchasePrice").signum() > 0 ? x.product().dec("purchasePrice") : Money.of(x.in().unitCost());
                    cost = Money.times(each, x.qty());
                    unvalued = unvalued.add(cost);
                }
                db.update("UPDATE sale_lines SET cost_amount = :c WHERE tenant_id = :tenantId AND id = :id", map("c", cost, "id", lineId));
                costTotal = costTotal.add(cost);
                if (x.a().net().compareTo(cost) < 0) {
                    belowCost = true;
                    concerns.add(x.product().str("name") + " sold for " + naira(x.a().net()) + " before VAT but cost " + naira(cost));
                }
            }
        }
        db.update("UPDATE sales SET cost_total = :c WHERE tenant_id = :tenantId AND id = :id", map("c", costTotal, "id", saleId));

        String who = customer == null ? "walk-in customer" : customer.str("name");
        Journal j = Journal.of(date, "SALE", saleId, "POSTED", invoiceNo, "Sale " + invoiceNo + " to " + who);
        for (int i = 0; i < tenders.size(); i++) {
            j.dr(accounts.get(i).lng("glAccountId"), branch, Money.of(tenders.get(i).amount()), tenders.get(i).method().replace('_', ' ').toLowerCase() + " received");
        }
        j.party("CUSTOMER", customerId).dr(SystemAccount.ACCOUNTS_RECEIVABLE, branch, credit, "Invoice " + invoiceNo + " on account").party(null, null)
                .dr(SystemAccount.SALES_DISCOUNTS, branch, discountNet, "Discounts given")
                .cr(SystemAccount.SALES_REVENUE, branch, netTotal.add(discountNet), "Sales")
                .cr(SystemAccount.OUTPUT_VAT, branch, taxTotal, "Output VAT")
                .dr(SystemAccount.COGS, branch, costTotal, "Cost of goods sold")
                .cr(SystemAccount.INVENTORY, branch, costTotal.subtract(unvalued), "Stock issued")
                .cr(SystemAccount.OPENING_EQUITY, branch, unvalued, "Cost of stock entered without a value");
        Long journalId = j.isEmpty() ? null : posting.post(j).id();
        for (Priced x : priced) {
            tax.record(TaxService.Direction.OUTPUT, branch, x.rule(), x.a().net(), x.a().tax(), true, date, "SALE", saleId, invoiceNo, "CUSTOMER", customerId, journalId);
        }
        if (tenders.stream().anyMatch(t -> "CASH".equals(t.method()))) tills.ensureOpen(branch);
        for (int i = 0; i < tenders.size(); i++) {
            Tender t = tenders.get(i);
            db.insertDoc("payments", map("payment_no", numbers.next(DocType.PAYMENT), "direction", "IN", "kind", "SALE_TENDER", "branch_id", branch,
                    "customer_id", customerId, "sale_id", saleId, "money_account_id", accounts.get(i).lng("id"), "method", t.method(), "amount", Money.of(t.amount()),
                    "payment_date", date, "reference", t.reference(), "status", "POSTED"));
        }
        if (credit.signum() > 0) {
            openItems.add(OpenItems.Party.CUSTOMER, customerId, branch, OpenItems.Side.CHARGE, "SALE", saleId, invoiceNo, date, due, credit, "Invoice " + invoiceNo);
            notifications.sendToOthers(NotificationEvent.INVOICE_ISSUED, "INFO", "Invoice " + invoiceNo + " issued to " + who,
                    naira(credit) + " is due on " + due + ".", "/app/sales/" + saleId, branch);
            BigDecimal limit = customer.dec("creditLimit");
            BigDecimal owed = openItems.balance(OpenItems.Party.CUSTOMER, customerId);
            if (limit.signum() > 0 && owed.multiply(BigDecimal.TEN).compareTo(limit.multiply(new BigDecimal("9"))) >= 0) {
                notifications.send(NotificationEvent.CREDIT_LIMIT, "WARNING", who + " is close to their credit limit",
                        who + " now owes " + naira(owed) + " of a " + naira(limit) + " limit.", "/app/customers?id=" + customerId, null, branch);
            }
        }
        notifications.sendToOthers(NotificationEvent.SALE_COMPLETED, "SUCCESS", "Sale " + invoiceNo + ": " + naira(total),
                Principals.current().map(p -> p.name()).orElse("Someone") + " sold " + priced.size() + " item line(s) to " + who + " at " + wh.str("branchName") + ".",
                "/app/sales/" + saleId, branch);
        audit.record("SALE_COMPLETED", "SALE", saleId, "Sale " + invoiceNo + " for " + naira(total) + " to " + who, branch, null);
        if (!concerns.isEmpty()) {
            String by = Principals.current().map(p -> p.name()).orElse("Someone");
            flags.flag(belowCost ? "BELOW_COST" : "SALE_OVERRIDE", belowCost ? "CRITICAL" : "WARNING",
                    by + (belowCost ? " sold below cost on " : " overrode a price, discount or date on ") + invoiceNo,
                    String.join("; ", concerns) + ". Total " + naira(total) + " at " + wh.str("branchName") + ".", "/app/sales/" + saleId, branch, "SALE", saleId,
                    map("concerns", concerns, "total", total));
        }
        return new DocRef(saleId, invoiceNo);
    }

    // ------------------------------------------------------------------ reading

    private static final String STATUS = """
            CASE WHEN s.status = 'CANCELLED' THEN 'CANCELLED'
                 WHEN COALESCE(o.open_amount, 0) <= 0 THEN 'PAID'
                 WHEN s.due_date < :today THEN 'OVERDUE'
                 WHEN o.open_amount < s.total THEN 'PART_PAID' ELSE 'UNPAID' END""";

    @Transactional(readOnly = true)
    public PageResult list(String q, String status, Long customerId, String channel, LocalDate from, LocalDate to, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        String where = """
                FROM sales s LEFT JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                  LEFT JOIN open_items o ON o.tenant_id = s.tenant_id AND o.party_type = 'CUSTOMER' AND o.doc_type = 'SALE' AND o.doc_id = s.id
                  JOIN branches b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id
                  LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.created_by
                 WHERE s.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR s.invoice_no ILIKE :like OR s.receipt_no ILIKE :like OR c.name ILIKE :like OR c.phone ILIKE :like)
                   AND (CAST(:cust AS bigint) IS NULL OR s.customer_id = :cust) AND (CAST(:channel AS text) IS NULL OR s.channel = :channel)
                   AND (CAST(:from AS date) IS NULL OR s.sale_date >= :from) AND (CAST(:to AS date) IS NULL OR s.sale_date <= :to)""" + BranchScope.clause("s.branch_id");
        if (!Principals.can("sales.view_all")) where += " AND s.created_by = :me";
        if (status != null && !status.isBlank()) where += " AND (" + STATUS + ") = :status";
        return db.page("""
                s.id, s.invoice_no, s.receipt_no, s.channel, s.sale_date, s.due_date, s.status AS record_status, s.total, s.paid_at_sale, s.credit_amount,
                s.customer_id, COALESCE(c.name, 'Walk-in customer') AS customer_name, b.name AS branch_name, u.full_name AS cashier_name,
                COALESCE(o.open_amount, 0) AS balance, s.created_at, """ + STATUS + " AS payment_status", where, "s.id DESC",
                BranchScope.params(map("like", like, "cust", customerId, "channel", channel == null || channel.isBlank() ? null : channel, "from", from, "to", to,
                        "status", status, "me", Principals.userIdOrNull(), "today", settings.today())), page, size);
    }

    /** Everything needed to show, print or re-print the receipt or invoice. */
    @Transactional(readOnly = true)
    public Row get(long id) {
        Row s = db.require("Sale", """
                SELECT s.*, """ + SoldCost.LATE_SALE + " AS late_cost, " + STATUS + "\n" + """
                        AS payment_status, COALESCE(o.open_amount, 0) AS balance, o.id AS open_item_id,
                       c.name AS customer_name, c.code AS customer_code, c.phone AS customer_phone, c.email AS customer_email, c.address_line AS customer_address,
                       c.city AS customer_city, c.state AS customer_state, c.tax_identification_number AS customer_tin,
                       b.name AS branch_name, b.address_line AS branch_address, b.phone AS branch_phone, w.name AS warehouse_name,
                       u.full_name AS cashier_name, cu.full_name AS cancelled_by_name
                  FROM sales s LEFT JOIN customers c ON c.tenant_id = s.tenant_id AND c.id = s.customer_id
                  LEFT JOIN open_items o ON o.tenant_id = s.tenant_id AND o.party_type = 'CUSTOMER' AND o.doc_type = 'SALE' AND o.doc_id = s.id
                  JOIN branches b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id
                  JOIN warehouses w ON w.tenant_id = s.tenant_id AND w.id = s.warehouse_id
                  LEFT JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.created_by
                  LEFT JOIN users cu ON cu.tenant_id = s.tenant_id AND cu.id = s.cancelled_by
                 WHERE s.tenant_id = :tenantId AND s.id = :id""", map("id", id, "today", settings.today()));
        Principals.requireBranch(s.lng("branchId"));
        if (!Principals.can("sales.view_all") && !java.util.Objects.equals(s.lng("createdBy"), Principals.userIdOrNull())) {
            throw ApiException.forbidden("NOT_PERMITTED", "You can only view your own sales.");
        }
        s.with("lines", db.list("""
                SELECT l.id, l.line_no, l.product_id, p.name AS product_name, p.sku, p.barcode, un.code AS unit_code, l.quantity, l.unit_price, l.discount_amount,
                       l.tax_rate, l.tax_treatment, l.tax_inclusive, l.net_amount, l.tax_amount, l.gross_amount
                  FROM sale_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units un ON un.tenant_id = l.tenant_id AND un.id = l.unit_id
                 WHERE l.tenant_id = :tenantId AND l.sale_id = :id ORDER BY l.line_no""", map("id", id)));
        s.with("payments", db.list("""
                SELECT p.id, p.payment_no, p.kind, p.method, p.amount, p.payment_date, p.reference, p.status, m.name AS account_name
                  FROM payments p LEFT JOIN money_accounts m ON m.tenant_id = p.tenant_id AND m.id = p.money_account_id
                 WHERE p.tenant_id = :tenantId AND (p.sale_id = :id OR p.id IN (
                       SELECT st.doc_id FROM open_item_allocations a JOIN open_items ch ON ch.tenant_id = a.tenant_id AND ch.id = a.charge_item_id
                         JOIN open_items st ON st.tenant_id = a.tenant_id AND st.id = a.settlement_item_id
                        WHERE a.tenant_id = :tenantId AND ch.doc_type = 'SALE' AND ch.doc_id = :id AND st.doc_type = 'PAYMENT' AND a.reversed_at IS NULL))
                 ORDER BY p.id""", map("id", id)));
        if (Principals.can("products.view_cost")) s.with("grossProfit", s.dec("netTotal").subtract(s.dec("costTotal")).subtract(s.dec("lateCost")));
        else s.remove("costTotal");
        s.remove("lateCost");
        s.with("organisation", organisationHeader());
        return s;
    }

    @Transactional(readOnly = true)
    public Long customerOf(long saleId) {
        return db.require("Sale", "SELECT customer_id FROM sales WHERE tenant_id = :tenantId AND id = :id", map("id", saleId)).lng("customerId");
    }

    /** Letterhead details printed on receipts, invoices and purchase orders. */
    public Row organisationHeader() {
        return db.require("Business profile", """
                SELECT name, legal_name, email, phone, address_line, city, state, tax_identification_number, vat_registered, vat_registration_number,
                       prices_include_tax, invoice_terms, receipt_footer, bank_details, currency FROM organisations WHERE tenant_id = :tenantId""", map());
    }

    // ------------------------------------------------------------------ cancellation

    /** Puts the goods back at the value they left stock at, reverses the journal and tax, and voids the tenders. */
    @Transactional
    public DocRef cancel(long id, String reason) {
        Row s = db.require("Sale", "SELECT * FROM sales WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"COMPLETED".equals(s.str("status"))) throw ApiException.conflict("ALREADY_CANCELLED", "Sale " + s.str("invoiceNo") + " is already cancelled.");
        settings.tradingWarehouse(s.lng("warehouseId"));
        Row item = s.lng("customerId") == null ? null : openItems.find(OpenItems.Party.CUSTOMER, "SALE", id);
        if (item != null && item.dec("openAmount").compareTo(item.dec("amount")) < 0) {
            throw ApiException.rule("PAYMENTS_ALLOCATED", "Payments have been recorded against " + s.str("invoiceNo") + " since the sale. Refund or re-allocate them first.");
        }
        LocalDate date = settings.today();
        List<Row> lines = db.list("""
                SELECT l.*, p.is_stocked, COALESCE((SELECT -SUM(m.value) FROM stock_movements m WHERE m.tenant_id = l.tenant_id AND m.source_type = 'SALE'
                          AND m.source_id = l.sale_id AND m.source_line_id = l.id AND m.movement_type = 'SALE'), 0) AS stock_value
                  FROM sale_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                 WHERE l.tenant_id = :tenantId AND l.sale_id = :id ORDER BY l.line_no""", map("id", id));
        ledger.lock(lines.stream().filter(l -> l.bool("isStocked")).map(l -> new StockLedger.Key(l.lng("productId"), s.lng("warehouseId"))).toList());
        for (Row l : lines) {
            if (!l.bool("isStocked")) continue;
            ledger.receive("SALE_CANCEL", l.lng("productId"), s.lng("warehouseId"), l.dec("baseQuantity"), l.dec("stockValue"), date,
                    new StockLedger.Source("SALE", id, l.lng("id"), s.str("invoiceNo")), null, null, "Cancelled: " + clip(reason));
        }
        if (db.count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id = :tenantId AND source_type = 'SALE' AND source_id = :id", map("id", id)) > 0) {
            posting.reverseSource("SALE", id, date, "Sale cancelled: " + reason);
        }
        tax.reverseSource("SALE", id, date, null);
        db.update("UPDATE payments SET status = 'REVERSED', updated_at = :now WHERE tenant_id = :tenantId AND sale_id = :id AND kind = 'SALE_TENDER'",
                map("now", Clock.now(), "id", id));
        if (item != null) {
            long settlement = openItems.add(OpenItems.Party.CUSTOMER, s.lng("customerId"), s.lng("branchId"), OpenItems.Side.SETTLEMENT, "SALE_CANCEL", id,
                    s.str("invoiceNo"), date, date, item.dec("amount"), "Cancellation of " + s.str("invoiceNo"));
            openItems.allocate(item.lng("id"), settlement, item.dec("amount"), date);
        }
        db.update("""
                UPDATE sales SET status = 'CANCELLED', cancelled_by = :u, cancelled_at = :now, cancel_reason = :r, updated_at = :now
                 WHERE tenant_id = :tenantId AND id = :id""", map("u", Principals.userIdOrNull(), "now", Clock.now(), "r", reason, "id", id));
        notifications.sendToOthers(NotificationEvent.SALE_CANCELLED, "WARNING", "Sale " + s.str("invoiceNo") + " was cancelled",
                naira(s.dec("total")) + " reversed. Reason: " + reason, "/app/sales/" + id, s.lng("branchId"));
        audit.record("SALE_CANCELLED", "SALE", id, "Cancelled sale " + s.str("invoiceNo") + ": " + reason, s.lng("branchId"), Map.of("reason", reason));
        return new DocRef(id, s.str("invoiceNo"));
    }

    private static String clip(String s) {
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
