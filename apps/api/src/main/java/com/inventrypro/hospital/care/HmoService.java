package com.inventrypro.hospital.care;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.hospital.money.PatientBillingService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** HMOs, the prices agreed with each, who they cover, and the claims that bring the money in. */
@Service
@RequiredArgsConstructor
public class HmoService {
    private final TenantDb db;
    private final Staff staff;
    private final Numbers numbers;
    private final PatientBillingService billing;
    private final AuditService audit;

    public record HmoForm(@NotBlank @Size(max = 160) String name, @Size(max = 40) String code, @Size(max = 40) String phone, @Email @Size(max = 190) String email, @Min(0) @Max(365) Integer payDays, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record TariffLine(Long serviceId, Long productId, @DecimalMin("0") BigDecimal price, boolean covered, boolean needsAuthorisation) {}

    public record TariffForm(@NotEmpty @Size(max = 1000) List<@Valid TariffLine> lines) {}

    public record CoverForm(@NotNull Long hmoId, @NotBlank @Size(max = 80) String memberNo, @Size(max = 120) String planName, LocalDate validUntil, @Pattern(regexp = "ACTIVE|ENDED") String status) {}

    public record ClaimForm(@NotNull Long hmoId, @NotNull LocalDate from, @NotNull LocalDate to) {}

    /** What the HMO paid on each bill. What it refuses can be passed to the patient. */
    public record Answer(@NotNull Long billId, @NotNull @DecimalMin("0") BigDecimal paid, @Size(max = 500) String refusedReason, boolean patientPays) {}

    public record SettleForm(@NotEmpty @Size(max = 2000) List<@Valid Answer> bills, Long moneyAccountId, @Size(max = 100) String reference) {}

    @Transactional(readOnly = true)
    public List<Row> list() {
        return db.list("""
                SELECT h.*, (SELECT COUNT(*) FROM patient_covers c WHERE c.tenant_id = h.tenant_id AND c.hmo_id = h.id AND c.status = 'ACTIVE') AS patients, (SELECT COUNT(*) FROM hmo_tariffs t WHERE t.tenant_id = h.tenant_id AND t.hmo_id = h.id) AS prices,
                       (SELECT COALESCE(SUM(b.total - b.paid), 0) FROM patient_bills b WHERE b.tenant_id = h.tenant_id AND b.hmo_id = h.id AND b.payer = 'HMO' AND b.status IN ('OPEN','PART_PAID')) AS owed,
                       (SELECT COALESCE(SUM(c.total - c.settled - c.refused), 0) FROM hmo_claims c WHERE c.tenant_id = h.tenant_id AND c.hmo_id = h.id AND c.status = 'SENT' AND c.due_on < :today) AS overdue
                  FROM hmos h WHERE h.tenant_id = :tenantId ORDER BY h.status, h.name""", map("today", staff.today()));
    }

    private Row hmo(long id) {
        return db.require("HMO", "SELECT * FROM hmos WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    @Transactional
    public long save(Long id, HmoForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "code", Clinic.text(f.code()), "phone", Clinic.text(f.phone()), "email", Clinic.text(f.email()), "pay_days", f.payDays() == null ? 30 : f.payDays(), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) id = db.insertDoc("hmos", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("UPDATE hmos SET name = :name, code = :code, phone = :phone, email = :email, pay_days = :pay_days, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "That HMO was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("HMO_EXISTS", "That HMO is already on the list.");
        }
        audit.record("HMO_SAVED", "HMO", id, staff.actor() + " saved the HMO " + f.name().trim());
        return id;
    }

    /** Every service, and items that are priced, with the usual price beside the agreed one. */
    @Transactional(readOnly = true)
    public Map<String, Object> tariffs(long id, String q) {
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        return map("hmo", hmo(id), "lines", db.list("""
                \nSELECT * FROM (SELECT s.id AS service_id, CAST(NULL AS bigint) AS product_id, s.kind, s.name, s.price AS usual, t.price, t.covered, t.needs_authorisation FROM service_prices s LEFT JOIN hmo_tariffs t ON t.tenant_id = s.tenant_id AND t.hmo_id = :h AND t.service_id = s.id WHERE s.tenant_id = :tenantId AND s.status = 'ACTIVE'
                 UNION ALL SELECT NULL, p.id, 'ITEM', p.name, p.selling_price, t.price, t.covered, t.needs_authorisation FROM products p LEFT JOIN hmo_tariffs t ON t.tenant_id = p.tenant_id AND t.hmo_id = :h AND t.product_id = p.id WHERE p.tenant_id = :tenantId AND (p.selling_price > 0 OR t.id IS NOT NULL)) z
                 WHERE CAST(:like AS text) IS NULL OR z.name ILIKE :like ORDER BY z.kind = 'ITEM', z.kind, z.name LIMIT 2000""", map("h", id, "like", like)));
    }

    /** A line with no price goes back to the hospital's usual price. */
    @Transactional
    public void tariffs(long id, TariffForm f) {
        Row h = hmo(id);
        List<String> what = new ArrayList<>();
        for (TariffLine l : f.lines()) {
            if ((l.serviceId() == null) == (l.productId() == null)) throw ApiException.rule("LINE", "Each price is for one service or one item.");
            String col = l.serviceId() != null ? "service_id" : "product_id";
            Long ref = l.serviceId() != null ? l.serviceId() : l.productId();
            String name = db.require("Service or item", l.serviceId() != null ? "SELECT name FROM service_prices WHERE tenant_id = :tenantId AND id = :id" : "SELECT name FROM products WHERE tenant_id = :tenantId AND id = :id", map("id", ref)).str("name");
            Row old = db.one("SELECT id, price, covered FROM hmo_tariffs WHERE tenant_id = :tenantId AND hmo_id = :h AND " + col + " = :r FOR UPDATE", map("h", id, "r", ref)).orElse(null);
            if (l.price() == null && l.covered()) {
                if (old != null) db.update("DELETE FROM hmo_tariffs WHERE tenant_id = :tenantId AND id = :id", map("id", old.lng("id")));
            } else {
                BigDecimal price = l.price() == null ? Money.ZERO : Money.of(l.price());
                if (old == null) db.insertDoc("hmo_tariffs", map("hmo_id", id, col, ref, "price", price, "covered", l.covered(), "needs_authorisation", l.needsAuthorisation()));
                else db.update("UPDATE hmo_tariffs SET price = :p, covered = :c, needs_authorisation = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", price, "c", l.covered(), "n", l.needsAuthorisation(), "now", Clock.now(), "id", old.lng("id")));
            }
            what.add(name + " " + (old == null ? "usual price" : old.bool("covered") ? old.dec("price") : "not covered") + " to " + (!l.covered() ? "not covered" : l.price() == null ? "usual price" : Money.of(l.price())));
        }
        audit.record("HMO_TARIFF", "HMO", id, Clinic.cut(staff.actor() + " changed the prices agreed with " + h.str("name") + ": " + String.join(", ", what), 500));
    }

    // ------------------------------------------------------------------ cover

    @Transactional(readOnly = true)
    public List<Row> covers(Long patientId, Long hmoId) {
        return db.list("SELECT c.*, h.name AS hmo_name, p.full_name AS patient_name, p.patient_no, (c.status = 'ACTIVE' AND h.status = 'ACTIVE' AND (c.valid_until IS NULL OR c.valid_until >= :today)) AS in_force FROM patient_covers c JOIN hmos h ON h.tenant_id = c.tenant_id AND h.id = c.hmo_id JOIN patients p ON p.tenant_id = c.tenant_id AND p.id = c.patient_id"
                + " WHERE c.tenant_id = :tenantId AND (CAST(:p AS bigint) IS NULL OR c.patient_id = :p) AND (CAST(:h AS bigint) IS NULL OR c.hmo_id = :h) ORDER BY c.status, p.full_name LIMIT 2000", map("p", patientId, "h", hmoId, "today", staff.today()));
    }

    @Transactional
    public void cover(long patientId, CoverForm f) {
        Row p = db.require("Patient", "SELECT patient_no FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", patientId)), h = hmo(f.hmoId());
        db.update("INSERT INTO patient_covers (tenant_id, patient_id, hmo_id, member_no, plan_name, valid_until, status, created_by, created_at, updated_at) VALUES (:tenantId, :p, :h, :m, :n, :v, :s, :u, :now, :now)"
                        + " ON CONFLICT (tenant_id, patient_id, hmo_id) DO UPDATE SET member_no = EXCLUDED.member_no, plan_name = EXCLUDED.plan_name, valid_until = EXCLUDED.valid_until, status = EXCLUDED.status, updated_at = EXCLUDED.updated_at",
                map("p", patientId, "h", f.hmoId(), "m", f.memberNo().trim(), "n", Clinic.text(f.planName()), "v", f.validUntil(), "s", f.status() == null ? "ACTIVE" : f.status(), "u", Principals.userIdOrNull(), "now", Clock.now()));
        audit.record("HMO_COVER", "PATIENT", patientId, staff.actor() + " saved " + h.str("name") + " cover for " + p.str("patientNo"));
    }

    // ------------------------------------------------------------------ claims

    private static final String OPEN_BILLS = " FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.hmo_id = :h AND b.payer = 'HMO' AND b.status IN ('OPEN','PART_PAID') AND b.billed_on BETWEEN :from AND :to AND NOT EXISTS (SELECT 1 FROM hmo_claim_bills x WHERE x.tenant_id = b.tenant_id AND x.bill_id = b.id AND x.active)";

    @Transactional(readOnly = true)
    public List<Row> claims(Long hmoId, String status) {
        return db.list("SELECT c.*, h.name AS hmo_name, c.total - c.settled - c.refused AS outstanding, (c.status = 'SENT' AND c.due_on < :today) AS overdue, (SELECT COUNT(*) FROM hmo_claim_bills x WHERE x.tenant_id = c.tenant_id AND x.claim_id = c.id) AS bills FROM hmo_claims c JOIN hmos h ON h.tenant_id = c.tenant_id AND h.id = c.hmo_id"
                + " WHERE c.tenant_id = :tenantId AND (CAST(:h AS bigint) IS NULL OR c.hmo_id = :h) AND (CAST(:s AS text) IS NULL OR c.status = :s) ORDER BY c.id DESC LIMIT 500", map("h", hmoId, "s", Clinic.text(status), "today", staff.today()));
    }

    @Transactional(readOnly = true)
    public Row claim(long id) {
        return db.require("Claim", "SELECT c.*, h.name AS hmo_name, h.email AS hmo_email FROM hmo_claims c JOIN hmos h ON h.tenant_id = c.tenant_id AND h.id = c.hmo_id WHERE c.tenant_id = :tenantId AND c.id = :id", map("id", id))
                .with("bills", db.list("SELECT x.bill_id, x.amount, x.paid, x.refused_reason, b.bill_no, b.billed_on, b.patient_name, b.patient_no, b.member_no, b.authorisation, b.total - b.paid AS balance, (SELECT STRING_AGG(l.description, ', ' ORDER BY l.line_no) FROM patient_bill_lines l WHERE l.tenant_id = b.tenant_id AND l.bill_id = b.id) AS items"
                        + " FROM hmo_claim_bills x JOIN patient_bills b ON b.tenant_id = x.tenant_id AND b.id = x.bill_id WHERE x.tenant_id = :tenantId AND x.claim_id = :id ORDER BY b.billed_on, b.id", map("id", id)));
    }

    /** Gathers every unpaid bill of the HMO in the period that is not on another claim. */
    @Transactional
    public DocRef make(ClaimForm f) {
        if (f.to().isBefore(f.from())) throw ApiException.badRequest("DATES", "The end date is before the start date.");
        Row h = db.require("HMO", "SELECT * FROM hmos WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.hmoId()));
        List<Row> bills = db.list("SELECT b.id, b.total - b.paid AS amount" + OPEN_BILLS + " ORDER BY b.id FOR UPDATE OF b", map("h", f.hmoId(), "from", f.from(), "to", f.to()));
        if (bills.isEmpty()) throw ApiException.rule("NOTHING_TO_CLAIM", h.str("name") + " has no unpaid bills in that period that are not already claimed.");
        String no = numbers.next(DocType.HMO_CLAIM);
        long id = db.insertDoc("hmo_claims", map("claim_no", no, "hmo_id", f.hmoId(), "from_date", f.from(), "to_date", f.to(), "total", bills.stream().map(b -> b.dec("amount")).reduce(Money.ZERO, BigDecimal::add), "status", "DRAFT", "made_by_name", staff.actor()));
        for (Row b : bills) db.insert("hmo_claim_bills", map("claim_id", id, "bill_id", b.lng("id"), "amount", b.dec("amount"), "created_at", Clock.now()));
        audit.record("HMO_CLAIM", "HMO_CLAIM", id, staff.actor() + " made claim " + no + " to " + h.str("name") + " for " + bills.size() + " bills");
        return new DocRef(id, no);
    }

    private Row locked(long id) {
        return db.require("Claim", "SELECT c.*, h.pay_days FROM hmo_claims c JOIN hmos h ON h.tenant_id = c.tenant_id AND h.id = c.hmo_id WHERE c.tenant_id = :tenantId AND c.id = :id FOR UPDATE OF c", map("id", id));
    }

    @Transactional
    public void sent(long id, LocalDate on) {
        Row c = locked(id);
        if (!"DRAFT".equals(c.str("status"))) throw ApiException.conflict("ALREADY_SENT", "This claim was already sent.");
        if (on.isAfter(staff.today())) throw ApiException.rule("DATE", "The date cannot be in the future.");
        db.update("UPDATE hmo_claims SET status = 'SENT', sent_on = :on, due_on = :due, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("on", on, "due", on.plusDays(c.integer("payDays")), "now", Clock.now(), "id", id));
        audit.record("HMO_CLAIM_SENT", "HMO_CLAIM", id, staff.actor() + " marked " + c.str("claimNo") + " as sent");
    }

    /** Records the HMO's payment against each bill, so bills, receipts and accounts agree. Bills left out stay on the claim. */
    @Transactional
    public void settle(long id, SettleForm f) {
        Row c = locked(id);
        if (!"SENT".equals(c.str("status"))) throw ApiException.conflict("NOT_SENT", "Mark the claim as sent before recording what was paid.");
        BigDecimal paid = Money.ZERO, refused = Money.ZERO;
        for (Answer a : f.bills()) {
            Row x = db.require("Bill on this claim", "SELECT x.*, b.total - b.paid AS balance, b.bill_no FROM hmo_claim_bills x JOIN patient_bills b ON b.tenant_id = x.tenant_id AND b.id = x.bill_id WHERE x.tenant_id = :tenantId AND x.claim_id = :c AND x.bill_id = :b AND x.active FOR UPDATE OF x", map("c", id, "b", a.billId()));
            BigDecimal v = Money.of(a.paid()), left = x.dec("amount").subtract(v);
            if (left.signum() < 0) throw ApiException.rule("OVERPAID", "Only " + x.dec("amount") + " was claimed on " + x.str("billNo") + ".");
            String why = Clinic.text(a.refusedReason());
            if (left.signum() > 0 && why == null) throw ApiException.rule("REASON_REQUIRED", "Say why " + left + " of " + x.str("billNo") + " was refused.");
            if (v.signum() > 0) billing.pay(a.billId(), new PatientBillingService.PayForm(v, "BANK_TRANSFER", f.moneyAccountId(), null, Clinic.text(f.reference()) == null ? c.str("claimNo") : f.reference().trim()));
            if (left.signum() > 0 && a.patientPays()) db.update("UPDATE patient_bills SET payer = 'PATIENT', notes = LEFT(CONCAT_WS('. ', notes, :n), 500), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("n", c.str("claimNo") + ": " + left + " refused by the HMO, for the patient to pay", "now", Clock.now(), "id", a.billId()));
            db.update("UPDATE hmo_claim_bills SET paid = :p, refused_reason = :r, active = FALSE WHERE tenant_id = :tenantId AND id = :id", map("p", v, "r", why, "id", x.lng("id")));
            paid = paid.add(v);
            refused = refused.add(left);
        }
        db.update("UPDATE hmo_claims c SET settled = settled + :p, refused = refused + :r, status = CASE WHEN EXISTS (SELECT 1 FROM hmo_claim_bills x WHERE x.tenant_id = c.tenant_id AND x.claim_id = c.id AND x.active) THEN 'SENT' ELSE 'SETTLED' END, updated_at = :now WHERE c.tenant_id = :tenantId AND c.id = :id", map("p", paid, "r", refused, "now", Clock.now(), "id", id));
        audit.record("HMO_CLAIM_SETTLED", "HMO_CLAIM", id, staff.actor() + " recorded " + paid + " paid and " + refused + " refused on " + c.str("claimNo"));
    }

    @Transactional
    public void cancel(long id, String reason) {
        Row c = locked(id);
        if (!List.of("DRAFT", "SENT").contains(c.str("status")) || c.dec("settled").signum() > 0) throw ApiException.rule("CANNOT_CANCEL", "A claim with payments cannot be cancelled.");
        db.update("UPDATE hmo_claims SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        db.update("UPDATE hmo_claim_bills SET active = FALSE WHERE tenant_id = :tenantId AND claim_id = :id", map("id", id));
        audit.record("HMO_CLAIM_CANCELLED", "HMO_CLAIM", id, staff.actor() + " cancelled " + c.str("claimNo") + ": " + reason.trim());
    }
}
