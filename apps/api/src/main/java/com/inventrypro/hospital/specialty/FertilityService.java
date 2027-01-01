package com.inventrypro.hospital.specialty;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Couples, their treatment cycles, the embryos and the frozen store. Steps with eggs, sperm or embryos need the couple's signed consent
 * and a witness, and every embryo can be followed from the day it formed to where it went.
 */
@Service
@RequiredArgsConstructor
public class FertilityService {
    private static final List<String> STAGES = List.of("PLANNED", "MONITORING", "TRIGGERED", "COLLECTED", "LABORATORY", "TRANSFERRED", "TESTED");
    private static final Set<String> CONSENTED = Set.of("EGG_COLLECTION", "INSEMINATION", "FERTILISATION", "TRANSFER");

    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Entries entries;
    private final Numbers numbers;
    private final AuditService audit;

    public record FileForm(@NotNull Long patientId, Long partnerId, @Size(max = 160) String partnerName, Long consultantId, @NotNull @Pattern(regexp = "PRIMARY|SECONDARY|OTHER") String kind, @Min(0) @Max(600) Integer tryingMonths, @Size(max = 1000) String causes, @Size(max = 4000) String history) {}

    public record CycleForm(@NotNull @Pattern(regexp = "IVF|ICSI|IUI|FROZEN_TRANSFER|OVULATION|EGG_FREEZING") String kind, @Pattern(regexp = "OWN|DONOR") String eggSource, @Pattern(regexp = "PARTNER|DONOR|NONE") String spermSource, @Size(max = 60) String donorCode, @Size(max = 2000) String plan, LocalDate dayOne) {}

    public record ConsentForm(@NotNull LocalDate on, @Size(max = 500) String note) {}

    public record CloseForm(@NotNull @Pattern(regexp = "PREGNANT|NOT_PREGNANT|EARLY_LOSS|ECTOPIC|ALL_FROZEN|CANCELLED") String outcome, @Size(max = 1000) String note) {}

    public record TransferForm(@NotNull Entries.EntryForm entry, @NotNull @Size(min = 1, max = 6) List<@NotNull Long> embryoIds) {}

    public record EmbryosForm(@Min(1) @Max(60) int count, @NotNull LocalDate formedOn) {}

    public record Place(@NotBlank @Size(max = 40) String tank, @NotBlank @Size(max = 40) String canister, @NotBlank @Size(max = 40) String position) {}

    public record EmbryoForm(@NotNull @Pattern(regexp = "CHECKED|BIOPSIED|FROZEN|THAWED|DISCARDED") String action, Instant at, @Size(max = 60) String stage, @Size(max = 60) String grade, @Size(max = 1000) String note, Long witnessId, @jakarta.validation.Valid Place place, LocalDate keepUntil) {}

    public record FreezeForm(@NotNull @Pattern(regexp = "EGG|SPERM") String kind, boolean partner, @NotBlank @Size(max = 60) String label, @Min(1) @Max(200) int quantity, @NotNull @jakarta.validation.Valid Place place, LocalDate keepUntil, Long witnessId) {}

    public record LeaveForm(@NotNull @Pattern(regexp = "THAWED|DISCARDED|MOVED") String action, @NotBlank @Size(min = 3, max = 500) String reason, Long witnessId) {}

    // ------------------------------------------------------------------ who may open a file

    /** The couple's doctor and nurses open it as they open the chart. The laboratory opens the fertility file alone, and that is logged too. */
    private Row file(long id, boolean lock) {
        Row f = db.require("Fertility file", "SELECT * FROM fertility_files WHERE tenant_id = :tenantId AND id = :id" + (lock ? " FOR UPDATE" : ""), map("id", id));
        if (!Principals.can("clinical.chart") && Principals.can("fertility.lab")) clinic.opened(f.lng("patientId"), "FERTILITY_LAB");
        else clinic.chart(f.lng("patientId"));
        return f;
    }

