package com.inventrypro.hospital.care;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.hospital.clinical.UsageService;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Vaccines given, here or elsewhere, and who is due. The hospital enters the schedule it follows; none is built in. */
@Service
@RequiredArgsConstructor
public class ImmunisationService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final UsageService usage;
    private final AuditService audit;

    public record DoseForm(@NotBlank @Size(max = 120) String vaccine, @NotBlank @Size(max = 60) String doseLabel, @Min(0) @Max(40000) Integer dueDays, @Min(0) @Max(3650) Integer lateDays, Long productId, @Size(max = 160) String source, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record GivenForm(@NotNull Long patientId, Long scheduleId, @Size(max = 120) String vaccine, @Size(max = 60) String doseLabel, @NotNull LocalDate givenOn, boolean elsewhere, @Size(max = 160) String place, @Size(max = 60) String batchNo, @Size(max = 60) String bodySite, Long warehouseId, Long productId,
                            LocalDate nextDueOn, @Size(max = 500) String notes) {}

    @Transactional(readOnly = true)
    public List<Row> schedule(boolean all) {
        return db.list("SELECT s.*, p.name AS product_name FROM vaccine_schedule s LEFT JOIN products p ON p.tenant_id = s.tenant_id AND p.id = s.product_id WHERE s.tenant_id = :tenantId" + (all ? "" : " AND s.status = 'ACTIVE'") + " ORDER BY s.due_days NULLS LAST, s.vaccine, s.id");
    }

    @Transactional
    public long saveDose(Long id, DoseForm f) {
        if (f.productId() != null) db.require("Item", "SELECT id FROM products WHERE tenant_id = :tenantId AND id = :id", map("id", f.productId()));
        Map<String, Object> c = map("vaccine", f.vaccine().trim(), "dose_label", f.doseLabel().trim(), "due_days", f.dueDays(), "late_days", f.lateDays() == null ? 28 : f.lateDays(), "product_id", f.productId(), "source", Clinic.text(f.source()), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) id = db.insertDoc("vaccine_schedule", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("UPDATE vaccine_schedule SET vaccine = :vaccine, dose_label = :dose_label, due_days = :due_days, late_days = :late_days, product_id = :product_id, source = :source, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "That dose was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("DOSE_EXISTS", "That dose is already on the schedule.");
        }
        audit.record("VACCINE_SCHEDULE", "VACCINE", id, staff.actor() + " saved " + f.vaccine().trim() + ", " + f.doseLabel().trim() + " on the schedule");
        return id;
    }

    /** The patient's card: what was given, and what the hospital's schedule says is due. */
    @Transactional
    public Map<String, Object> card(long patientId) {
        clinic.chart(patientId);
        Row p = clinic.patient(patientId);
        LocalDate born = p.date("dateOfBirth"), today = staff.today();
        List<Row> given = db.list("SELECT i.*, u.usage_no FROM immunisations i LEFT JOIN stock_usages u ON u.tenant_id = i.tenant_id AND u.id = i.usage_id WHERE i.tenant_id = :tenantId AND i.patient_id = :p ORDER BY i.given_on DESC, i.id DESC", map("p", patientId));
        List<Map<String, Object>> due = new ArrayList<>();
        for (Row s : schedule(false)) {
            if (given.stream().anyMatch(g -> g.get("voidReason") == null && Objects.equals(g.lng("scheduleId"), s.lng("id")))) continue;
            LocalDate on = born == null || s.get("dueDays") == null ? null : born.plusDays(s.integer("dueDays"));
            due.add(map("scheduleId", s.lng("id"), "vaccine", s.str("vaccine"), "doseLabel", s.str("doseLabel"), "dueOn", on, "productId", s.lng("productId"), "state", on == null ? "ANY_TIME" : on.isAfter(today) ? "LATER" : on.plusDays(s.integer("lateDays")).isBefore(today) ? "LATE" : "DUE"));
        }
        return map("patient", p, "given", given, "due", due);
    }

    @Transactional
    public long give(GivenForm f) {
        clinic.chart(f.patientId());
        Row p = clinic.active(f.patientId());
        if (f.givenOn().isAfter(staff.today()) || (p.date("dateOfBirth") != null && f.givenOn().isBefore(p.date("dateOfBirth")))) throw ApiException.rule("DATE", "Check the date it was given.");
        Row s = f.scheduleId() == null ? null : db.require("Dose", "SELECT * FROM vaccine_schedule WHERE tenant_id = :tenantId AND id = :id", map("id", f.scheduleId()));
        String vaccine = s != null ? s.str("vaccine") : Clinic.text(f.vaccine());
        if (vaccine == null) throw ApiException.rule("VACCINE", "Say which vaccine was given.");
        // Held so that the same dose cannot be recorded twice at once.
        db.require("Patient", "SELECT id FROM patients WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", f.patientId()));
        if (s != null && db.count("SELECT COUNT(*) FROM immunisations WHERE tenant_id = :tenantId AND patient_id = :p AND schedule_id = :s AND void_reason IS NULL", map("p", f.patientId(), "s", f.scheduleId())) > 0) throw ApiException.conflict("ALREADY_GIVEN", vaccine + ", " + s.str("doseLabel") + " is already on this patient's card.");
        Long used = null;
        Long product = f.productId() != null ? f.productId() : s == null ? null : s.lng("productId");
        if (!f.elsewhere()) {
            if (Clinic.text(f.batchNo()) == null) throw ApiException.rule("BATCH", "Enter the batch number on the vial.");
            if (f.warehouseId() != null) {
                if (product == null) throw ApiException.rule("ITEM", "Choose the vaccine in the store that was used.");
                used = usage.use(new UsageService.UseForm(f.warehouseId(), "PATIENT_CARE", f.patientId(), null, null, "Immunisation: " + vaccine, List.of(new UsageService.UseLine(product, BigDecimal.ONE, f.batchNo().trim(), null)))).id();
            }
        } else if (Clinic.text(f.place()) == null) throw ApiException.rule("PLACE", "Say where it was given.");
        long id = db.insertDoc("immunisations", map("patient_id", f.patientId(), "schedule_id", f.scheduleId(), "vaccine", vaccine, "dose_label", s != null ? s.str("doseLabel") : Clinic.text(f.doseLabel()), "given_on", f.givenOn(), "elsewhere", f.elsewhere(), "place", Clinic.text(f.place()), "batch_no", Clinic.text(f.batchNo()), "body_site", Clinic.text(f.bodySite()),
                "usage_id", used, "next_due_on", f.nextDueOn(), "notes", Clinic.text(f.notes()), "given_by_name", staff.actor()));
        audit.record("IMMUNISED", "PATIENT", f.patientId(), staff.actor() + " recorded " + vaccine + " for " + p.str("patientNo") + (f.elsewhere() ? ", given elsewhere" : ""));
        return id;
    }

    /** Entered by mistake. It stays on the card, crossed out. Stock used is put right in the store. */
    @Transactional
    public void strike(long id, String reason) {
        Row i = db.require("Record", "SELECT * FROM immunisations WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        clinic.chart(i.lng("patientId"));
        clinic.mine(i.lng("createdBy"), "record");
        if (i.get("voidReason") != null) throw ApiException.conflict("ALREADY_VOID", "This was already crossed out.");
        db.update("UPDATE immunisations SET void_reason = :r, voided_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("r", reason.trim(), "by", staff.actor(), "now", Clock.now(), "id", id));
        audit.record("IMMUNISATION_VOIDED", "PATIENT", i.lng("patientId"), staff.actor() + " crossed out " + i.str("vaccine") + ": " + reason.trim());
    }

    /** Patients whose next dose is due or late, by the schedule (children up to 15) or by the date written on the card. */
    @Transactional(readOnly = true)
    public List<Row> due(int days) {
        LocalDate today = staff.today();
        return db.list("""
                \nSELECT z.*, p.full_name AS patient_name, p.patient_no, p.phone, p.date_of_birth FROM (
                  SELECT p.id AS patient_id, s.vaccine, s.dose_label, CAST(p.date_of_birth + s.due_days AS date) AS due_on, CAST(p.date_of_birth + s.due_days + s.late_days AS date) AS late_on FROM patients p JOIN vaccine_schedule s ON s.tenant_id = p.tenant_id AND s.status = 'ACTIVE' AND s.due_days IS NOT NULL
                   WHERE p.tenant_id = :tenantId AND p.status = 'ACTIVE' AND p.date_of_birth > :child AND p.date_of_birth + s.due_days <= :until
                     AND EXISTS (SELECT 1 FROM immunisations g WHERE g.tenant_id = p.tenant_id AND g.patient_id = p.id) AND NOT EXISTS (SELECT 1 FROM immunisations g WHERE g.tenant_id = p.tenant_id AND g.patient_id = p.id AND g.schedule_id = s.id AND g.void_reason IS NULL)
                  UNION ALL SELECT i.patient_id, i.vaccine, 'Next dose', i.next_due_on, i.next_due_on + 28 FROM immunisations i WHERE i.tenant_id = :tenantId AND i.void_reason IS NULL AND i.next_due_on <= :until
                     AND NOT EXISTS (SELECT 1 FROM immunisations g WHERE g.tenant_id = i.tenant_id AND g.patient_id = i.patient_id AND g.vaccine = i.vaccine AND g.given_on > i.given_on AND g.void_reason IS NULL)
                ) z JOIN patients p ON p.tenant_id = :tenantId AND p.id = z.patient_id WHERE TRUE""" + clinic.only() + " ORDER BY z.due_on, p.full_name LIMIT 500", clinic.reader(map("child", today.minusYears(15), "until", today.plusDays(Math.clamp(days, 0, 365)))));
    }
}
