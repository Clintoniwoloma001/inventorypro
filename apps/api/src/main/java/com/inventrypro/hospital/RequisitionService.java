package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.purchasing.PurchaseService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Buying for the hospital: a department asks, suppliers quote, the hospital's own approval chain decides, and only then is
 * there a purchase order. What is ordered can never cost more than what was approved.
 */
@Service
@RequiredArgsConstructor
public class RequisitionService implements Approvable {
    private static final List<String> EDITABLE = List.of("DRAFT", "RETURNED");

    private final TenantDb db;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final ApprovalService approvals;
    private final PurchaseService purchases;
    private final Staff staff;
    private final AuditService audit;

    public record Line(@NotNull Long productId, @NotNull @DecimalMin("0.0001") BigDecimal quantity, @DecimalMin("0") BigDecimal estimatedPrice, @Size(max = 255) String notes) {}

    public record Form(@NotBlank @Size(max = 200) String title, @NotBlank String category, Long departmentId, @NotNull Long warehouseId, LocalDate neededBy, @NotBlank @Size(max = 500) String reason,
                       @NotEmpty @Size(max = 200) List<@Valid Line> lines) {}

    public record QuoteLine(@NotNull Long requisitionLineId, @NotNull @DecimalMin("0") BigDecimal unitPrice) {}

    public record QuoteForm(@NotNull Long supplierId, @Size(max = 80) String reference, @NotNull LocalDate quotedOn, LocalDate validUntil, @Min(0) @Max(730) Integer deliveryDays,
                            @Size(max = 200) String paymentTerms, @Size(max = 500) String notes, @NotEmpty List<@Valid QuoteLine> lines) {}

    // ------------------------------------------------------------------ raising