    private Row person(Long id) {
        return id == null ? null : db.require("Patient", "SELECT id, patient_no, full_name, sex, date_of_birth, phone, blood_group FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    // ------------------------------------------------------------------ files

    private static final String LIST = """
            SELECT f.id, f.file_no, f.patient_id, p.full_name AS patient_name, p.patient_no, p.phone, p.date_of_birth, COALESCE(q.full_name, f.partner_name) AS partner_name, f.partner_id, f.kind, f.trying_months, f.status, f.opened_on, c.full_name AS consultant_name,
                   y.id AS cycle_id, y.cycle_no, y.kind AS cycle_kind, y.stage, y.day_one, y.outcome, y.consent_on,
                   (SELECT x.next_on FROM specialty_entries x WHERE x.tenant_id = f.tenant_id AND x.file_id = f.id AND x.void_reason IS NULL AND x.next_on IS NOT NULL ORDER BY x.happened_at DESC, x.id DESC LIMIT 1) AS next_on,
                   (SELECT COUNT(*) FROM frozen_items z WHERE z.tenant_id = f.tenant_id AND z.file_id = f.id AND z.status = 'STORED') AS frozen
              FROM fertility_files f JOIN patients p ON p.tenant_id = f.tenant_id AND p.id = f.patient_id LEFT JOIN patients q ON q.tenant_id = f.tenant_id AND q.id = f.partner_id LEFT JOIN employees c ON c.tenant_id = f.tenant_id AND c.id = f.consultant_id
              LEFT JOIN LATERAL (SELECT * FROM fertility_cycles k WHERE k.tenant_id = f.tenant_id AND k.file_id = f.id ORDER BY k.cycle_no DESC LIMIT 1) y ON TRUE WHERE f.tenant_id = :tenantId""";

    /** OPEN, CLOSED, or CYCLE for those in treatment now. */
    @Transactional(readOnly = true)
    public List<Row> files(String show, String q) {
        clinic.clinician(true);
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        String where = "CLOSED".equals(show) ? " AND f.status = 'CLOSED'" : "CYCLE".equals(show) ? " AND f.status = 'OPEN' AND y.stage IS NOT NULL AND y.stage <> 'CLOSED'" : " AND f.status = 'OPEN'";
        return db.list(LIST + where + " AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR f.file_no ILIKE :like OR COALESCE(q.full_name, f.partner_name) ILIKE :like)" + clinic.only() + " ORDER BY next_on NULLS LAST, f.id DESC LIMIT 500", clinic.reader(map("like", like)));
    }

    @Transactional
    public List<Row> patient(long patientId) {
        clinic.chart(patientId);
        return db.list(LIST + " AND (f.patient_id = :p OR f.partner_id = :p) ORDER BY f.id DESC", map("p", patientId));
    }

    @Transactional
    public Row open(long id) {
        Row f = file(id, false);
        Map<String, Object> p = map("f", id);
        List<Row> cycles = db.list("SELECT c.*, (SELECT g.id FROM pregnancies g WHERE g.tenant_id = c.tenant_id AND g.cycle_id = c.id ORDER BY g.id DESC LIMIT 1) AS pregnancy_id FROM fertility_cycles c WHERE c.tenant_id = :tenantId AND c.file_id = :f ORDER BY c.cycle_no DESC", p);
        List<Row> embryos = db.list("SELECT e.*, c.cycle_no FROM embryos e JOIN fertility_cycles c ON c.tenant_id = e.tenant_id AND c.id = e.cycle_id WHERE e.tenant_id = :tenantId AND e.file_id = :f ORDER BY e.cycle_id DESC, e.id", p);
        List<Row> steps = db.list("SELECT v.* FROM embryo_events v JOIN embryos e ON e.tenant_id = v.tenant_id AND e.id = v.embryo_id WHERE v.tenant_id = :tenantId AND e.file_id = :f ORDER BY v.id", p);
        embryos.forEach(e -> e.put("steps", steps.stream().filter(s -> s.lng("embryoId").equals(e.lng("id"))).toList()));
        return f.with("patient", person(f.lng("patientId"))).with("partner", person(f.lng("partnerId"))).with("consultantName", f.lng("consultantId") == null ? null : db.require("Doctor", "SELECT full_name FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", f.lng("consultantId"))).str("fullName"))
                .with("cycles", cycles).with("entries", entries.list("x.file_id = :f", map("f", id))).with("embryos", embryos).with("frozen", db.list("SELECT z.*, p.full_name AS owner_name FROM frozen_items z JOIN patients p ON p.tenant_id = z.tenant_id AND p.id = z.patient_id WHERE z.tenant_id = :tenantId AND z.file_id = :f ORDER BY z.status = 'STORED' DESC, z.id DESC", p)).with("events", clinic.events("FERTILITY", id));
    }

    private Map<String, Object> columns(FileForm f) {
        if (Objects.equals(f.partnerId(), f.patientId())) throw ApiException.rule("PARTNER", "Choose somebody else as the partner.");
        Row p = clinic.active(f.patientId());
        if ("MALE".equals(p.str("sex"))) throw ApiException.rule("PATIENT", "Open the file in the woman's name, and add her partner to it.");
        if (f.partnerId() != null) clinic.active(f.partnerId());
        if (f.consultantId() != null) clinic.person(f.consultantId());
        return map("partner_id", f.partnerId(), "partner_name", Clinic.text(f.partnerName()), "consultant_id", f.consultantId(), "kind", f.kind(), "trying_months", f.tryingMonths(), "causes", Clinic.text(f.causes()), "history", Clinic.text(f.history()));
    }

    @Transactional
    public DocRef create(FileForm f) {
        Principals.requirePermission("fertility.care", "Your role does not open fertility files.");
        clinic.chart(f.patientId());
        Map<String, Object> c = columns(f);
        String no = numbers.next(DocType.FERTILITY_FILE);
        c.putAll(map("file_no", no, "patient_id", f.patientId(), "opened_on", staff.today()));
        long id;
        try {
            id = db.insertDoc("fertility_files", c);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("FILE_OPEN", "This patient already has a fertility file open.");
        }
        clinic.event("FERTILITY", id, "OPENED", null, "OPEN", null);
        audit.record("FERTILITY_FILE", "PATIENT", f.patientId(), staff.actor() + " opened fertility file " + no);
        return new DocRef(id, no);
    }

    @Transactional
    public void change(long id, FileForm f) {
        Principals.requirePermission("fertility.care", "Your role does not change fertility files.");
        Row old = openFile(id);
        if (!Objects.equals(old.lng("patientId"), f.patientId())) throw ApiException.badRequest("PATIENT", "A file cannot be moved to another patient.");
        Map<String, Object> c = columns(f);
        if (!Objects.equals(old.lng("partnerId"), f.partnerId()) && db.count("SELECT COUNT(*) FROM fertility_cycles WHERE tenant_id = :tenantId AND file_id = :f AND stage <> 'CLOSED'", map("f", id)) > 0) throw ApiException.rule("CYCLE_OPEN", "The partner cannot be changed while a cycle is open.");
        StringBuilder set = new StringBuilder();
        c.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        c.putAll(map("id", id, "now", Clock.now()));
        db.update("UPDATE fertility_files SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
        clinic.event("FERTILITY", id, "CHANGED", null, null, Clinic.cut("Before: " + old.str("kind").toLowerCase() + "; " + Objects.toString(old.str("causes"), "no cause written") + "; " + Objects.toString(old.str("history"), "no history written"), 1000));
    }

    @Transactional
    public void close(long id, String reason) {
        Principals.requirePermission("fertility.care", "Your role does not close fertility files.");
        openFile(id);
        if (db.count("SELECT COUNT(*) FROM fertility_cycles WHERE tenant_id = :tenantId AND file_id = :f AND stage <> 'CLOSED'", map("f", id)) > 0) throw ApiException.rule("CYCLE_OPEN", "Close the cycle first.");
        db.update("UPDATE fertility_files SET status = 'CLOSED', closed_on = :on, close_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("on", staff.today(), "r", reason.trim(), "now", Clock.now(), "id", id));
        clinic.event("FERTILITY", id, "CLOSED", "OPEN", "CLOSED", reason.trim());
    }

    private Row openFile(long id) {
        Row f = file(id, true);
        if (!"OPEN".equals(f.str("status"))) throw ApiException.conflict("FILE_CLOSED", "This fertility file is closed.");
        return f;
    }

    // ------------------------------------------------------------------ cycles

    @Transactional
    public long start(long fileId, CycleForm f) {
        Principals.requirePermission("fertility.care", "Your role does not start cycles.");
        Row file = openFile(fileId);
        boolean donor = "DONOR".equals(f.eggSource()) || "DONOR".equals(f.spermSource());
        if (donor && Clinic.text(f.donorCode()) == null) throw ApiException.rule("DONOR", "Enter the donor's code. Do not write the donor's name.");
        if (f.dayOne() != null && f.dayOne().isAfter(staff.today().plusDays(60))) throw ApiException.rule("DATE", "Check the first day of the cycle.");
        int no = (int) db.count("SELECT COALESCE(MAX(cycle_no), 0) FROM fertility_cycles WHERE tenant_id = :tenantId AND file_id = :f", map("f", fileId)) + 1;
        long id;
        try {
            id = db.insertDoc("fertility_cycles", map("file_id", fileId, "cycle_no", no, "kind", f.kind(), "egg_source", f.eggSource() == null ? "OWN" : f.eggSource(), "sperm_source", "EGG_FREEZING".equals(f.kind()) ? "NONE" : f.spermSource() == null ? "PARTNER" : f.spermSource(), "donor_code", donor ? Clinic.text(f.donorCode()) : null, "plan", Clinic.text(f.plan()), "day_one", f.dayOne(), "started_by_name", staff.actor()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CYCLE_OPEN", "There is already a cycle open. Close it first.");
        }
        clinic.event("FERTILITY", fileId, "CYCLE_STARTED", null, "PLANNED", "Cycle " + no);
        audit.record("FERTILITY_CYCLE", "PATIENT", file.lng("patientId"), staff.actor() + " started cycle " + no + " of " + file.str("fileNo"));
        return id;
    }

    /** The cycle, locked, with its file checked and open. */
    private Row cycle(long id) {
        Row c = db.require("Cycle", "SELECT * FROM fertility_cycles WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        Row f = openFile(c.lng("fileId"));
        c = db.require("Cycle", "SELECT * FROM fertility_cycles WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if ("CLOSED".equals(c.str("stage"))) throw ApiException.conflict("CYCLE_CLOSED", "This cycle is closed.");
        return c.with("file", f);
    }

    private static void consented(Row cycle) {
        if (cycle.get("consentOn") == null) throw ApiException.rule("CONSENT", "Record the signed consent for this cycle first.");
    }

    @Transactional
    public void consent(long id, ConsentForm f) {
        Principals.requirePermission("fertility.care", "Your role does not record consent.");
        Row c = cycle(id);
        if (c.get("consentOn") != null) throw ApiException.conflict("CONSENTED", "Consent for this cycle is already recorded.");
        if (f.on().isAfter(staff.today())) throw ApiException.rule("DATE", "The consent cannot be dated in the future.");
        db.update("UPDATE fertility_cycles SET consent_on = :on, consent_note = :n, consent_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("on", f.on(), "n", Clinic.text(f.note()), "by", staff.actor(), "now", Clock.now(), "id", id));
        clinic.event("FERTILITY", c.lng("fileId"), "CONSENT", null, null, "Cycle " + c.integer("cycleNo") + ", signed " + f.on());
    }

    private Entries.About about(Row c) {
        Row f = (Row) c.get("file");
        return new Entries.About(f.lng("patientId"), null, f.lng("id"), c.lng("id"), null);
    }

    private long done(long cycle, String kind) {
        return db.count("SELECT COUNT(*) FROM specialty_entries WHERE tenant_id = :tenantId AND cycle_id = :c AND kind = :k AND void_reason IS NULL", map("c", cycle, "k", kind));
    }

    @Transactional
    public long add(long cycleId, Entries.EntryForm f) {
        RecordForms.Form form = RecordForms.of(f.kind());
        if (!"CYCLE".equals(form.of())) throw ApiException.badRequest("KIND", "That entry does not belong to a cycle.");
        if ("TRANSFER".equals(f.kind())) throw ApiException.badRequest("KIND", "Choose the embryos with the transfer.");
        return save(cycle(cycleId), f);
    }

    private long save(Row c, Entries.EntryForm f) {
        long id = c.lng("id");
        String kind = c.str("kind");
        if (CONSENTED.contains(f.kind())) consented(c);
        if ("INSEMINATION".equals(f.kind()) && !List.of("IUI", "OVULATION").contains(kind)) throw ApiException.rule("KIND", "Insemination is for an IUI cycle.");
        if (List.of("EGG_COLLECTION", "FERTILISATION").contains(f.kind()) && List.of("IUI", "OVULATION", "FROZEN_TRANSFER").contains(kind) && !("FROZEN_TRANSFER".equals(kind) && "FERTILISATION".equals(f.kind()))) throw ApiException.rule("KIND", "That step is not part of this kind of cycle.");
        if (List.of("EGG_COLLECTION", "INSEMINATION").contains(f.kind()) && done(id, f.kind()) > 0) throw ApiException.conflict("ALREADY_DONE", "That is already recorded for this cycle. Cross it out first if it was wrong.");
        if ("FERTILISATION".equals(f.kind())) {
            Map<String, Object> d = RecordForms.clean(RecordForms.of("FERTILISATION"), f.data());
            if (((BigDecimal) d.get("fertilised")).compareTo((BigDecimal) d.get("treated")) > 0) throw ApiException.rule("COUNT", "More eggs cannot have fertilised than were treated.");
        }
        long entry = entries.add(f, about(c));
        restage(id);
        return entry;
    }

    /** The stage is the furthest step recorded, so crossing one out takes the cycle back. */
    private void restage(long cycle) {
        int at = db.count("SELECT COUNT(*) FROM embryos WHERE tenant_id = :tenantId AND cycle_id = :c", map("c", cycle)) > 0 ? STAGES.indexOf("LABORATORY") : 0;
        for (Row x : db.list("SELECT DISTINCT kind FROM specialty_entries WHERE tenant_id = :tenantId AND cycle_id = :c AND void_reason IS NULL", map("c", cycle))) at = Math.max(at, STAGES.indexOf(RecordForms.of(x.str("kind")).stage()));
        db.update("UPDATE fertility_cycles SET stage = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND stage <> 'CLOSED'", map("s", STAGES.get(at), "now", Clock.now(), "id", cycle));
    }

    @Transactional
    public long transfer(long cycleId, TransferForm f) {
        if (!"TRANSFER".equals(f.entry().kind())) throw ApiException.badRequest("KIND", "That is not a transfer.");
        Row c = cycle(cycleId);
        if (done(cycleId, "TRANSFER") > 0) throw ApiException.conflict("ALREADY_DONE", "A transfer is already recorded for this cycle.");
        Set<Long> ids = new LinkedHashSet<>(f.embryoIds());
        List<Row> chosen = db.list("SELECT * FROM embryos WHERE tenant_id = :tenantId AND file_id = :f AND id IN (:ids) ORDER BY id FOR UPDATE", map("f", c.lng("fileId"), "ids", ids));
        if (chosen.size() != ids.size()) throw ApiException.rule("EMBRYO", "An embryo chosen does not belong to this couple.");
        for (Row e : chosen) if (!"GROWING".equals(e.str("status"))) throw ApiException.rule("EMBRYO", "Embryo " + e.str("label") + " is not in the laboratory. " + ("FROZEN".equals(e.str("status")) ? "Thaw it first." : ""));
        long entry = save(c, f.entry());
        Instant at = f.entry().at() == null ? Clock.now() : f.entry().at();
        Row w = entries.witness(f.entry().witnessId());
        for (Row e : chosen) {
            db.update("UPDATE embryos SET status = 'TRANSFERRED', used_cycle_id = :c, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("c", cycleId, "now", Clock.now(), "id", e.lng("id")));
            step(e.lng("id"), "TRANSFERRED", at, e.str("stage"), e.str("grade"), "Cycle " + c.integer("cycleNo"), w);
        }
        return entry;
    }

    @Transactional
    public void finish(long id, CloseForm f) {
        Principals.requirePermission("fertility.care", "Your role does not close cycles.");
        Row c = cycle(id);
        if (db.count("SELECT COUNT(*) FROM embryos WHERE tenant_id = :tenantId AND file_id = :f AND status = 'GROWING'", map("f", c.lng("fileId"))) > 0) throw ApiException.rule("EMBRYOS_LEFT", "Some embryos are still in the laboratory. Freeze or discard them first.");
        boolean placed = done(id, "TRANSFER") + done(id, "INSEMINATION") > 0;
        if (List.of("NOT_PREGNANT", "EARLY_LOSS", "ECTOPIC", "PREGNANT").contains(f.outcome()) && done(id, "PREGNANCY_TEST") == 0) throw ApiException.rule("NO_TEST", "Record the pregnancy test first.");
        if ("ALL_FROZEN".equals(f.outcome()) && placed) throw ApiException.rule("OUTCOME", "There was a transfer in this cycle, so not everything was frozen.");
        if ("CANCELLED".equals(f.outcome()) && Clinic.text(f.note()) == null) throw ApiException.rule("REASON", "Say why the cycle was cancelled.");
        db.update("UPDATE fertility_cycles SET stage = 'CLOSED', outcome = :o, outcome_note = :n, closed_on = :on, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("o", f.outcome(), "n", Clinic.text(f.note()), "on", staff.today(), "now", Clock.now(), "id", id));
        clinic.event("FERTILITY", c.lng("fileId"), "CYCLE_CLOSED", c.str("stage"), f.outcome(), "Cycle " + c.integer("cycleNo"));
        audit.record("FERTILITY_CYCLE_CLOSED", "PATIENT", ((Row) c.get("file")).lng("patientId"), staff.actor() + " closed cycle " + c.integer("cycleNo"));
    }

    /** Tests kept with the couple rather than a cycle. Semen is the partner's own result when the partner is registered. */
    @Transactional
    public long test(long fileId, Entries.EntryForm f, boolean partner) {
        if (!"FILE".equals(RecordForms.of(f.kind()).of())) throw ApiException.badRequest("KIND", "That entry does not belong here.");
        Row file = openFile(fileId);
        boolean his = ("SEMEN".equals(f.kind()) || partner) && file.lng("partnerId") != null;
        return entries.add(f, new Entries.About(his ? file.lng("partnerId") : file.lng("patientId"), null, fileId, null, null));
    }

    @Transactional
    public void strike(long entry, String reason) {
        Row e = entries.find(entry);
        if (e.lng("fileId") == null) throw ApiException.notFound("Entry");
        if (e.lng("cycleId") == null) {
            file(e.lng("fileId"), true);
            entries.strike(e, reason);
            return;
        }
        Row c = cycle(e.lng("cycleId"));
        if ("FERTILISATION".equals(e.str("kind")) && db.count("SELECT COUNT(*) FROM embryos WHERE tenant_id = :tenantId AND cycle_id = :c", map("c", c.lng("id"))) > 0) throw ApiException.rule("EMBRYOS", "Embryos were already listed from this check, so it cannot be crossed out.");
        entries.strike(e, reason);
        if ("TRANSFER".equals(e.str("kind"))) for (Row x : db.list("SELECT id FROM embryos WHERE tenant_id = :tenantId AND used_cycle_id = :c AND status = 'TRANSFERRED' ORDER BY id FOR UPDATE", map("c", c.lng("id")))) {
            db.update("UPDATE embryos SET status = 'GROWING', used_cycle_id = NULL, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", x.lng("id")));
            step(x.lng("id"), "TRANSFER_VOID", Clock.now(), null, null, reason.trim(), null);
        }
        restage(c.lng("id"));
    }

    // ------------------------------------------------------------------ embryos

    private void lab() {
        Principals.requirePermission("fertility.lab", "Only the fertility laboratory records this.");
    }

    private void step(long embryo, String action, Instant at, String stage, String grade, String note, Row w) {
        db.insert("embryo_events", map("embryo_id", embryo, "action", action, "happened_at", at, "stage", Clinic.text(stage), "grade", Clinic.text(grade), "note", Clinic.text(note), "by_name", staff.actor(), "witness_id", w == null ? null : w.lng("id"), "witness_name", w == null ? null : w.str("fullName"), "created_at", Clock.now()));
    }

    @Transactional
    public int embryos(long cycleId, EmbryosForm f) {
        lab();
        Row c = cycle(cycleId);
        consented(c);
        if (f.formedOn().isAfter(staff.today())) throw ApiException.rule("DATE", "The date cannot be in the future.");
        long had = db.count("SELECT COUNT(*) FROM embryos WHERE tenant_id = :tenantId AND cycle_id = :c", map("c", cycleId)), most = db.decimal("SELECT COALESCE(SUM((data ->> 'fertilised')::numeric), 0) FROM specialty_entries WHERE tenant_id = :tenantId AND cycle_id = :c AND kind = 'FERTILISATION' AND void_reason IS NULL", map("c", cycleId)).longValue();
        if (most == 0) throw ApiException.rule("FERTILISATION", "Record the fertilisation check first.");
        if (had + f.count() > most) throw ApiException.rule("TOO_MANY", "The fertilisation check counted " + most + ", and " + had + " are already listed.");
        for (long i = had + 1; i <= had + f.count(); i++) {
            long id = db.insertDoc("embryos", map("file_id", c.lng("fileId"), "cycle_id", cycleId, "label", c.integer("cycleNo") + "-" + i, "formed_on", f.formedOn()));
            step(id, "FORMED", clinic.at(f.formedOn(), java.time.LocalTime.NOON).isAfter(Clock.now()) ? Clock.now() : clinic.at(f.formedOn(), java.time.LocalTime.NOON), null, null, null, null);
        }
        restage(cycleId);
        return f.count();
    }

    @Transactional
    public void embryo(long id, EmbryoForm f) {
        lab();
        long fileId = db.require("Embryo", "SELECT file_id FROM embryos WHERE tenant_id = :tenantId AND id = :id", map("id", id)).lng("fileId");
        Row file = openFile(fileId);
        Row e = db.require("Embryo", "SELECT * FROM embryos WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        String s = e.str("status"), a = f.action();
        boolean frozen = "FROZEN".equals(s);
        if ("THAWED".equals(a) ? !frozen : "DISCARDED".equals(a) ? !frozen && !"GROWING".equals(s) : !"GROWING".equals(s)) throw ApiException.rule("EMBRYO", "Embryo " + e.str("label") + " is " + s.toLowerCase() + ", so that cannot be recorded.");
        Instant at = f.at() == null ? Clock.now() : f.at();
        if (at.isAfter(Clock.now().plusSeconds(300)) || at.isBefore(clinic.at(e.date("formedOn"), java.time.LocalTime.MIN))) throw ApiException.rule("DATE", "Check the date and time.");
        Row w = "CHECKED".equals(a) ? null : entries.witness(f.witnessId());
        if ("DISCARDED".equals(a) && Clinic.text(f.note()) == null) throw ApiException.rule("REASON", "Say why it is discarded.");
        if ("THAWED".equals(a)) {
            Row c = db.one("SELECT * FROM fertility_cycles WHERE tenant_id = :tenantId AND file_id = :f AND stage <> 'CLOSED'", map("f", fileId)).orElseThrow(() -> ApiException.rule("NO_CYCLE", "Start a cycle before thawing an embryo."));
            consented(c);
        }
        if ("FROZEN".equals(a)) {
            if (f.place() == null) throw ApiException.rule("PLACE", "Say where it is kept: the tank, canister and position.");
            keep(file, file.lng("patientId"), "EMBRYO", id, e.str("label"), 1, f.place(), f.keepUntil(), at.atZone(staff.zone()).toLocalDate(), w);
        }
        if (frozen) db.update("UPDATE frozen_items SET status = :s, ended_on = :on, ended_reason = :r, ended_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND embryo_id = :id AND status = 'STORED'", map("s", a, "on", staff.today(), "r", Clinic.cut(Clinic.text(f.note()) == null ? "Thawed for treatment" : f.note().trim(), 500), "by", staff.actor(), "now", Clock.now(), "id", id));
        db.update("UPDATE embryos SET status = :s, stage = COALESCE(:stage, stage), grade = COALESCE(:grade, grade), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", switch (a) {
            case "FROZEN", "DISCARDED" -> a;
            default -> "GROWING";
        }, "stage", Clinic.text(f.stage()), "grade", Clinic.text(f.grade()), "now", Clock.now(), "id", id));
        step(id, a, at, f.stage(), f.grade(), f.place() == null ? f.note() : f.place().tank().trim() + " / " + f.place().canister().trim() + " / " + f.place().position().trim() + (Clinic.text(f.note()) == null ? "" : ". " + f.note().trim()), w);
        audit.record("EMBRYO_" + a, "PATIENT", file.lng("patientId"), staff.actor() + " recorded embryo " + e.str("label") + " of " + file.str("fileNo") + ": " + a.toLowerCase());
    }

    // ------------------------------------------------------------------ the frozen store

    private long keep(Row file, long owner, String kind, Long embryo, String label, int quantity, Place at, LocalDate until, LocalDate on, Row w) {
        if (until != null && !until.isAfter(on)) throw ApiException.rule("KEEP_UNTIL", "The storage consent must end after today.");
        try {
            return db.insertDoc("frozen_items", map("file_id", file.lng("id"), "patient_id", owner, "kind", kind, "embryo_id", embryo, "label", label.trim(), "quantity", quantity, "tank", at.tank().trim(), "canister", at.canister().trim(), "position", at.position().trim(), "frozen_on", on, "keep_until", until, "frozen_by_name", staff.actor(),
                    "witness_id", w.lng("id"), "witness_name", w.str("fullName")));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PLACE_TAKEN", "Something is already kept at that position.");
        }
    }

    @Transactional
    public long freeze(long fileId, FreezeForm f) {
        lab();
        Row file = openFile(fileId);
        boolean his = "SPERM".equals(f.kind()) && f.partner();
        if (his && file.lng("partnerId") == null) throw ApiException.rule("PARTNER", "Register the partner as a patient and add them to the file first, so the sample is kept in their own name.");
        long id = keep(file, his ? file.lng("partnerId") : file.lng("patientId"), f.kind(), null, f.label(), f.quantity(), f.place(), f.keepUntil(), staff.today(), entries.witness(f.witnessId()));
        audit.record("FROZEN", "PATIENT", his ? file.lng("partnerId") : file.lng("patientId"), staff.actor() + " froze " + f.quantity() + " " + f.kind().toLowerCase() + " for " + file.str("fileNo"));
        return id;
    }

    /** Out of the store for use, discarded, or sent to another clinic. Embryos are thawed and discarded from the embryo itself. */
    @Transactional
    public void takeOut(long id, LeaveForm f) {
        lab();
        long fileId = db.require("Frozen item", "SELECT file_id FROM frozen_items WHERE tenant_id = :tenantId AND id = :id", map("id", id)).lng("fileId");
        Row file = file(fileId, true);
        Row i = db.require("Frozen item", "SELECT * FROM frozen_items WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"STORED".equals(i.str("status"))) throw ApiException.conflict("NOT_STORED", "That has already left the store.");
        Row w = entries.witness(f.witnessId());
        if (i.lng("embryoId") != null) {
            if (!"MOVED".equals(f.action())) throw ApiException.rule("EMBRYO", "Thaw or discard it from the embryo's own record.");
            db.update("UPDATE embryos SET status = 'MOVED', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", i.lng("embryoId")));
            step(i.lng("embryoId"), "MOVED", Clock.now(), null, null, f.reason(), w);
        }
        db.update("UPDATE frozen_items SET status = :s, ended_on = :on, ended_reason = :r, ended_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", f.action(), "on", staff.today(), "r", f.reason().trim(), "by", staff.actor(), "now", Clock.now(), "id", id));
        clinic.event("FROZEN", id, f.action(), "STORED", f.action(), f.reason().trim() + ". Witness: " + w.str("fullName"));
        audit.record("FROZEN_" + f.action(), "PATIENT", i.lng("patientId"), staff.actor() + " took " + i.str("kind").toLowerCase() + " " + i.str("label") + " of " + file.str("fileNo") + " out of the store: " + f.reason().trim());
    }

    /** What is in the tanks, with the storage consents that end soonest first. */
    @Transactional(readOnly = true)
    public List<Row> store() {
        clinic.clinician(true);
        return db.list("SELECT z.id, z.file_id, z.kind, z.label, z.quantity, z.tank, z.canister, z.position, z.frozen_on, z.keep_until, z.embryo_id, z.witness_name, z.frozen_by_name, f.file_no, p.full_name AS owner_name, p.patient_no, CAST(z.keep_until - CAST(:today AS date) AS int) AS days_left FROM frozen_items z JOIN fertility_files f ON f.tenant_id = z.tenant_id AND f.id = z.file_id JOIN patients p ON p.tenant_id = f.tenant_id AND p.id = f.patient_id WHERE z.tenant_id = :tenantId AND z.status = 'STORED'"
                + clinic.only() + " ORDER BY z.keep_until NULLS LAST, z.tank, z.canister, z.position LIMIT 2000", clinic.reader(map("today", staff.today())));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> figures(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || from.plusYears(5).isBefore(to)) throw ApiException.rule("DATE_RANGE", "Check the dates.");
        Map<String, Object> p = map("from", from, "to", to, "a", clinic.at(from, java.time.LocalTime.MIN), "b", clinic.at(to.plusDays(1), java.time.LocalTime.MIN), "soon", staff.today().plusDays(60));
        Row now = db.require("Figures", """
                SELECT (SELECT COUNT(*) FROM fertility_files WHERE tenant_id = :tenantId AND status = 'OPEN') AS couples, (SELECT COUNT(*) FROM fertility_cycles WHERE tenant_id = :tenantId AND stage <> 'CLOSED') AS in_treatment,
                       (SELECT COUNT(*) FROM frozen_items WHERE tenant_id = :tenantId AND status = 'STORED' AND kind = 'EMBRYO') AS frozen_embryos, (SELECT COUNT(*) FROM frozen_items WHERE tenant_id = :tenantId AND status = 'STORED' AND keep_until <= :soon) AS consent_ending,
                       (SELECT COUNT(*) FROM specialty_entries WHERE tenant_id = :tenantId AND kind = 'EGG_COLLECTION' AND void_reason IS NULL AND happened_at >= :a AND happened_at < :b) AS collections, (SELECT COUNT(*) FROM specialty_entries WHERE tenant_id = :tenantId AND kind = 'TRANSFER' AND void_reason IS NULL AND happened_at >= :a AND happened_at < :b) AS transfers,
                       (SELECT COUNT(DISTINCT x.cycle_id) FROM specialty_entries x JOIN fertility_cycles c ON c.tenant_id = x.tenant_id AND c.id = x.cycle_id WHERE x.tenant_id = :tenantId AND x.kind = 'TRANSFER' AND x.void_reason IS NULL AND x.happened_at >= :a AND x.happened_at < :b AND c.outcome IS NOT NULL) AS transfers_known,
                       (SELECT COUNT(DISTINCT x.cycle_id) FROM specialty_entries x JOIN fertility_cycles c ON c.tenant_id = x.tenant_id AND c.id = x.cycle_id WHERE x.tenant_id = :tenantId AND x.kind = 'TRANSFER' AND x.void_reason IS NULL AND x.happened_at >= :a AND x.happened_at < :b AND c.outcome = 'PREGNANT') AS transfers_pregnant""", p);
        return map("now", now, "kinds", db.list("SELECT kind AS name, COUNT(*) AS value FROM fertility_cycles WHERE tenant_id = :tenantId AND created_at >= :a AND created_at < :b GROUP BY 1 ORDER BY 2 DESC, 1", p), "outcomes", db.list("SELECT outcome AS name, COUNT(*) AS value FROM fertility_cycles WHERE tenant_id = :tenantId AND closed_on BETWEEN :from AND :to GROUP BY 1 ORDER BY 2 DESC, 1", p));
    }
}
