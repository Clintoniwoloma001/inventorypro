package com.inventrypro.hospital.money;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.accounting.Journal;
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
import com.inventrypro.hospital.DispensingService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What patients are charged and what they pay. A bill names the things done for the patient that it charges for, each of them
 * once, and never moves stock: dispensing already did. Bills are never edited; a wrong one is cancelled and made again.
 */
@Service
@RequiredArgsConstructor
public class PatientBillingService {
    private final TenantDb db;
    private final Numbers numbers;
    private final PostingService posting;
    private final MoneyAccountService accounts;
    private final OrgSettings settings;
    private final DispensingService dispensing;
    private final Staff staff;
    private final AuditService audit;

    /** Leave {@code unitPrice} out to charge the usual price. Another price, like a discount, needs its own permission. */
    public record BillLine(Long productId, Long serviceId, @Pattern(regexp = "DISPENSED|LAB|ORDER|PROCEDURE|VISIT|STAY|BLOOD") String sourceType, Long sourceId, @Size(max = 200) String description,
                           @NotNull @DecimalMin("0.0001") BigDecimal quantity, @DecimalMin("0") BigDecimal unitPrice) {}

    public record PayForm(@NotNull @DecimalMin("0.01") BigDecimal amount, @NotNull @Pattern(regexp = "CASH|BANK_TRANSFER|CARD|CHEQUE") String method, Long moneyAccountId, @DecimalMin("0") BigDecimal tendered, @Size(max = 100) String reference) {}

    public record BillForm(@NotNull Long patientId, @NotEmpty @Size(max = 100) List<@Valid BillLine> lines, @DecimalMin("0") BigDecimal discount, @Size(max = 300) String discountReason, @Pattern(regexp = "PATIENT|HMO|COMPANY") String payer,
                           @Size(max = 160) String payerName, @Size(max = 80) String authorisation, LocalDate dueOn, @Size(max = 500) String notes, @Valid PayForm payment, Long hmoId) {
        public BillForm(Long patientId, List<BillLine> lines, BigDecimal discount, String discountReason, String payer, String payerName, String authorisation, LocalDate dueOn, String notes, PayForm payment) {
            this(patientId, lines, discount, discountReason, payer, payerName, authorisation, dueOn, notes, payment, null);
        }
    }

    /** Dispensing at the counter and charging for it, as one act. {@code prices} are by item; what is left out is at its usual price. */
    public record CheckoutForm(@NotNull @Valid DispensingService.PatientForm dispense, Map<Long, BigDecimal> prices, @Size(max = 50) List<@Valid BillLine> services, @DecimalMin("0") BigDecimal discount, @Size(max = 300) String discountReason,
                               @Pattern(regexp = "PATIENT|HMO|COMPANY") String payer, @Size(max = 160) String payerName, @Size(max = 80) String authorisation, @Valid PayForm payment, Long hmoId) {}

