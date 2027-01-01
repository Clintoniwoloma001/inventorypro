package com.inventrypro.purchasing;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.OpenItems;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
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
import com.inventrypro.sales.SaleService;
import com.inventrypro.security.Principals;
import com.inventrypro.tax.TaxService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.common.SqlRows.map;

/**
 * Purchase orders, goods receipts and supplier invoices. Receiving puts stock in at order cost against Goods Received Not
 * Invoiced; the supplier's invoice clears that and raises the payable, with any price difference posted as a variance.
 */
@Service
@RequiredArgsConstructor
public class PurchaseService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final StockLedger ledger;
    private final PostingService posting;
    private final TaxService tax;
    private final OpenItems openItems;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final SaleService sales;

    public record OrderLine(@NotNull Long productId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity,
                            @NotNull @DecimalMin("0") BigDecimal unitPrice, Long taxCodeId) {}

    public record OrderRequest(@NotNull Long supplierId, @NotNull Long warehouseId, LocalDate orderDate, LocalDate expectedDate,
                               @NotEmpty @Size(max = 300) List<@Valid OrderLine> lines, @Size(max = 1000) String notes, boolean approve) {}

    public record ReorderLine(@NotNull Long productId, @NotNull Long supplierId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity,
                              @NotNull @DecimalMin("0") BigDecimal unitPrice) {}

    public record ReorderRequest(@NotNull Long warehouseId, LocalDate expectedDate, boolean approve, @NotEmpty @Size(max = 500) List<@Valid ReorderLine> lines) {}

    public record Created(List<DocRef> orders) {}

    public record ReceiveLine(@NotNull Long orderLineId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity, @Size(max = 60) String batchNo, LocalDate expiryDate) {}

    public record ReceiveRequest(LocalDate date, @Size(max = 60) String deliveryNoteNo, @Size(max = 500) String notes, @NotEmpty List<@Valid ReceiveLine> lines) {}

    public record BillLine(@NotNull Long orderLineId, @NotNull @DecimalMin(value = "0.0001") BigDecimal quantity, @DecimalMin("0") BigDecimal unitPrice) {}

    public record BillRequest(@NotBlank @Size(max = 60) String supplierInvoiceNo, LocalDate invoiceDate, LocalDate dueDate, @Size(max = 500) String notes,
                              @NotEmpty List<@Valid BillLine> lines) {}

    // ------------------------------------------------------------------ orders

    @Transactional
    public DocRef create(OrderRequest r) {
        refuseInHospital();
        return write(r, r.approve() && Principals.can("purchases.approve"), null);
    }

    /** The order that follows a fully approved requisition. The approval chain has already decided, so it is approved from the start. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DocRef createApproved(OrderRequest r, long requisitionId) {
        return write(r, true, requisitionId);
    }

    /** The record of goods a hospital already has. Whoever calls this has checked that the person may take in goods nobody was asked to approve. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DocRef receivedWithoutRequisition(OrderRequest r) {
        return write(r, true, null);
    }

    /** Hospitals buy through requisitions, so that nobody can go round the hospital's approval chain. */
    private void refuseInHospital() {
        if (settings.hospital()) {
            throw ApiException.rule("APPROVAL_CHAIN_REQUIRED", "Raise a requisition. The purchase order is created when its approval chain is complete.");
        }
    }

    private DocRef write(OrderRequest r, boolean approve, Long requisitionId) {
        Organisation org = settings.current();
        Row wh = settings.tradingWarehouse(r.warehouseId());
        LocalDate date = settings.postingDate(r.orderDate());
        if (r.expectedDate() != null && r.expectedDate().isBefore(date)) throw ApiException.rule("EXPECTED_DATE", "The expected delivery date cannot be before the order date.");
        Row supplier = db.require("Supplier", "SELECT id, name, status FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", r.supplierId()));
        if (!"ACTIVE".equals(supplier.str("status"))) throw ApiException.rule("SUPPLIER_INACTIVE", supplier.str("name") + " is not active.");
        Map<Long, Row> products = products(r.lines().stream().map(OrderLine::productId).distinct().toList());
        boolean recoverable = tax.recoverable(org, date);
        String no = numbers.next(DocType.PURCHASE_ORDER);
        long id = db.insertDoc("purchase_orders", map("order_no", no, "supplier_id", r.supplierId(), "branch_id", wh.lng("branchId"), "warehouse_id", r.warehouseId(), "requisition_id", requisitionId,
                "order_date", date, "expected_date", r.expectedDate(), "status", approve ? "APPROVED" : "DRAFT", "net_total", 0, "tax_total", 0, "total", 0,
                "tax_inclusive", false, "notes", r.notes(), "approved_by", approve ? Principals.userIdOrNull() : null, "approved_at", approve ? Clock.now() : null));
        BigDecimal net = Money.ZERO, taxTotal = Money.ZERO;
        int n = 1;
        for (OrderLine l : r.lines()) {
            Row p = products.get(l.productId());
            BigDecimal qty = Money.qty(l.quantity());
            if (!p.bool("allowsFraction") && !Money.whole(qty)) throw ApiException.rule("WHOLE_UNITS", p.str("name") + " is bought in whole " + p.str("unitCode") + ".");
            TaxService.Rule rule = tax.inputRule(l.taxCodeId(), date);
            BigDecimal lineNet = Money.times(l.unitPrice(), qty);
            BigDecimal lineTax = Money.percent(lineNet, rule.rate());
            db.insert("purchase_order_lines", map("order_id", id, "line_no", n++, "product_id", p.lng("id"), "unit_id", p.lng("baseUnitId"), "unit_factor", BigDecimal.ONE,
                    "quantity", qty, "base_quantity", qty, "unit_price", Money.of(l.unitPrice()), "tax_code_id", rule.codeId(), "tax_treatment", rule.treatment(),
                    "tax_rate", rule.rate(), "tax_recoverable", recoverable, "net_amount", lineNet, "tax_amount", lineTax,
                    "inventory_cost", recoverable ? lineNet : lineNet.add(lineTax)));
            net = net.add(lineNet);
            taxTotal = taxTotal.add(lineTax);
        }
        db.update("UPDATE purchase_orders SET net_total = :n, tax_total = :t, total = :g WHERE tenant_id = :tenantId AND id = :id",
                map("n", net, "t", taxTotal, "g", net.add(taxTotal), "id", id));
        if (!approve) {
            notifications.sendToOthers(NotificationEvent.PURCHASE_APPROVAL, "WARNING", "Purchase order " + no + " needs approval",
                    "Order to " + supplier.str("name") + " for " + net.add(taxTotal) + " is waiting for approval.", "/app/purchasing/" + id, wh.lng("branchId"));
        }
        audit.record("PO_CREATED", "PURCHASE_ORDER", id, "Created purchase order " + no + " to " + supplier.str("name"), wh.lng("branchId"), null);
        return new DocRef(id, no);
    }

    /** Turns re-order suggestions into one purchase order per supplier. */
    @Transactional
    public Created fromReorder(ReorderRequest r) {
        Map<Long, List<ReorderLine>> bySupplier = r.lines().stream().collect(Collectors.groupingBy(ReorderLine::supplierId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, Long> taxCodes = db.list("SELECT id, tax_code_id FROM products WHERE tenant_id = :tenantId AND id IN (:ids)",
                        map("ids", r.lines().stream().map(ReorderLine::productId).distinct().toList()))
                .stream().filter(x -> x.lng("taxCodeId") != null).collect(Collectors.toMap(x -> x.lng("id"), x -> x.lng("taxCodeId")));
        List<DocRef> out = new ArrayList<>();
        bySupplier.forEach((supplier, lines) -> out.add(create(new OrderRequest(supplier, r.warehouseId(), null, r.expectedDate(),
                lines.stream().map(l -> new OrderLine(l.productId(), l.quantity(), l.unitPrice(), taxCodes.get(l.productId()))).toList(),
                "Raised from re-order suggestions", r.approve()))));
        return new Created(out);
    }

    @Transactional
    public DocRef approve(long id) {
        refuseInHospital();
        Row po = lock(id);
        db.updateOne("UPDATE purchase_orders SET status = 'APPROVED', approved_by = :u, approved_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'DRAFT'",
                map("u", Principals.userIdOrNull(), "now", Clock.now(), "id", id), "NOT_DRAFT", "Only draft orders can be approved.");
        audit.record("PO_APPROVED", "PURCHASE_ORDER", id, "Approved purchase order " + po.str("orderNo"), po.lng("branchId"), null);
        return new DocRef(id, po.str("orderNo"));
    }

    @Transactional
    public DocRef cancel(long id, String reason) {
        Row po = lock(id);
        if (db.count("SELECT COUNT(*) FROM goods_receipts WHERE tenant_id = :tenantId AND order_id = :id", map("id", id)) > 0) {
            throw ApiException.rule("ALREADY_RECEIVED", "Goods have been received on " + po.str("orderNo") + ". Close it instead of cancelling.");
        }
        db.updateOne("UPDATE purchase_orders SET status = 'CANCELLED', notes = CONCAT(COALESCE(notes, ''), :r), updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('DRAFT','APPROVED')",
                map("r", "\nCancelled: " + reason, "now", Clock.now(), "id", id), "NOT_OPEN", "This order can no longer be cancelled.");
        audit.record("PO_CANCELLED", "PURCHASE_ORDER", id, "Cancelled purchase order " + po.str("orderNo") + ": " + reason, po.lng("branchId"), null);
        return new DocRef(id, po.str("orderNo"));
    }

    /** Stops expecting the rest of a part-received order. */
    @Transactional
    public DocRef close(long id) {
        Row po = lock(id);
        db.updateOne("UPDATE purchase_orders SET status = 'CLOSED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status IN ('PARTIALLY_RECEIVED','RECEIVED')",
                map("now", Clock.now(), "id", id), "NOT_RECEIVED", "Only orders with goods received can be closed.");
        audit.record("PO_CLOSED", "PURCHASE_ORDER", id, "Closed purchase order " + po.str("orderNo"), po.lng("branchId"), null);
        return new DocRef(id, po.str("orderNo"));
    }

    // ------------------------------------------------------------------ goods receipt

    @Transactional
    public DocRef receive(long orderId, ReceiveRequest r) {
        Row po = lock(orderId);
        if (!List.of("APPROVED", "PARTIALLY_RECEIVED").contains(po.str("status"))) {
            throw ApiException.rule("NOT_RECEIVABLE", "DRAFT".equals(po.str("status")) ? "Approve " + po.str("orderNo") + " before receiving goods." : po.str("orderNo") + " is " + po.str("status").toLowerCase().replace('_', ' ') + ".");
        }
        settings.tradingWarehouse(po.lng("warehouseId"));
        LocalDate date = settings.postingDate(r.date());
        long branch = po.lng("branchId");
        Map<Long, Row> lines = orderLines(orderId);
        ledger.lock(r.lines().stream().map(l -> line(lines, l.orderLineId())).filter(l -> l.bool("isStocked"))
                .map(l -> new StockLedger.Key(l.lng("productId"), po.lng("warehouseId"))).toList());
        String no = numbers.next(DocType.GOODS_RECEIPT);
        long grn = db.insertDoc("goods_receipts", map("grn_no", no, "order_id", orderId, "supplier_id", po.lng("supplierId"), "branch_id", branch,
                "warehouse_id", po.lng("warehouseId"), "received_on", date, "delivery_note_no", r.deliveryNoteNo(), "total_cost", 0, "notes", r.notes()));
        BigDecimal total = Money.ZERO;
        StringBuilder what = new StringBuilder();
        for (ReceiveLine l : r.lines()) {
            Row ol = line(lines, l.orderLineId());
            BigDecimal qty = Money.qty(l.quantity());
            BigDecimal remaining = ol.dec("baseQuantity").subtract(ol.dec("receivedQuantity"));
            if (qty.compareTo(remaining) > 0) {
                throw ApiException.rule("OVER_RECEIVED", "Only " + remaining.stripTrailingZeros().toPlainString() + " " + ol.str("unitCode") + " of " + ol.str("productName") + " are still to come on this order.");
            }
            if (!ol.bool("allowsFraction") && !Money.whole(qty)) throw ApiException.rule("WHOLE_UNITS", ol.str("productName") + " is received in whole units.");
            BigDecimal cost = qty.compareTo(remaining) == 0 ? ol.dec("inventoryCost").subtract(ol.dec("receivedCost")) : Money.share(ol.dec("inventoryCost"), qty, ol.dec("baseQuantity"));
            String batch = l.batchNo() == null || l.batchNo().isBlank() ? null : l.batchNo().trim();
            if (batch == null && ol.bool("trackBatch") && settings.hospital()) {
                throw ApiException.rule("BATCH_REQUIRED", "Enter the batch number of " + ol.str("productName") + " so that it can be dispensed and traced.");
            }
            long grnLine = db.insert("goods_receipt_lines", map("receipt_id", grn, "order_line_id", ol.lng("id"), "product_id", ol.lng("productId"), "unit_id", ol.lng("unitId"),
                    "quantity", qty, "base_quantity", qty, "cost_amount", cost, "batch_no", batch, "expiry_date", l.expiryDate()));
            if (ol.bool("isStocked")) {
                if (batch != null && !ol.bool("trackBatch")) batch = null;
                ledger.receive("PURCHASE_RECEIPT", ol.lng("productId"), po.lng("warehouseId"), qty, cost, date, new StockLedger.Source("GRN", grn, grnLine, no), null, batch, null);
                if (batch != null) ledger.registerBatch(ol.lng("productId"), batch, l.expiryDate());
            }
            db.update("UPDATE purchase_order_lines SET received_quantity = received_quantity + :q, received_cost = received_cost + :c WHERE tenant_id = :tenantId AND id = :id",
                    map("q", qty, "c", cost, "id", ol.lng("id")));
            total = total.add(cost);
            if (what.length() < 200) what.append(what.isEmpty() ? "" : ", ").append(qty.stripTrailingZeros().toPlainString()).append(" ").append(ol.str("productName"));
        }
        db.update("UPDATE goods_receipts SET total_cost = :t WHERE tenant_id = :tenantId AND id = :id", map("t", total, "id", grn));
        if (total.signum() > 0) {
            posting.post(Journal.of(date, "GRN", grn, "POSTED", no, "Goods received " + no + " on " + po.str("orderNo"))
                    .dr(SystemAccount.INVENTORY, branch, total, "Stock received").cr(SystemAccount.GRNI, branch, total, "Awaiting supplier invoice"));
        }
        boolean complete = db.count("SELECT COUNT(*) FROM purchase_order_lines WHERE tenant_id = :tenantId AND order_id = :id AND received_quantity < base_quantity", map("id", orderId)) == 0;
        db.update("UPDATE purchase_orders SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", complete ? "RECEIVED" : "PARTIALLY_RECEIVED", "now", Clock.now(), "id", orderId));
        notifications.sendToOthers(NotificationEvent.PURCHASE_RECEIVED, "SUCCESS", "Goods received on " + po.str("orderNo"),
                what + " from " + po.str("supplierName") + (complete ? ". The order is complete." : ". More is still to come."), "/app/purchasing/" + orderId, branch);
        audit.record("GOODS_RECEIVED", "GOODS_RECEIPT", grn, "Received " + no + " on " + po.str("orderNo"), branch, null);
        events.publishEvent(new GoodsReceived(grn, no, po.str("supplierName"), po.lng("warehouseId"), branch));
        return new DocRef(grn, no);
    }

    // ------------------------------------------------------------------ supplier invoice

    @Transactional
    public DocRef bill(long orderId, BillRequest r) {
        Row po = lock(orderId);
        if (!List.of("PARTIALLY_RECEIVED", "RECEIVED", "CLOSED").contains(po.str("status"))) {
            throw ApiException.rule("NOTHING_RECEIVED", "Receive the goods on " + po.str("orderNo") + " before recording the supplier's invoice.");
        }
        settings.requireTradingBranch(po.lng("branchId"));
        LocalDate date = settings.postingDate(r.invoiceDate());
        Row supplier = openItems.lockParty(OpenItems.Party.SUPPLIER, po.lng("supplierId"));
        LocalDate due = r.dueDate() != null ? r.dueDate() : date.plusDays(supplier.integer("paymentTermsDays"));
        if (due.isBefore(date)) throw ApiException.rule("DUE_DATE", "The due date cannot be before the invoice date.");
        long branch = po.lng("branchId");
        Map<Long, Row> lines = orderLines(orderId);
        String no = numbers.next(DocType.SUPPLIER_BILL);
        long bill;
        try {
            bill = db.insertDoc("supplier_invoices", map("bill_no", no, "supplier_invoice_no", r.supplierInvoiceNo().trim(), "supplier_id", po.lng("supplierId"),
                    "order_id", orderId, "branch_id", branch, "invoice_date", date, "due_date", due, "net_total", 0, "tax_total", 0, "total", 0, "variance_total", 0, "notes", r.notes()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("BILL_EXISTS", "Invoice " + r.supplierInvoiceNo() + " from " + supplier.str("name") + " is already recorded.");
        }
        BigDecimal net = Money.ZERO, taxAll = Money.ZERO, taxRecoverable = Money.ZERO, cleared = Money.ZERO, variance = Money.ZERO;
        Journal j = Journal.of(date, "SUPPLIER_BILL", bill, "POSTED", no, "Supplier invoice " + r.supplierInvoiceNo().trim() + " from " + supplier.str("name"));
        List<Object[]> taxLines = new ArrayList<>();
        for (BillLine l : r.lines()) {
            Row ol = line(lines, l.orderLineId());
            BigDecimal qty = Money.qty(l.quantity());
            BigDecimal billable = ol.dec("receivedQuantity").subtract(ol.dec("invoicedQuantity")).subtract(ol.dec("returnedUninvoicedQty"));
            if (qty.compareTo(billable) > 0) {
                throw ApiException.rule("OVER_INVOICED", "Only " + billable.stripTrailingZeros().toPlainString() + " " + ol.str("unitCode") + " of " + ol.str("productName") + " have been received and not yet invoiced.");
            }
            BigDecimal price = l.unitPrice() == null ? ol.dec("unitPrice") : Money.of(l.unitPrice());
            BigDecimal lineNet = Money.times(price, qty);
            BigDecimal lineTax = Money.percent(lineNet, ol.dec("taxRate"));
            boolean rec = ol.bool("taxRecoverable");
            BigDecimal open = ol.dec("receivedCost").subtract(ol.dec("invoicedCost")).subtract(ol.dec("returnedUninvoicedCost"));
            BigDecimal clear = qty.compareTo(billable) == 0 ? open : Money.share(open, qty, billable);
            BigDecimal cost = rec ? lineNet : lineNet.add(lineTax);
            db.insert("supplier_invoice_lines", map("invoice_id", bill, "order_line_id", ol.lng("id"), "product_id", ol.lng("productId"), "quantity", qty, "base_quantity", qty,
                    "unit_price", price, "net_amount", lineNet, "tax_amount", lineTax, "tax_recoverable", rec, "cleared_cost", clear));
            db.update("UPDATE purchase_order_lines SET invoiced_quantity = invoiced_quantity + :q, invoiced_cost = invoiced_cost + :c WHERE tenant_id = :tenantId AND id = :id",
                    map("q", qty, "c", clear, "id", ol.lng("id")));
            net = net.add(lineNet);
            taxAll = taxAll.add(lineTax);
            if (rec) taxRecoverable = taxRecoverable.add(lineTax);
            cleared = cleared.add(clear);
            variance = variance.add(cost.subtract(clear));
            taxLines.add(new Object[]{new TaxService.Rule(ol.lng("taxCodeId"), ol.str("taxTreatment"), ol.dec("taxRate")), lineNet, lineTax, rec});
        }
        BigDecimal total = net.add(taxAll);
        db.update("UPDATE supplier_invoices SET net_total = :n, tax_total = :t, total = :g, variance_total = :v WHERE tenant_id = :tenantId AND id = :id",
                map("n", net, "t", taxAll, "g", total, "v", variance, "id", bill));
        j.dr(SystemAccount.GRNI, branch, cleared, "Clear goods received " + po.str("orderNo"))
                .dr(SystemAccount.INPUT_VAT, branch, taxRecoverable, "Input VAT");
        if (variance.signum() > 0) j.dr(SystemAccount.PURCHASE_VARIANCE, branch, variance, "Price difference to order");
        else j.cr(SystemAccount.PURCHASE_VARIANCE, branch, variance.negate(), "Price difference to order");
        j.party("SUPPLIER", po.lng("supplierId")).cr(SystemAccount.ACCOUNTS_PAYABLE, branch, total, "Supplier invoice " + r.supplierInvoiceNo().trim());
        Long journal = j.isEmpty() ? null : posting.post(j).id();
        for (Object[] t : taxLines) {
            tax.record(TaxService.Direction.INPUT, branch, (TaxService.Rule) t[0], (BigDecimal) t[1], (BigDecimal) t[2], (Boolean) t[3], date, "SUPPLIER_BILL", bill, no,
                    "SUPPLIER", po.lng("supplierId"), journal);
        }
        if (total.signum() > 0) {
            openItems.add(OpenItems.Party.SUPPLIER, po.lng("supplierId"), branch, OpenItems.Side.CHARGE, "SUPPLIER_BILL", bill, no, date, due, total,
                    "Invoice " + r.supplierInvoiceNo().trim());
        }
        boolean done = db.count("""
                SELECT COUNT(*) FROM purchase_order_lines WHERE tenant_id = :tenantId AND order_id = :id
                   AND (received_quantity < base_quantity OR invoiced_quantity + returned_uninvoiced_qty < received_quantity)""", map("id", orderId)) == 0;
        if (done) db.update("UPDATE purchase_orders SET status = 'CLOSED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", orderId));
        notifications.sendToOthers(NotificationEvent.SUPPLIER_BILL, "INFO", "Supplier invoice from " + supplier.str("name"),
                r.supplierInvoiceNo().trim() + " for " + total + " is due on " + due + ".", "/app/purchasing/" + orderId, branch);
        audit.record("SUPPLIER_BILL", "SUPPLIER_INVOICE", bill, "Recorded invoice " + r.supplierInvoiceNo().trim() + " from " + supplier.str("name") + " as " + no, branch, null);
        return new DocRef(bill, no);
    }

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public PageResult list(String q, String status, Long supplierId, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.page("""
                o.id, o.order_no, o.order_date, o.expected_date, o.status, o.net_total, o.tax_total, o.total, o.supplier_id, s.name AS supplier_name,
                w.name AS warehouse_name, w.kind AS warehouse_kind, u.full_name AS created_by_name, o.expected_date < :today AND o.status IN ('APPROVED','PARTIALLY_RECEIVED') AS late,
                (SELECT COALESCE(SUM(b.total), 0) FROM supplier_invoices b WHERE b.tenant_id = o.tenant_id AND b.order_id = o.id) AS billed""", """
                FROM purchase_orders o JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id
                  JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id
                  LEFT JOIN users u ON u.tenant_id = o.tenant_id AND u.id = o.created_by
                 WHERE o.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR o.order_no ILIKE :like OR s.name ILIKE :like)
                   AND (CAST(:status AS text) IS NULL OR o.status = :status) AND (CAST(:sup AS bigint) IS NULL OR o.supplier_id = :sup)""" + BranchScope.clause("o.branch_id")
                        + com.inventrypro.inventory.Locations.visible("w"),
                "o.id DESC", BranchScope.params(map("like", like, "status", status == null || status.isBlank() ? null : status, "sup", supplierId, "today", settings.today())), page, size);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row o = db.require("Purchase order", """
                SELECT o.*, s.name AS supplier_name, s.code AS supplier_code, s.email AS supplier_email, s.phone AS supplier_phone, s.address_line AS supplier_address,
                       s.city AS supplier_city, s.state AS supplier_state, s.payment_terms_days, w.name AS warehouse_name, w.kind AS warehouse_kind,
                       b.name AS branch_name, b.address_line AS branch_address,
                       u.full_name AS created_by_name, a.full_name AS approved_by_name
                  FROM purchase_orders o JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id
                  JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id JOIN branches b ON b.tenant_id = o.tenant_id AND b.id = o.branch_id
                  LEFT JOIN users u ON u.tenant_id = o.tenant_id AND u.id = o.created_by LEFT JOIN users a ON a.tenant_id = o.tenant_id AND a.id = o.approved_by
                 WHERE o.tenant_id = :tenantId AND o.id = :id""", map("id", id));
        if ("WAREHOUSE".equals(o.str("warehouseKind")) && !com.inventrypro.inventory.Locations.seesWarehouses()) throw ApiException.notFound("Purchase order");
        Principals.requireBranch(o.lng("branchId"));
        o.with("lines", new ArrayList<>(orderLines(id).values()));
        o.with("receipts", db.list("""
                SELECT g.id, g.grn_no, g.received_on, g.delivery_note_no, g.total_cost, u.full_name AS created_by_name FROM goods_receipts g
                  LEFT JOIN users u ON u.tenant_id = g.tenant_id AND u.id = g.created_by WHERE g.tenant_id = :tenantId AND g.order_id = :id ORDER BY g.id""", map("id", id)));
        o.with("bills", db.list("""
                SELECT b.id, b.bill_no, b.supplier_invoice_no, b.invoice_date, b.due_date, b.net_total, b.tax_total, b.total, b.variance_total,
                       COALESCE(i.open_amount, 0) AS balance
                  FROM supplier_invoices b LEFT JOIN open_items i ON i.tenant_id = b.tenant_id AND i.party_type = 'SUPPLIER' AND i.doc_type = 'SUPPLIER_BILL' AND i.doc_id = b.id
                 WHERE b.tenant_id = :tenantId AND b.order_id = :id ORDER BY b.id""", map("id", id)));
        o.with("organisation", sales.organisationHeader());
        return o;
    }

    private Row lock(long id) {
        return db.require("Purchase order", """
                SELECT o.*, s.name AS supplier_name FROM purchase_orders o JOIN suppliers s ON s.tenant_id = o.tenant_id AND s.id = o.supplier_id
                 WHERE o.tenant_id = :tenantId AND o.id = :id FOR UPDATE OF o""", map("id", id));
    }

    private Map<Long, Row> orderLines(long orderId) {
        return db.list("""
                SELECT l.*, p.name AS product_name, p.sku, p.barcode, p.is_stocked, p.track_batch, u.code AS unit_code, u.allows_fraction
                  FROM purchase_order_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units u ON u.tenant_id = l.tenant_id AND u.id = l.unit_id
                 WHERE l.tenant_id = :tenantId AND l.order_id = :id ORDER BY l.line_no""", map("id", orderId))
                .stream().collect(Collectors.toMap(r -> r.lng("id"), Function.identity(), (a, b) -> a, LinkedHashMap::new));
    }

    private static Row line(Map<Long, Row> lines, Long id) {
        Row l = lines.get(id);
        if (l == null) throw ApiException.rule("WRONG_LINE", "That line is not on this order.");
        return l;
    }

    private Map<Long, Row> products(List<Long> ids) {
        Map<Long, Row> found = db.list("""
                SELECT p.id, p.name, p.base_unit_id, p.status, p.track_serial, u.allows_fraction, u.code AS unit_code
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE p.tenant_id = :tenantId AND p.id IN (:ids) AND p.deleted_at IS NULL""", map("ids", ids))
                .stream().collect(Collectors.toMap(r -> r.lng("id"), Function.identity()));
        for (Long id : ids) {
            Row p = found.get(id);
            if (p == null) throw ApiException.notFound("Product");
            if ("ARCHIVED".equals(p.str("status"))) throw ApiException.rule("PRODUCT_ARCHIVED", p.str("name") + " is archived.");
            if (p.bool("trackSerial")) throw ApiException.rule("TRACKED_PRODUCT", p.str("name") + " is tracked by serial number, which this screen does not take.");
        }
        return found;
    }
}