    @Transactional
    public DocRef save(Long id, Form f) {
        if (!WorkflowService.CATEGORIES.contains(f.category())) throw ApiException.badRequest("CATEGORY", "Choose a category from the list.");
        Row wh = settings.tradingWarehouse(f.warehouseId());
        Long department = f.departmentId() != null ? f.departmentId() : staff.me().map(e -> e.lng("departmentId")).orElse(null);
        if (department == null) throw ApiException.rule("DEPARTMENT_REQUIRED", "Choose the department this is for.");
        db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", department));
        if (f.neededBy() != null && f.neededBy().isBefore(settings.today())) throw ApiException.rule("NEEDED_BY", "The date it is needed cannot be in the past.");
        Set<Long> seen = new HashSet<>();
        BigDecimal total = Money.ZERO;
        for (Line l : f.lines()) {
            Row p = db.require("Item", "SELECT p.name, p.status, u.allows_fraction, u.code AS unit_code FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id WHERE p.tenant_id = :tenantId AND p.id = :id AND p.deleted_at IS NULL",
                    map("id", l.productId()));
            if (!seen.add(l.productId())) throw ApiException.rule("DUPLICATE_LINE", p.str("name") + " is listed twice.");
            StoreService.quantity(p, l.quantity(), false);
            total = total.add(Money.times(l.estimatedPrice() == null ? BigDecimal.ZERO : l.estimatedPrice(), l.quantity()));
        }
        Map<String, Object> c = map("branch_id", wh.lng("branchId"), "needed_by", f.neededBy(), "reason", f.reason().trim(), "department_id", department, "warehouse_id", f.warehouseId(), "category", f.category(),
                "title", f.title().trim(), "estimated_total", total);
        String no;
        if (id == null) {
            no = numbers.next(DocType.REQUISITION);
            c.put("requisition_no", no);
            c.put("status", "DRAFT");
            id = db.insertDoc("purchase_requisitions", c);
            lines(id, f.lines());
        } else {
            Row old = lock(id);
            own(old);
            if (!EDITABLE.contains(old.str("status"))) throw ApiException.conflict("NOT_EDITABLE", "A requisition can only be changed before it is submitted or after it is returned.");
            no = old.str("requisitionNo");
            c.put("id", id);
            c.put("now", Clock.now());
            db.update("""
                    UPDATE purchase_requisitions SET branch_id = :branch_id, needed_by = :needed_by, reason = :reason, department_id = :department_id, warehouse_id = :warehouse_id, category = :category, title = :title,
                           estimated_total = :estimated_total, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c);
            List<Row> before = db.list("SELECT id, product_id, quantity FROM purchase_requisition_lines WHERE tenant_id = :tenantId AND requisition_id = :id", map("id", id));
            boolean same = before.size() == f.lines().size() && f.lines().stream().allMatch(l -> before.stream().anyMatch(b -> b.lng("productId").equals(l.productId()) && b.dec("quantity").compareTo(l.quantity()) == 0));
            if (same) {
                for (Line l : f.lines()) db.update("UPDATE purchase_requisition_lines SET estimated_price = :p, notes = :n WHERE tenant_id = :tenantId AND requisition_id = :id AND product_id = :product",
                        map("p", l.estimatedPrice(), "n", l.notes(), "id", id, "product", l.productId()));
            } else {
                // Quotations were for the old items and quantities, so they no longer answer the question.
                long dropped = db.count("SELECT COUNT(*) FROM supplier_quotations WHERE tenant_id = :tenantId AND requisition_id = :id", map("id", id));
                db.update("UPDATE purchase_requisitions SET quotation_id = NULL, supplier_id = NULL, quotation_reason = NULL WHERE tenant_id = :tenantId AND id = :id", map("id", id));
                db.update("DELETE FROM supplier_quotation_lines WHERE tenant_id = :tenantId AND quotation_id IN (SELECT id FROM supplier_quotations WHERE tenant_id = :tenantId AND requisition_id = :id)", map("id", id));
                db.update("DELETE FROM supplier_quotations WHERE tenant_id = :tenantId AND requisition_id = :id", map("id", id));
                db.update("DELETE FROM purchase_requisition_lines WHERE tenant_id = :tenantId AND requisition_id = :id", map("id", id));
                lines(id, f.lines());
                if (dropped > 0) audit.record("QUOTATIONS_CLEARED", "REQUISITION", id, "The items of " + no + " changed, so " + dropped + " quotation(s) were removed", wh.lng("branchId"), null);
            }
        }
        audit.record("REQUISITION_SAVED", "REQUISITION", id, "Saved requisition " + no + ": " + f.title().trim() + ", estimated " + LossPrevention.naira(total), wh.lng("branchId"), null);
        return new DocRef(id, no);
    }

    private void lines(long id, List<Line> lines) {
        for (Line l : lines) {
            db.update("""
                    INSERT INTO purchase_requisition_lines (tenant_id, requisition_id, product_id, unit_id, quantity, notes, estimated_price)
                    SELECT p.tenant_id, :r, p.id, p.base_unit_id, :q, :n, :e FROM products p WHERE p.tenant_id = :tenantId AND p.id = :p""",
                    map("r", id, "q", Money.qty(l.quantity()), "n", l.notes(), "e", l.estimatedPrice(), "p", l.productId()));
        }
    }

    private Row lock(long id) {
        return db.require("Requisition", "SELECT * FROM purchase_requisitions WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    private static void own(Row r) {
        if (!Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_PERMITTED", "Only the person who raised the requisition can do that.");
    }

    /** What the approvers are asked to approve: the chosen quotation, or the estimate. */
    private BigDecimal amount(Row r) {
        if (r.lng("quotationId") == null) return r.get("estimatedTotal") == null ? Money.ZERO : r.dec("estimatedTotal");
        return db.require("Quotation", "SELECT total FROM supplier_quotations WHERE tenant_id = :tenantId AND id = :id", map("id", r.lng("quotationId"))).dec("total");
    }

    @Transactional
    public void submit(long id) {
        Row r = lock(id);
        own(r);
        if (!EDITABLE.contains(r.str("status"))) throw ApiException.conflict("ALREADY_SUBMITTED", r.str("requisitionNo") + " has already been submitted.");
        BigDecimal amount = amount(r);
        long unpriced = r.lng("quotationId") != null ? 0 : db.count("SELECT COUNT(*) FROM purchase_requisition_lines WHERE tenant_id = :tenantId AND requisition_id = :id AND COALESCE(estimated_price, 0) = 0", map("id", id));
        // The amount decides who must approve, so an item without a price would slip past the thresholds.
        if (amount.signum() <= 0 || unpriced > 0) throw ApiException.rule("PRICE_REQUIRED", "Enter an estimated price for every item, or choose a quotation, before submitting.");
        db.update("UPDATE purchase_requisitions SET status = 'SUBMITTED', decided_by = NULL, decided_at = NULL, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        audit.record("REQUISITION_SUBMITTED", "REQUISITION", id, "Submitted " + r.str("requisitionNo") + " for approval, " + LossPrevention.naira(amount), r.lng("branchId"), null);
        approvals.submit(new ApprovalService.Submission("REQUISITION", id, r.str("requisitionNo"), r.str("title"), r.str("category"), amount, r.lng("departmentId"), r.lng("branchId")));
    }

    @Transactional
    public void cancel(long id, String reason) {
        Row r = lock(id);
        if (!Principals.can("hospital.quotations.manage") || !"APPROVED".equals(r.str("status"))) own(r);
        if (!List.of("DRAFT", "RETURNED", "SUBMITTED", "APPROVED").contains(r.str("status"))) throw ApiException.conflict("NOT_CANCELLABLE", "This requisition can no longer be cancelled.");
        approvals.cancel("REQUISITION", id, reason);
        status(id, "CANCELLED");
        audit.record("REQUISITION_CANCELLED", "REQUISITION", id, "Cancelled " + r.str("requisitionNo") + ": " + reason, r.lng("branchId"), null);
    }

    private void status(long id, String s) {
        db.update("UPDATE purchase_requisitions SET status = :s, decided_by = :u, decided_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", s, "u", Principals.userIdOrNull(), "now", Clock.now(), "id", id));
    }

    // ------------------------------------------------------------------ quotations

    @Transactional
    public long quote(long id, QuoteForm f) {
        Row r = lock(id);
        if (!List.of("DRAFT", "RETURNED", "SUBMITTED", "APPROVED").contains(r.str("status"))) throw ApiException.conflict("CLOSED", "Quotations can no longer be added to " + r.str("requisitionNo") + ".");
        Row s = db.require("Supplier", "SELECT id, name, status FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", f.supplierId()));
        if (!"ACTIVE".equals(s.str("status"))) throw ApiException.rule("SUPPLIER_INACTIVE", s.str("name") + " is not active.");
        if (f.validUntil() != null && f.validUntil().isBefore(f.quotedOn())) throw ApiException.rule("DATES", "The quotation cannot expire before it was given.");
        List<Row> lines = db.list("SELECT id, quantity FROM purchase_requisition_lines WHERE tenant_id = :tenantId AND requisition_id = :id", map("id", id));
        if (f.lines().size() != lines.size() || !f.lines().stream().map(QuoteLine::requisitionLineId).collect(java.util.stream.Collectors.toSet()).equals(lines.stream().map(l -> l.lng("id")).collect(java.util.stream.Collectors.toSet()))) {
            throw ApiException.rule("QUOTE_EVERY_ITEM", "Enter this supplier's price for every item, so that quotations can be compared.");
        }
        BigDecimal total = Money.ZERO;
        for (QuoteLine l : f.lines()) total = total.add(Money.times(l.unitPrice(), lines.stream().filter(x -> x.lng("id").equals(l.requisitionLineId())).findFirst().orElseThrow().dec("quantity")));
        Row old = db.one("SELECT id FROM supplier_quotations WHERE tenant_id = :tenantId AND requisition_id = :r AND supplier_id = :s", map("r", id, "s", f.supplierId())).orElse(null);
        Map<String, Object> c = map("reference", f.reference(), "quoted_on", f.quotedOn(), "valid_until", f.validUntil(), "delivery_days", f.deliveryDays(), "payment_terms", f.paymentTerms(), "notes", f.notes(), "total", total);
        long q;
        if (old == null) {
            c.put("requisition_id", id);
            c.put("supplier_id", f.supplierId());
            q = db.insertDoc("supplier_quotations", c);
        } else {
            q = old.lng("id");
            // The chosen quotation is what approvers are looking at, so its price is fixed once submitted.
            if (Objects.equals(r.lng("quotationId"), q) && !EDITABLE.contains(r.str("status"))) throw ApiException.conflict("QUOTATION_CHOSEN", "This quotation was chosen and submitted, so it can no longer change.");
            c.put("id", q);
            c.put("now", Clock.now());
            db.update("""
                    UPDATE supplier_quotations SET reference = :reference, quoted_on = :quoted_on, valid_until = :valid_until, delivery_days = :delivery_days, payment_terms = :payment_terms, notes = :notes,
                           total = :total, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c);
            db.update("DELETE FROM supplier_quotation_lines WHERE tenant_id = :tenantId AND quotation_id = :q", map("q", q));
        }
        for (QuoteLine l : f.lines()) db.insert("supplier_quotation_lines", map("quotation_id", q, "requisition_line_id", l.requisitionLineId(), "unit_price", Money.of(l.unitPrice())));
        audit.record("QUOTATION_RECORDED", "REQUISITION", id, "Recorded " + s.str("name") + "'s quotation of " + LossPrevention.naira(total) + " for " + r.str("requisitionNo"), r.lng("branchId"), null);
        return q;
    }

