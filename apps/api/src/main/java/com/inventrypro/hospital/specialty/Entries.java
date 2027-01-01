package com.inventrypro.hospital.specialty;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Saves, lists and crosses out the entries of {@link RecordForms}. Who may open the patient is decided by the service that calls it. */
@Component
@RequiredArgsConstructor
public class Entries {
    private final TenantDb db;
    private final Staff staff;
    private final Clinic clinic;
    private final AuditService audit;

    public record EntryForm(@NotBlank @Size(max = 20) String kind, Instant at, @NotNull Map<String, Object> data, LocalDate nextOn, Long witnessId) {}

    /** What the entry is about. Only one of pregnancy and file is set; a cycle comes with its file. */
    record About(long patient, Long pregnancy, Long file, Long cycle, LocalDate notBefore) {}

    long add(EntryForm f, About a) {
        RecordForms.Form form = RecordForms.of(f.kind());
        allowed(form);
        Instant at = f.at() == null ? Clock.now() : f.at(), now = Clock.now();
        if (at.isAfter(now.plus(Duration.ofMinutes(5)))) throw ApiException.rule("FUTURE", "Choose a time that has passed.");
        if (a.notBefore() != null && at.isBefore(a.notBefore().atStartOfDay(staff.zone()).toInstant())) throw ApiException.rule("TOO_EARLY", "That is before this record began, on " + a.notBefore() + ".");
        if (f.nextOn() != null && f.nextOn().isBefore(at.atZone(staff.zone()).toLocalDate())) throw ApiException.rule("NEXT", "The next visit cannot be before this one.");
        Row w = form.witness() ? witness(f.witnessId()) : null;
        long id = db.insertDoc("specialty_entries", map("kind", form.kind(), "patient_id", a.patient(), "pregnancy_id", a.pregnancy(), "file_id", a.file(), "cycle_id", a.cycle(), "happened_at", at, "data", SqlRows.json(RecordForms.clean(form, f.data())), "next_on", f.nextOn(), "author_name", staff.actor(),
                "witness_id", w == null ? null : w.lng("id"), "witness_name", w == null ? null : w.str("fullName")));
        audit.record("SPECIALTY_ENTRY", "PATIENT", a.patient(), staff.actor() + " recorded: " + form.label().toLowerCase());
        return id;
    }

    static void allowed(RecordForms.Form form) {
        // An embryo transfer and an egg collection are done together by the doctor and the laboratory, so either may write them.
        boolean both = List.of("EGG_COLLECTION", "TRANSFER", "INSEMINATION").contains(form.kind()) && Principals.can("fertility.lab");
        if (!both) Principals.requirePermission(form.does(), "Your role does not record this.");
    }

    /** A second member of staff who saw it, never the person recording. */
    Row witness(Long id) {
        if (id == null) throw ApiException.rule("WITNESS", "Choose the colleague who witnessed this.");
        Row w = clinic.person(id);
        if (Objects.equals(w.lng("userId"), Principals.userIdOrNull()) && w.lng("userId") != null) throw ApiException.rule("WITNESS", "Somebody other than you must be the witness.");
        return w;
    }

    Row find(long id) {
        return db.require("Entry", "SELECT * FROM specialty_entries WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    List<Row> list(String where, Map<String, Object> p) {
        p.put("me", Principals.userIdOrNull());
        return db.list("SELECT x.id, x.kind, x.patient_id, x.pregnancy_id, x.file_id, x.cycle_id, x.happened_at, x.data, x.next_on, x.author_name, x.witness_name, x.void_reason, x.voided_by_name, (x.created_by = :me) AS mine FROM specialty_entries x WHERE x.tenant_id = :tenantId AND " + where + " ORDER BY x.happened_at DESC, x.id DESC LIMIT 1000", p);
    }

    /** It stays where it was, crossed out with the reason. Only its writer can do it. */
    void strike(Row e, String reason) {
        clinic.mine(e.lng("createdBy"), "entry");
        if (e.get("voidReason") != null) throw ApiException.conflict("ALREADY_VOID", "This was already crossed out.");
        db.update("UPDATE specialty_entries SET void_reason = :r, voided_by_name = :by, voided_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("r", reason.trim(), "by", staff.actor(), "now", Clock.now(), "id", e.lng("id")));
        audit.record("SPECIALTY_ENTRY_VOIDED", "PATIENT", e.lng("patientId"), staff.actor() + " crossed out " + RecordForms.of(e.str("kind")).label().toLowerCase() + ": " + reason.trim());
    }
}