    public record PriceForm(@NotNull @Pattern(regexp = "CONSULTATION|LAB_TEST|IMAGING|PROCEDURE|BED|NURSING|OTHER") String kind, @NotBlank @Size(max = 180) String name, @NotNull @DecimalMin("0") BigDecimal price, Long labTestId, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    // ------------------------------------------------------------------ prices

    @Transactional(readOnly = true)
    public List<Row> prices(boolean all) {
        return db.list("SELECT s.id, s.kind, s.name, s.price, s.lab_test_id, s.status FROM service_prices s WHERE s.tenant_id = :tenantId" + (all ? "" : " AND s.status = 'ACTIVE'") + " ORDER BY s.kind, s.name");
    }

    @Transactional
    public long savePrice(Long id, PriceForm f) {
        if (f.labTestId() != null) db.require("Test", "SELECT id FROM lab_tests WHERE tenant_id = :tenantId AND id = :id", map("id", f.labTestId()));
        Map<String, Object> c = map("kind", f.kind(), "name", f.name().trim(), "price", Money.of(f.price()), "lab_test_id", f.labTestId(), "status", f.status() == null ? "ACTIVE" : f.status());
        Row before = id == null ? null : db.require("Price", "SELECT name, price, status FROM service_prices WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        try {
            if (id == null) id = db.insertDoc("service_prices", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.update("UPDATE service_prices SET kind = :kind, name = :name, price = :price, lab_test_id = :lab_test_id, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PRICE_EXISTS", "There is already a price for this. Change that one.");
        }
        audit.record("SERVICE_PRICE", "PRICE", id, staff.actor() + " set " + f.name().trim() + " to " + Money.of(f.price()) + (before == null ? "" : " (was " + before.dec("price") + ")"), null, before == null ? null : map("before", before));
        return id;
    }

    // ------------------------------------------------------------------ what has not been billed

    /**
     * Everything done for patients that no bill charges for, at its usual price: medicines dispensed and not returned, tests, scans
     * and procedures. Without a patient, across the hospital: money that would otherwise be lost.
     */
    @Transactional(readOnly = true)
    public List<Row> unbilled(Long patientId, LocalDate from, LocalDate to) {
        return db.list("""
                \nSELECT z.*, p.full_name AS patient_name, p.patient_no FROM (
                  SELECT 'DISPENSED' AS source_type, l.id AS source_id, l.patient_id, d.created_at AS at, l.product_name AS description, x.barcode AS code, l.unit_code, l.product_id, CAST(NULL AS bigint) AS service_id,
                         l.quantity - COALESCE((SELECT SUM(r.quantity) FROM dispensing_lines r WHERE r.tenant_id = l.tenant_id AND r.original_line_id = l.id), 0) AS quantity, NULLIF(x.selling_price, 0) AS price, d.dispense_no AS reference
                    FROM dispensing_lines l JOIN dispensings d ON d.tenant_id = l.tenant_id AND d.id = l.dispensing_id JOIN products x ON x.tenant_id = l.tenant_id AND x.id = l.product_id
                   WHERE l.tenant_id = :tenantId AND d.kind = 'PATIENT' AND l.patient_id IS NOT NULL
                  UNION ALL SELECT 'LAB', i.id, i.patient_id, i.created_at, i.test_name, NULL, NULL, NULL, s.id, 1, s.price, o.order_no FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                    LEFT JOIN service_prices s ON s.tenant_id = i.tenant_id AND s.status = 'ACTIVE' AND s.kind = 'LAB_TEST' AND (s.lab_test_id = i.test_id OR lower(s.name) = lower(i.test_name)) WHERE i.tenant_id = :tenantId AND i.status NOT IN ('CANCELLED','REJECTED')
                  UNION ALL SELECT 'ORDER', o.id, o.patient_id, o.ordered_at, o.title, NULL, NULL, NULL, s.id, 1, s.price, o.order_no FROM clinical_orders o
                    LEFT JOIN service_prices s ON s.tenant_id = o.tenant_id AND s.status = 'ACTIVE' AND s.kind IN ('IMAGING','PROCEDURE','OTHER') AND lower(s.name) = lower(o.title) WHERE o.tenant_id = :tenantId AND o.kind = 'IMAGING' AND o.status NOT IN ('CANCELLED','REJECTED')
                  UNION ALL SELECT 'PROCEDURE', r.id, r.patient_id, COALESCE(r.started_at, r.created_at), r.name, NULL, NULL, NULL, s.id, 1, s.price, r.procedure_no FROM procedures r
                    LEFT JOIN service_prices s ON s.tenant_id = r.tenant_id AND s.status = 'ACTIVE' AND s.kind = 'PROCEDURE' AND lower(s.name) = lower(r.name) WHERE r.tenant_id = :tenantId AND r.status IN ('IN_THEATRE','RECOVERY','COMPLETED')
                  UNION ALL SELECT 'BLOOD', i.id, i.patient_id, i.started_at, 'Blood transfusion, unit ' || u.unit_no, NULL, NULL, NULL, s.id, 1, s.price, q.request_no FROM blood_issues i JOIN blood_units u ON u.tenant_id = i.tenant_id AND u.id = i.unit_id JOIN blood_requests q ON q.tenant_id = i.tenant_id AND q.id = i.request_id
                    LEFT JOIN service_prices s ON s.tenant_id = i.tenant_id AND s.status = 'ACTIVE' AND lower(s.name) = 'blood transfusion' WHERE i.tenant_id = :tenantId AND i.started_at IS NOT NULL
                  UNION ALL SELECT 'VISIT', e.id, e.patient_id, e.started_at, 'Consultation' || COALESCE(' with ' || c.full_name, ''), NULL, NULL, NULL, s.id, 1, s.price, e.encounter_no FROM encounters e LEFT JOIN employees c ON c.tenant_id = e.tenant_id AND c.id = e.clinician_id
                    JOIN (SELECT CASE WHEN COUNT(*) = 1 THEN MAX(id) END AS id, CASE WHEN COUNT(*) = 1 THEN MAX(price) END AS price, COUNT(*) AS n FROM service_prices WHERE tenant_id = :tenantId AND kind = 'CONSULTATION' AND status = 'ACTIVE') s ON s.n > 0
                   WHERE e.tenant_id = :tenantId AND e.started_at IS NOT NULL AND e.status <> 'CANCELLED' AND e.arrival <> 'INPATIENT'
                     AND NOT EXISTS (SELECT 1 FROM patient_bill_lines b JOIN patient_bills h ON h.tenant_id = b.tenant_id AND h.id = b.bill_id JOIN service_prices k ON k.tenant_id = b.tenant_id AND k.id = b.service_id AND k.kind = 'CONSULTATION'
                                      WHERE b.tenant_id = e.tenant_id AND b.active AND b.source_type IS NULL AND h.patient_id = e.patient_id AND h.billed_on BETWEEN CAST((CAST(COALESCE(e.arrived_at, e.started_at) AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) AND CAST((CAST(e.started_at AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) + 1)
                  UNION ALL SELECT 'STAY', a.id, a.patient_id, COALESCE(a.discharged_at, :now), 'Ward bed by the day, ' || w.name, NULL, NULL, NULL, s.id,
                         GREATEST(1, CAST((CAST(COALESCE(a.discharged_at, :now) AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) - CAST((CAST(a.admitted_at AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date)) - COALESCE((SELECT SUM(b.quantity) FROM patient_bill_lines b WHERE b.tenant_id = a.tenant_id AND b.active AND b.source_type = 'STAY' AND b.source_id = a.id), 0), s.price, a.admission_no
                    FROM admissions a JOIN wards w ON w.tenant_id = a.tenant_id AND w.id = a.ward_id
                    CROSS JOIN LATERAL (SELECT COUNT(*) AS n, CASE WHEN COUNT(*) FILTER (WHERE own) = 1 THEN MAX(id) FILTER (WHERE own) WHEN COUNT(*) = 1 THEN MAX(id) END AS id, CASE WHEN COUNT(*) FILTER (WHERE own) = 1 THEN MAX(price) FILTER (WHERE own) WHEN COUNT(*) = 1 THEN MAX(price) END AS price
                                          FROM (SELECT id, price, lower(name) LIKE '%' || lower(w.name) || '%' AS own FROM service_prices WHERE tenant_id = a.tenant_id AND kind = 'BED' AND status = 'ACTIVE') k) s
                   WHERE a.tenant_id = :tenantId AND a.status <> 'CANCELLED' AND s.n > 0
                ) z JOIN patients p ON p.tenant_id = :tenantId AND p.id = z.patient_id
                 WHERE z.quantity > 0 AND (CAST(:p AS bigint) IS NULL OR z.patient_id = :p) AND (CAST(:from AS date) IS NULL OR CAST((CAST(z.at AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) >= :from) AND (CAST(:to AS date) IS NULL OR CAST((CAST(z.at AS timestamp) AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date) <= :to)
                   AND NOT EXISTS (SELECT 1 FROM patient_bill_lines b WHERE b.tenant_id = :tenantId AND b.active AND z.source_type <> 'STAY' AND b.source_type = z.source_type AND b.source_id = z.source_id)
                 ORDER BY z.at DESC, z.source_id DESC LIMIT 1000""", map("p", patientId, "from", from, "to", to, "now", Clock.now(), "zone", settings.current().getTimezone()));
    }

    // ------------------------------------------------------------------ making a bill

    private record Ready(BillLine line, String description, String code, String unit, BigDecimal list, BigDecimal price, BigDecimal amount) {}

    @Transactional
    public DocRef bill(BillForm f) {
        // The patient's row is held so that two desks cannot charge for the same thing at once.
        Row patient = db.require("Patient", "SELECT id, patient_no, full_name, status FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if ("DUPLICATE".equals(patient.str("status"))) throw ApiException.rule("DUPLICATE_RECORD", "This record was marked as a duplicate. Bill the patient's main record.");
        String payer = f.payer() == null ? "PATIENT" : f.payer();
        Row cover = null;
        Map<String, Row> agreed = new HashMap<>();
        if (f.hmoId() != null) {
            if (!"HMO".equals(payer)) throw ApiException.rule("PAYER_REQUIRED", "Choose HMO as the payer.");
            cover = db.one("SELECT c.member_no, h.name FROM patient_covers c JOIN hmos h ON h.tenant_id = c.tenant_id AND h.id = c.hmo_id WHERE c.tenant_id = :tenantId AND c.patient_id = :p AND c.hmo_id = :h AND c.status = 'ACTIVE' AND h.status = 'ACTIVE' AND (c.valid_until IS NULL OR c.valid_until >= :d)", map("p", f.patientId(), "h", f.hmoId(), "d", settings.today()))
                    .orElseThrow(() -> ApiException.rule("NO_COVER", "This patient has no cover in force with that HMO. Add it on the patient's record first."));
            for (Row t : db.list("SELECT service_id, product_id, price, covered, needs_authorisation FROM hmo_tariffs WHERE tenant_id = :tenantId AND hmo_id = :h", map("h", f.hmoId()))) agreed.put(t.lng("serviceId") != null ? "S" + t.lng("serviceId") : "P" + t.lng("productId"), t);
        }
        String payerName = cover != null ? cover.str("name") : blank(f.payerName());
        if (!"PATIENT".equals(payer) && payerName == null) throw ApiException.rule("PAYER_REQUIRED", "Enter the name of the HMO or company that will pay.");
        Map<String, Row> done = new HashMap<>();
        for (Row u : unbilled(f.patientId(), null, null)) done.put(u.str("sourceType") + u.lng("sourceId"), u);
        List<Ready> ready = new ArrayList<>();
        BigDecimal subtotal = Money.ZERO;
        boolean changed = false;
        for (BillLine l : f.lines()) {
            Ready r = agreed(price(l, done), l, done, agreed, f.authorisation());
            changed |= l.unitPrice() != null && Money.of(l.unitPrice()).compareTo(r.list()) != 0;
            subtotal = subtotal.add(r.amount());
            ready.add(r);
        }
        BigDecimal discount = f.discount() == null ? Money.ZERO : Money.of(f.discount());
        if (discount.compareTo(subtotal) > 0) throw ApiException.rule("DISCOUNT", "The discount cannot be more than the bill.");
        if (discount.signum() > 0 && (blank(f.discountReason()) == null || f.discountReason().trim().length() < 3)) throw ApiException.rule("DISCOUNT_REASON", "Say why the discount is given.");
        if (discount.signum() > 0 || changed) Principals.requirePermission("patient_billing.adjust", "Only staff allowed to change prices can give a discount or another price.");

        long branch = settings.defaultBranchId();
        LocalDate today = settings.today();
        String no = numbers.next(DocType.PATIENT_BILL);
        BigDecimal total = subtotal.subtract(discount);
        if (f.dueOn() != null && f.dueOn().isBefore(today)) throw ApiException.rule("DUE_DATE", "The date to pay by cannot be in the past.");
        long id = db.insertDoc("patient_bills", map("bill_no", no, "patient_id", patient.lng("id"), "patient_no", patient.str("patientNo"), "patient_name", patient.str("fullName"), "branch_id", branch, "payer", payer, "payer_name", payerName, "hmo_id", f.hmoId(), "member_no", cover == null ? null : cover.str("memberNo"),
                "authorisation", blank(f.authorisation()), "subtotal", subtotal, "discount", discount, "discount_reason", discount.signum() == 0 ? null : f.discountReason().trim(), "total", total, "status", total.signum() == 0 ? "PAID" : "OPEN", "billed_on", today, "due_on", f.dueOn(),
                "notes", blank(f.notes()), "created_by_name", staff.actor()));
        int n = 1;
        for (Ready r : ready) {
            try {
                db.insert("patient_bill_lines", map("bill_id", id, "line_no", n++, "product_id", r.line().productId(), "service_id", r.line().serviceId(), "description", r.description(), "code", r.code(), "unit_code", r.unit(), "quantity", r.line().quantity(),
                        "unit_price", r.price(), "list_price", r.list(), "amount", r.amount(), "source_type", r.line().sourceType(), "source_id", r.line().sourceId()));
            } catch (DuplicateKeyException e) {
                throw ApiException.conflict("ALREADY_BILLED", r.description() + " is already on a bill.");
            }
        }
        if (total.signum() > 0 || discount.signum() > 0) {
            Journal j = Journal.of(today, "PATIENT_BILL", id, "POSTED", no, "Bill to " + patient.str("patientNo"));
            if (total.signum() > 0) j.dr(SystemAccount.ACCOUNTS_RECEIVABLE, branch, total, "Patient bill " + no);
            if (discount.signum() > 0) j.dr(SystemAccount.SALES_DISCOUNTS, branch, discount, "Discount on " + no);
            posting.post(j.cr(SystemAccount.SALES_REVENUE, branch, subtotal, "Patient bill " + no));
        }
        audit.record("PATIENT_BILLED", "PATIENT_BILL", id, staff.actor() + " billed " + patient.str("fullName") + " (" + patient.str("patientNo") + ") " + total + ". " + no
                + (discount.signum() > 0 ? ", with a discount of " + discount + ": " + f.discountReason().trim() : "") + (changed ? ", with a changed price" : ""), branch, null);
        if (f.payment() != null) pay(id, f.payment());
        return new DocRef(id, no);
    }

    /** One line at its usual price. Anything that moved stock must be named as dispensed, so stock and money always match. */
    private Ready price(BillLine l, Map<String, Row> done) {
        String description, code = null, unit = null;
        BigDecimal list;
        if (l.sourceType() != null && !"VISIT".equals(l.sourceType())) {
            Row u = l.sourceId() == null ? null : done.get(l.sourceType() + l.sourceId());
            if (u == null) throw ApiException.conflict("ALREADY_BILLED", "Something on this bill has already been billed, returned or cancelled. Reload and try again.");
            if (l.quantity().compareTo(u.dec("quantity")) != 0) throw ApiException.rule("QUANTITY", u.str("description") + ": charge for the " + u.dec("quantity").stripTrailingZeros().toPlainString() + " that the patient received.");
            if (!Objects.equals(l.productId(), u.lng("productId"))) throw ApiException.rule("LINE", "This line does not match what was dispensed.");
            if (u.get("price") == null && l.unitPrice() == null) throw ApiException.rule("NO_PRICE", "Enter the price of " + u.str("description") + ".");
            description = u.str("description");
            code = u.str("code");
            unit = u.str("unitCode");
            // With no price on the list there is nothing to depart from, so the price entered is the usual one.
            list = u.get("price") == null ? Money.of(l.unitPrice()) : Money.of(u.dec("price"));
        } else if (l.productId() != null) {
            throw ApiException.rule("DISPENSE_FIRST", "Items are billed when they are dispensed, so that stock and money agree.");
        } else {
            if (l.serviceId() == null) throw ApiException.rule("LINE", "Choose a service from the price list.");
            Row s = db.require("Service", "SELECT name, price, status FROM service_prices WHERE tenant_id = :tenantId AND id = :id", map("id", l.serviceId()));
            if (!"ACTIVE".equals(s.str("status"))) throw ApiException.rule("PRICE_INACTIVE", s.str("name") + " is no longer offered.");
            if (l.sourceType() != null) {
                if (l.sourceId() == null) throw ApiException.rule("LINE", "Say which visit this is for.");
                db.require("Visit", "SELECT id FROM encounters WHERE tenant_id = :tenantId AND id = :id", map("id", l.sourceId()));
            }
            description = s.str("name") + (blank(l.description()) == null ? "" : ", " + l.description().trim());
            list = Money.of(s.dec("price"));
        }
        BigDecimal price = l.unitPrice() == null ? list : Money.of(l.unitPrice());
        return new Ready(l, description.length() > 200 ? description.substring(0, 200) : description, code, unit, list, price, Money.times(price, l.quantity()));
    }

    /** The price agreed with the HMO in place of the usual one. Without an agreed price the usual one stands. */
    private Ready agreed(Ready r, BillLine l, Map<String, Row> done, Map<String, Row> agreed, String authorisation) {
        if (agreed.isEmpty()) return r;
        Row u = l.sourceId() == null ? null : done.get(l.sourceType() + l.sourceId());
        Long service = l.serviceId() != null ? l.serviceId() : u == null ? null : u.lng("serviceId");
        Row t = l.productId() != null ? agreed.get("P" + l.productId()) : service == null ? null : agreed.get("S" + service);
        if (t == null) return r;
        if (!t.bool("covered")) throw ApiException.rule("NOT_COVERED", "The HMO does not cover " + r.description() + ". Put it on a separate bill for the patient.");
        if (t.bool("needsAuthorisation") && blank(authorisation) == null) throw ApiException.rule("AUTHORISATION", "The HMO must authorise " + r.description() + ". Enter its authorisation code.");
        BigDecimal list = Money.of(t.dec("price")), price = l.unitPrice() == null ? list : r.price();
        return new Ready(l, r.description(), r.code(), r.unit(), list, price, Money.times(price, l.quantity()));
    }

    /** Hands the items over and charges for them together: both happen or neither does. */
    @Transactional
    public Map<String, Object> checkout(CheckoutForm f) {
        DocRef given = dispensing.toPatient(f.dispense());
        List<BillLine> lines = new ArrayList<>();
        for (Row r : db.list("SELECT id, product_id, quantity FROM dispensing_lines WHERE tenant_id = :tenantId AND dispensing_id = :d ORDER BY line_no", map("d", given.id())))
            lines.add(new BillLine(r.lng("productId"), null, "DISPENSED", r.lng("id"), null, r.dec("quantity"), f.prices() == null ? null : f.prices().get(r.lng("productId"))));
        if (f.services() != null) lines.addAll(f.services());
        DocRef bill = bill(new BillForm(f.dispense().patientId(), lines, f.discount(), f.discountReason(), f.payer(), f.payerName(), f.authorisation(), null, null, f.payment(), f.hmoId()));
        return map("id", bill.id(), "number", bill.number(), "dispensing", given);
    }

    // ------------------------------------------------------------------ money

    @Transactional
    public DocRef pay(long billId, PayForm f) {
        Principals.requirePermission("patient_billing.payments", "Your role cannot receive payments.");
        Row b = locked(billId);
        BigDecimal amount = Money.of(f.amount()), left = b.dec("total").subtract(b.dec("paid"));
        if ("CANCELLED".equals(b.str("status"))) throw ApiException.rule("BILL_CANCELLED", "This bill was cancelled.");
        if (amount.compareTo(left) > 0) throw ApiException.rule("OVERPAID", "Only " + left + " is left to pay on " + b.str("billNo") + ".");
        if (f.tendered() != null && f.tendered().compareTo(amount) < 0) throw ApiException.rule("TENDERED", "The cash given is less than the amount being paid.");
        long branch = b.lng("branchId");
        Row account = accounts.resolve(f.moneyAccountId(), f.method(), branch);
        LocalDate today = settings.today();
        String no = numbers.next(DocType.PATIENT_RECEIPT);
        long id = db.insertDoc("patient_payments", map("receipt_no", no, "bill_id", billId, "patient_id", b.lng("patientId"), "branch_id", branch, "money_account_id", account.lng("id"), "method", f.method(), "amount", amount,
                "tendered", f.tendered() == null ? null : Money.of(f.tendered()), "reference", blank(f.reference()), "paid_on", today, "status", "POSTED", "received_by_name", staff.actor()));
        posting.post(Journal.of(today, "PATIENT_PAYMENT", id, "POSTED", no, "Payment for " + b.str("billNo")).dr(account.lng("glAccountId"), branch, amount, "Received for " + b.str("billNo"))
                .cr(SystemAccount.ACCOUNTS_RECEIVABLE, branch, amount, "Payment " + no));
        settle(billId, b.dec("paid").add(amount), b.dec("total"));
        audit.record("PATIENT_PAYMENT", "PATIENT_BILL", billId, staff.actor() + " received " + amount + " from " + b.str("patientName") + " (" + b.str("patientNo") + ") for " + b.str("billNo") + ". " + no, branch, null);
        return new DocRef(id, no);
    }

    @Transactional
    public void reverse(long paymentId, String reason) {
        Row p = db.require("Payment", "SELECT id, receipt_no, bill_id, amount, status, branch_id FROM patient_payments WHERE tenant_id = :tenantId AND id = :id", map("id", paymentId));
        Row b = locked(p.lng("billId"));
        db.updateOne("UPDATE patient_payments SET status = 'REVERSED', reversed_by_name = :w, reversed_at = :now, reverse_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'POSTED'",
                map("w", staff.actor(), "now", Clock.now(), "r", reason.trim(), "id", paymentId), "ALREADY_REVERSED", "This payment has already been reversed.");
        posting.reverseSource("PATIENT_PAYMENT", paymentId, settings.today(), reason.trim());
        settle(b.lng("id"), b.dec("paid").subtract(p.dec("amount")), b.dec("total"));
        audit.record("PATIENT_PAYMENT_REVERSED", "PATIENT_BILL", b.lng("id"), staff.actor() + " reversed " + p.str("receiptNo") + " of " + p.dec("amount") + " on " + b.str("billNo") + ": " + reason.trim(), p.lng("branchId"), null);
    }

    /** What it charged for can then be billed again. Stock is untouched: items come back through a return. */
    @Transactional
    public void cancel(long id, String reason) {
        Row b = locked(id);
        if ("CANCELLED".equals(b.str("status"))) throw ApiException.rule("BILL_CANCELLED", "This bill was already cancelled.");
        if (b.dec("paid").signum() > 0) throw ApiException.rule("HAS_PAYMENTS", "Reverse the payments on this bill first.");
        if (db.count("SELECT COUNT(*) FROM hmo_claim_bills WHERE tenant_id = :tenantId AND bill_id = :id AND active", map("id", id)) > 0) throw ApiException.rule("ON_A_CLAIM", "This bill is on an HMO claim. Cancel the claim first.");
        db.update("UPDATE patient_bills SET status = 'CANCELLED', cancelled_by_name = :w, cancelled_at = :now, cancel_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("w", staff.actor(), "now", Clock.now(), "r", reason.trim(), "id", id));
        db.update("UPDATE patient_bill_lines SET active = FALSE WHERE tenant_id = :tenantId AND bill_id = :id", map("id", id));
        if (b.dec("subtotal").signum() > 0) posting.reverseSource("PATIENT_BILL", id, settings.today(), reason.trim());
        audit.record("PATIENT_BILL_CANCELLED", "PATIENT_BILL", id, staff.actor() + " cancelled " + b.str("billNo") + " of " + b.dec("total") + " for " + b.str("patientName") + ": " + reason.trim(), b.lng("branchId"), null);
    }

    private Row locked(long id) {
        Row b = db.require("Bill", "SELECT * FROM patient_bills WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        Principals.requireBranch(b.lng("branchId"));
        return b;
    }

    private void settle(long id, BigDecimal paid, BigDecimal total) {
        db.update("UPDATE patient_bills SET paid = :p, status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", paid, "s", paid.signum() == 0 ? "OPEN" : paid.compareTo(total) >= 0 ? "PAID" : "PART_PAID", "now", Clock.now(), "id", id));
    }

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public PageResult list(String q, String status, Long patientId, String payer, LocalDate from, LocalDate to, int page, int size) {
        String like = blank(q) == null ? null : "%" + q.trim() + "%";
        return db.page("b.id, b.bill_no, b.patient_id, b.patient_no, b.patient_name, b.payer, b.payer_name, b.total, b.paid, b.total - b.paid AS balance, b.status, b.billed_on, b.due_on, b.created_by_name, b.imported_from, b.created_at", """
                \nFROM patient_bills b WHERE b.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR b.patient_name ILIKE :like OR b.patient_no ILIKE :like OR b.bill_no ILIKE :like)
                   AND (CAST(:s AS text) IS NULL OR b.status = :s OR (:s = 'OWING' AND b.status IN ('OPEN','PART_PAID')) OR (:s = 'IMPORTED' AND b.imported_from IS NOT NULL)) AND (CAST(:p AS bigint) IS NULL OR b.patient_id = :p) AND (CAST(:payer AS text) IS NULL OR b.payer = :payer)
                   AND (CAST(:from AS date) IS NULL OR b.billed_on >= :from) AND (CAST(:to AS date) IS NULL OR b.billed_on <= :to)""" + BranchScope.clause("b.branch_id"), "b.id DESC",
                BranchScope.params(map("like", like, "s", blank(status), "p", patientId, "payer", blank(payer), "from", from, "to", to)), page, size);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row b = db.require("Bill", "SELECT b.*, b.total - b.paid AS balance, r.name AS branch_name, p.phone AS patient_phone, p.address_line AS patient_address FROM patient_bills b JOIN branches r ON r.tenant_id = b.tenant_id AND r.id = b.branch_id"
                + " JOIN patients p ON p.tenant_id = b.tenant_id AND p.id = b.patient_id WHERE b.tenant_id = :tenantId AND b.id = :id", map("id", id));
        Principals.requireBranch(b.lng("branchId"));
        return b.with("lines", db.list("SELECT id, description, code, unit_code, quantity, unit_price, list_price, amount, source_type FROM patient_bill_lines WHERE tenant_id = :tenantId AND bill_id = :id ORDER BY line_no", map("id", id)))
                .with("payments", db.list("SELECT p.id, p.receipt_no, p.method, p.amount, p.tendered, p.reference, p.paid_on, p.status, p.received_by_name, p.reversed_by_name, p.reverse_reason, p.created_at, m.name AS account_name FROM patient_payments p"
                        + " JOIN money_accounts m ON m.tenant_id = p.tenant_id AND m.id = p.money_account_id WHERE p.tenant_id = :tenantId AND p.bill_id = :id ORDER BY p.id", map("id", id)));
    }

    /** Billed, received, owed and not billed, with takings by person and method for the evening's cash count. */
    @Transactional(readOnly = true)
    public Map<String, Object> summary(LocalDate from, LocalDate to) {
        LocalDate b = to == null ? settings.today() : to, a = from == null ? b : from;
        if (a.isAfter(b) || a.plusYears(2).isBefore(b)) throw ApiException.badRequest("DATES", "Choose a period of up to two years.");
        Map<String, Object> p = BranchScope.params(map("from", a, "to", b));
        String mine = BranchScope.clause("b.branch_id");
        List<Row> missed = unbilled(null, a, b);
        return map("from", a, "to", b,
                "billed", db.decimal("SELECT COALESCE(SUM(b.total), 0) FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status <> 'CANCELLED' AND b.billed_on BETWEEN :from AND :to" + mine, p),
                "discounts", db.decimal("SELECT COALESCE(SUM(b.discount), 0) FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status <> 'CANCELLED' AND b.billed_on BETWEEN :from AND :to" + mine, p),
                "received", db.decimal("SELECT COALESCE(SUM(b.amount), 0) FROM patient_payments b WHERE b.tenant_id = :tenantId AND b.status = 'POSTED' AND b.paid_on BETWEEN :from AND :to" + mine, p),
                "owed", db.decimal("SELECT COALESCE(SUM(b.total - b.paid), 0) FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status IN ('OPEN','PART_PAID')" + mine, p),
                "owedImported", db.decimal("SELECT COALESCE(SUM(b.total - b.paid), 0) FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status IN ('OPEN','PART_PAID') AND b.imported_from IS NOT NULL" + mine, p),
                "billedImported", db.decimal("SELECT COALESCE(SUM(b.total), 0) FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status <> 'CANCELLED' AND b.imported_from IS NOT NULL AND b.billed_on BETWEEN :from AND :to" + mine, p),
                "unbilledCount", missed.size(), "unbilledValue", missed.stream().filter(r -> r.get("price") != null).map(r -> Money.times(r.dec("price"), r.dec("quantity"))).reduce(Money.ZERO, BigDecimal::add),
                "takings", db.list("SELECT b.received_by_name AS name, b.method, COUNT(*) AS payments, SUM(b.amount) AS amount FROM patient_payments b WHERE b.tenant_id = :tenantId AND b.status = 'POSTED' AND b.paid_on BETWEEN :from AND :to" + mine + " GROUP BY 1, 2 ORDER BY 1, 2", p),
                "sources", db.list("SELECT CASE WHEN l.source_type = 'DISPENSED' THEN 'MEDICINES' WHEN b.imported_from IS NOT NULL THEN 'Imported from ' || b.imported_from ELSE COALESCE(s.kind, l.source_type) END AS kind, SUM(l.amount) AS amount FROM patient_bill_lines l JOIN patient_bills b ON b.tenant_id = l.tenant_id AND b.id = l.bill_id"
                        + " LEFT JOIN service_prices s ON s.tenant_id = l.tenant_id AND s.id = l.service_id WHERE l.tenant_id = :tenantId AND b.status <> 'CANCELLED' AND b.billed_on BETWEEN :from AND :to" + mine + " GROUP BY 1 ORDER BY 2 DESC", p),
                "owing", db.list("SELECT b.payer, COALESCE(b.payer_name, 'Patients themselves') AS name, COUNT(*) AS bills, SUM(b.total - b.paid) AS amount, MIN(b.billed_on) AS oldest FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status IN ('OPEN','PART_PAID')" + mine + " GROUP BY 1, 2 ORDER BY 4 DESC LIMIT 100", p));
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