    /** Chooses the winning quotation. Taking a dearer one than the cheapest needs a reason, which stays on the record. */
    @Transactional
    public void choose(long id, long quotationId, String reason) {
        Row r = lock(id);
        if (!List.of("DRAFT", "RETURNED", "SUBMITTED", "APPROVED").contains(r.str("status"))) throw ApiException.conflict("CLOSED", "The supplier of " + r.str("requisitionNo") + " can no longer change.");
        Row q = db.require("Quotation", """
                SELECT q.*, s.name AS supplier_name, (SELECT MIN(x.total) FROM supplier_quotations x WHERE x.tenant_id = q.tenant_id AND x.requisition_id = q.requisition_id) AS cheapest
                  FROM supplier_quotations q JOIN suppliers s ON s.tenant_id = q.tenant_id AND s.id = q.supplier_id WHERE q.tenant_id = :tenantId AND q.id = :q AND q.requisition_id = :r""", map("q", quotationId, "r", id));
        if (q.get("validUntil") != null && q.date("validUntil").isBefore(settings.today())) throw ApiException.rule("QUOTATION_EXPIRED", q.str("supplierName") + "'s quotation expired on " + q.date("validUntil") + ". Ask for a new one.");
        boolean dearer = q.dec("total").compareTo(q.dec("cheapest")) > 0;
        if (dearer && (reason == null || reason.trim().length() < 5)) throw ApiException.rule("QUOTATION_REASON", "This is not the cheapest quotation. Say why it was chosen.");
        if (!EDITABLE.contains(r.str("status"))) limit(r, q.dec("total"));
        db.update("UPDATE purchase_requisitions SET quotation_id = :q, supplier_id = :s, quotation_reason = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("q", quotationId, "s", q.lng("supplierId"), "n", dearer ? reason.trim() : null, "now", Clock.now(), "id", id));
        audit.record("QUOTATION_CHOSEN", "REQUISITION", id, "Chose " + q.str("supplierName") + " at " + LossPrevention.naira(q.dec("total")) + " for " + r.str("requisitionNo") + (dearer ? " over a cheaper quotation: " + reason.trim() : ""), r.lng("branchId"), null);
    }

    private void limit(Row r, BigDecimal total) {
        BigDecimal approved = db.require("Approval request", "SELECT amount FROM approval_requests WHERE tenant_id = :tenantId AND document_type = 'REQUISITION' AND document_id = :d", map("d", r.lng("id"))).dec("amount");
        if (total.compareTo(approved) > 0) {
            throw ApiException.rule("ABOVE_APPROVED", "This costs " + LossPrevention.naira(total) + " but " + LossPrevention.naira(approved) + " was put forward for approval. Raise a new requisition for the higher amount.");
        }
    }

    // ------------------------------------------------------------------ the approval's outcome

    @Override
    public String type() {
        return "REQUISITION";
    }

    @Override
    public String link(long id) {
        return "/hospital/procurement?view=" + id;
    }

    @Override
    public void approved(long id) {
        status(id, "APPROVED");
        Row r = lock(id);
        // With a supplier already chosen there is nothing left to decide; otherwise procurement chooses one within this amount.
        if (r.lng("quotationId") != null && orderable(r) == null) order(r, null);
    }

    @Override
    public void rejected(long id) {
        status(id, "REJECTED");
    }

    @Override
    public void returned(long id) {
        status(id, "RETURNED");
    }

    /** Why the chosen quotation cannot be ordered as it stands, or null. */
    private String orderable(Row r) {
        Row q = db.require("Quotation", "SELECT q.valid_until, s.status, s.name FROM supplier_quotations q JOIN suppliers s ON s.tenant_id = q.tenant_id AND s.id = q.supplier_id WHERE q.tenant_id = :tenantId AND q.id = :id", map("id", r.lng("quotationId")));
        if (!"ACTIVE".equals(q.str("status"))) return q.str("name") + " is no longer an active supplier. Choose another quotation.";
        if (q.get("validUntil") != null && q.date("validUntil").isBefore(settings.today())) return q.str("name") + "'s quotation has expired. Record a new one.";
        return null;
    }

    /** Places the order for an approved requisition whose supplier was chosen afterwards, or whose first order was cancelled. */
    @Transactional
    public DocRef placeOrder(long id, LocalDate expected) {
        Row r = lock(id);
        if (!List.of("APPROVED", "ORDERED").contains(r.str("status"))) throw ApiException.rule("NOT_APPROVED", r.str("requisitionNo") + " has not completed its approval chain.");
        if (db.count("SELECT COUNT(*) FROM purchase_orders WHERE tenant_id = :tenantId AND requisition_id = :r AND status <> 'CANCELLED'", map("r", id)) > 0) throw ApiException.conflict("ALREADY_ORDERED", "This requisition has already been ordered.");
        if (r.lng("quotationId") == null) throw ApiException.rule("SUPPLIER_REQUIRED", "Record and choose a quotation first.");
        String no = orderable(r);
        if (no != null) throw ApiException.rule("NOT_ORDERABLE", no);
        return order(r, expected);
    }

    private DocRef order(Row r, LocalDate expected) {
        Row q = db.require("Quotation", "SELECT * FROM supplier_quotations WHERE tenant_id = :tenantId AND id = :id", map("id", r.lng("quotationId")));
        limit(r, q.dec("total"));
        LocalDate today = settings.today();
        List<PurchaseService.OrderLine> lines = db.list("""
                SELECT l.product_id, l.quantity, x.unit_price FROM purchase_requisition_lines l JOIN supplier_quotation_lines x ON x.tenant_id = l.tenant_id AND x.requisition_line_id = l.id AND x.quotation_id = :q
                 WHERE l.tenant_id = :tenantId AND l.requisition_id = :r ORDER BY l.id""", map("q", q.lng("id"), "r", r.lng("id"))).stream().map(l -> new PurchaseService.OrderLine(l.lng("productId"), l.dec("quantity"), l.dec("unitPrice"), null)).toList();
        DocRef po = purchases.createApproved(new PurchaseService.OrderRequest(q.lng("supplierId"), r.lng("warehouseId"), today,
                expected != null ? expected : q.get("deliveryDays") != null ? today.plusDays(q.integer("deliveryDays")) : r.date("neededBy") != null && !r.date("neededBy").isBefore(today) ? r.date("neededBy") : null,
                lines, "Requisition " + r.str("requisitionNo") + (q.str("reference") == null ? "" : ", quotation " + q.str("reference")), true), r.lng("id"));
        db.update("UPDATE purchase_requisitions SET status = 'ORDERED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", r.lng("id")));
        audit.record("REQUISITION_ORDERED", "REQUISITION", r.lng("id"), "Created purchase order " + po.number() + " from " + r.str("requisitionNo"), r.lng("branchId"), null);
        return po;
    }

    // ------------------------------------------------------------------ reading

    /** The whole hospital's for procurement; otherwise the reader's own and those of departments they lead. */
    private String scope(Map<String, Object> p) {
        if (Principals.can("hospital.procurement.view_all")) return "";
        p.put("me", Principals.userIdOrNull() == null ? 0 : Principals.userIdOrNull());
        return " AND (r.created_by = :me OR EXISTS (SELECT 1 FROM departments hd JOIN employees he ON he.tenant_id = hd.tenant_id AND he.id = hd.head_employee_id WHERE hd.tenant_id = r.tenant_id AND hd.id = r.department_id AND he.user_id = :me)"
                + " OR EXISTS (SELECT 1 FROM approval_requests ar JOIN approval_actions aa ON aa.tenant_id = ar.tenant_id AND aa.request_id = ar.id WHERE ar.tenant_id = r.tenant_id AND ar.document_type = 'REQUISITION' AND ar.document_id = r.id AND aa.user_id = :me))";
    }

    @Transactional(readOnly = true)
    public PageResult list(String q, String status, String category, Long departmentId, boolean mine, int page, int size) {
        Map<String, Object> p = map("like", q == null || q.isBlank() ? null : "%" + q.trim() + "%", "s", status == null || status.isBlank() ? null : status, "c", category == null || category.isBlank() ? null : category, "d", departmentId,
                "mine", mine ? Objects.requireNonNullElse(Principals.userIdOrNull(), 0L) : null);
        return db.page("""
                r.id, r.requisition_no, r.title, r.category, r.status, r.needed_by, r.estimated_total, r.created_at, r.created_by, d.name AS department_name, u.full_name AS requester_name, sp.name AS supplier_name,
                a.id AS approval_id, a.amount, st.name AS stage_name, (SELECT COUNT(*) FROM supplier_quotations x WHERE x.tenant_id = r.tenant_id AND x.requisition_id = r.id) AS quotations""", """
                \nFROM purchase_requisitions r LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by
                  LEFT JOIN suppliers sp ON sp.tenant_id = r.tenant_id AND sp.id = r.supplier_id LEFT JOIN approval_requests a ON a.tenant_id = r.tenant_id AND a.document_type = 'REQUISITION' AND a.document_id = r.id
                  LEFT JOIN approval_request_stages st ON st.tenant_id = a.tenant_id AND st.request_id = a.id AND st.status = 'ACTIVE'
                 WHERE r.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR r.requisition_no ILIKE :like OR r.title ILIKE :like) AND (CAST(:s AS text) IS NULL OR r.status = :s)
                   AND (CAST(:c AS text) IS NULL OR r.category = :c) AND (CAST(:d AS bigint) IS NULL OR r.department_id = :d) AND (CAST(:mine AS bigint) IS NULL OR r.created_by = :mine)""" + scope(p) + BranchScope.clause("r.branch_id"),
                "r.id DESC", BranchScope.params(p), page, size);
    }

    @Transactional
    public Row get(long id) {
        Row r = db.require("Requisition", """
                SELECT r.id, r.requisition_no, r.title, r.category, r.status, r.reason, r.needed_by, r.estimated_total, r.department_id, r.warehouse_id, r.branch_id, r.supplier_id, r.quotation_id, r.quotation_reason, r.created_by, r.created_at,
                       d.name AS department_name, w.name AS warehouse_name, u.full_name AS requester_name, sp.name AS supplier_name
                  FROM purchase_requisitions r LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id LEFT JOIN warehouses w ON w.tenant_id = r.tenant_id AND w.id = r.warehouse_id
                  LEFT JOIN users u ON u.tenant_id = r.tenant_id AND u.id = r.created_by LEFT JOIN suppliers sp ON sp.tenant_id = r.tenant_id AND sp.id = r.supplier_id
                 WHERE r.tenant_id = :tenantId AND r.id = :id""", map("id", id));
        Map<String, Object> p = map("id", id);
        boolean listed = db.count("SELECT COUNT(*) FROM purchase_requisitions r WHERE r.tenant_id = :tenantId AND r.id = :id" + scope(p) + BranchScope.clause("r.branch_id"), BranchScope.params(p)) > 0;
        Long approval = approvals.requestId("REQUISITION", id);
        // An approver may open what they are asked to approve, even outside their own department.
        if (approval != null) {
            try {
                r.put("approval", approvals.view(approval));
                listed = true;
            } catch (ApiException e) {
                if (!listed) throw ApiException.notFound("Requisition");
            }
        }
        if (!listed) throw ApiException.notFound("Requisition");
        r.put("lines", db.list("""
                SELECT l.id, l.product_id, p.name AS product_name, p.sku, un.code AS unit_code, l.quantity, l.estimated_price, l.notes,
                       COALESCE((SELECT SUM(b.quantity) FROM stock_balances b WHERE b.tenant_id = l.tenant_id AND b.product_id = l.product_id), 0) AS in_stock
                  FROM purchase_requisition_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units un ON un.tenant_id = l.tenant_id AND un.id = l.unit_id
                 WHERE l.tenant_id = :tenantId AND l.requisition_id = :id ORDER BY l.id""", map("id", id)));
        List<Row> quotes = db.list("""
                SELECT q.id, q.supplier_id, s.name AS supplier_name, q.reference, q.quoted_on, q.valid_until, q.delivery_days, q.payment_terms, q.total, q.notes FROM supplier_quotations q
                  JOIN suppliers s ON s.tenant_id = q.tenant_id AND s.id = q.supplier_id WHERE q.tenant_id = :tenantId AND q.requisition_id = :id ORDER BY q.total, q.id""", map("id", id));
        for (Row q : quotes) q.put("lines", db.list("SELECT requisition_line_id, unit_price FROM supplier_quotation_lines WHERE tenant_id = :tenantId AND quotation_id = :q", map("q", q.lng("id"))));
        r.put("quotations", quotes);
        r.put("orders", db.list("SELECT id, order_no, status, total, expected_date FROM purchase_orders WHERE tenant_id = :tenantId AND requisition_id = :id ORDER BY id", map("id", id)));
        boolean own = Objects.equals(r.lng("createdBy"), Principals.userIdOrNull());
        r.put("own", own);
        return r;
    }
}
