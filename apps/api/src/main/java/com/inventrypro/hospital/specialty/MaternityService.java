package com.inventrypro.hospital.specialty;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.PatientService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.common.DocType;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Pregnancies from booking to the checks after birth, the babies, and gynaecology. Opening one is opening the patient's chart. */
@Service
@RequiredArgsConstructor
public class MaternityService {
    /** The usual length of a pregnancy counted from the last period, and from fertilisation. Used only to work out a date the clinician can change. */
    private static final int TERM = 280, FROM_FERTILISATION = 266;

    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Entries entries;
    private final PatientService patients;
    private final Numbers numbers;
    private final AuditService audit;

    public record PregnancyForm(@NotNull Long patientId, Long cycleId, Long clinicianId, LocalDate lastPeriod, LocalDate dueOn, @Pattern(regexp = "PERIOD|SCAN|TRANSFER") String dueFrom, @Min(0) @Max(30) Integer timesPregnant, @Min(0) @Max(25) Integer timesDelivered, @Size(max = 4000) String earlier,
                                @Pattern(regexp = "NORMAL|HIGH") String risk, @Size(max = 1000) String riskReason, @Size(max = 1000) String birthPlan, @Size(max = 160) String partnerName) {}

    public record Baby(@NotNull Instant bornAt, @NotNull @Pattern(regexp = "FEMALE|MALE|OTHER") String sex, @NotNull @Pattern(regexp = "LIVE|STILLBORN|DIED") String outcome, @Min(100) @Max(9000) Integer weightG, @DecimalMin("10") @DecimalMax("80") BigDecimal lengthCm,
                       @DecimalMin("10") @DecimalMax("60") BigDecimal headCm, @Min(0) @Max(10) Integer apgar1, @Min(0) @Max(10) Integer apgar5, @Min(0) @Max(10) Integer apgar10, @Size(max = 1000) String notes) {}

    public record BirthForm(@NotNull Map<String, Object> data, @NotEmpty @Size(max = 9) List<@Valid @NotNull Baby> babies) {}

    public record EndForm(@NotNull @Pattern(regexp = "MISCARRIAGE|ECTOPIC|ENDED_MEDICALLY|CARE_ELSEWHERE|MISTAKE") String kind, @NotNull LocalDate on, @Size(max = 1000) String note) {}

    // ------------------------------------------------------------------ lists and figures

    private static final String LIST = """
            SELECT g.id, g.pregnancy_no, g.patient_id, p.full_name AS patient_name, p.patient_no, p.phone, p.date_of_birth, g.due_on, g.risk, g.risk_reason, g.status, g.ended_on, g.end_kind, g.booked_on, c.full_name AS clinician_name, g.cycle_id,
                   (SELECT MAX(x.happened_at) FROM specialty_entries x WHERE x.tenant_id = g.tenant_id AND x.pregnancy_id = g.id AND x.void_reason IS NULL) AS last_seen,
                   (SELECT x.next_on FROM specialty_entries x WHERE x.tenant_id = g.tenant_id AND x.pregnancy_id = g.id AND x.void_reason IS NULL AND x.next_on IS NOT NULL ORDER BY x.happened_at DESC, x.id DESC LIMIT 1) AS next_on,
                   (SELECT COUNT(*) FROM specialty_entries x WHERE x.tenant_id = g.tenant_id AND x.pregnancy_id = g.id AND x.void_reason IS NULL AND x.kind = 'ANTENATAL') AS visits,
                   (SELECT COUNT(*) FROM newborns b WHERE b.tenant_id = g.tenant_id AND b.pregnancy_id = g.id AND b.void_reason IS NULL) AS babies
              FROM pregnancies g JOIN patients p ON p.tenant_id = g.tenant_id AND p.id = g.patient_id LEFT JOIN employees c ON c.tenant_id = g.tenant_id AND c.id = g.clinician_id WHERE g.tenant_id = :tenantId""";

    /** EXPECTING, LABOUR, DELIVERED, ENDED, HIGH (still expecting, high risk) or MISSED (the next visit has passed without an entry). */
    @Transactional(readOnly = true)
    public List<Row> pregnancies(String show, String q) {
        clinic.clinician(false);
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        String s = show == null ? "EXPECTING" : show;
        String where = switch (s) {
            case "HIGH" -> " AND g.status IN ('EXPECTING','LABOUR') AND g.risk = 'HIGH'";
            case "MISSED" -> " AND g.status = 'EXPECTING'";
            case "LABOUR", "DELIVERED", "ENDED" -> " AND g.status = :s";
            default -> " AND g.status IN ('EXPECTING','LABOUR')";
        };
        List<Row> rows = db.list(LIST + where + " AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR g.pregnancy_no ILIKE :like)" + clinic.only() + " ORDER BY CASE WHEN g.status = 'LABOUR' THEN 0 ELSE 1 END, CASE WHEN g.ended_on IS NULL THEN g.due_on END, g.ended_on DESC, g.id LIMIT 500",
                clinic.reader(map("s", s, "like", like)));
        rows.forEach(this::age);
        LocalDate today = staff.today();
        return "MISSED".equals(s) ? rows.stream().filter(r -> r.date("nextOn") != null && r.date("nextOn").isBefore(today)).toList() : rows;
    }

    /** Weeks and days today, worked back from the date the baby is due. */
    private void age(Row g) {
        LocalDate until = g.date("endedOn") != null ? g.date("endedOn") : staff.today();
        long days = TERM - ChronoUnit.DAYS.between(until, g.date("dueOn"));
        g.put("weeks", Math.max(0, days) / 7);
        g.put("days", Math.max(0, days) % 7);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> figures(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || from.plusYears(5).isBefore(to)) throw ApiException.rule("DATE_RANGE", "Check the dates.");
        LocalDate today = staff.today();
        Map<String, Object> p = map("from", from, "to", to, "a", clinic.at(from, java.time.LocalTime.MIN), "b", clinic.at(to.plusDays(1), java.time.LocalTime.MIN), "today", today, "month", today.plusDays(30));
        Row now = db.require("Figures", """
                SELECT COUNT(*) FILTER (WHERE status IN ('EXPECTING','LABOUR')) AS expecting, COUNT(*) FILTER (WHERE status = 'LABOUR') AS in_labour, COUNT(*) FILTER (WHERE status IN ('EXPECTING','LABOUR') AND risk = 'HIGH') AS high_risk,
                       COUNT(*) FILTER (WHERE status IN ('EXPECTING','LABOUR') AND due_on BETWEEN :today AND :month) AS due_soon, COUNT(*) FILTER (WHERE status IN ('EXPECTING','LABOUR') AND due_on < :today) AS past_due, COUNT(*) FILTER (WHERE booked_on BETWEEN :from AND :to) AS booked,
                       COUNT(*) FILTER (WHERE end_kind = 'MISCARRIAGE' AND ended_on BETWEEN :from AND :to) AS miscarriages FROM pregnancies WHERE tenant_id = :tenantId""", p);
        now.putAll(db.require("Figures", "SELECT COUNT(*) FILTER (WHERE outcome <> 'STILLBORN') AS born_alive, COUNT(*) FILTER (WHERE outcome = 'STILLBORN') AS stillborn, COUNT(*) FILTER (WHERE outcome = 'DIED') AS died FROM newborns WHERE tenant_id = :tenantId AND void_reason IS NULL AND born_at >= :a AND born_at < :b", p));
        return map("now", now, "modes", db.list("SELECT data ->> 'mode' AS name, COUNT(*) AS value FROM specialty_entries WHERE tenant_id = :tenantId AND kind = 'DELIVERY' AND void_reason IS NULL AND happened_at >= :a AND happened_at < :b GROUP BY 1 ORDER BY 2 DESC, 1", p));
    }

    // ------------------------------------------------------------------ one pregnancy

    private static final Map<String, String> CHANGED = Map.of("LABOUR", "LABOUR_STARTED", "DELIVERED", "BIRTH_RECORDED", "ENDED", "PREGNANCY_CLOSED", "EXPECTING", "BACK_TO_EXPECTING");

    private Row find(long id, boolean lock) {
        Row g = db.require("Pregnancy", "SELECT * FROM pregnancies WHERE tenant_id = :tenantId AND id = :id" + (lock ? " FOR UPDATE" : ""), map("id", id));
        clinic.chart(g.lng("patientId"));
        return g;
    }

    /** The patient as shown above the record, with the allergies written down one by one. */
    private Row bar(long patientId) {
        return clinic.patient(patientId).with("allergyList", db.list("SELECT substance, reaction, severity, status FROM patient_allergies WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'ACTIVE' ORDER BY substance", map("p", patientId)));
    }

    @Transactional
    public Row open(long id) {
        find(id, false);
        Row g = db.require("Pregnancy", "SELECT g.*, c.full_name AS clinician_name FROM pregnancies g LEFT JOIN employees c ON c.tenant_id = g.tenant_id AND c.id = g.clinician_id WHERE g.tenant_id = :tenantId AND g.id = :id", map("id", id));
        age(g);
        return g.with("patient", bar(g.lng("patientId"))).with("entries", entries.list("x.pregnancy_id = :g", map("g", id)))
                .with("babies", db.list("SELECT b.*, p.full_name, p.patient_no FROM newborns b LEFT JOIN patients p ON p.tenant_id = b.tenant_id AND p.id = b.patient_id WHERE b.tenant_id = :tenantId AND b.pregnancy_id = :g AND b.void_reason IS NULL ORDER BY b.baby_no", map("g", id))).with("events", clinic.events("PREGNANCY", id));
    }

    /** Everything on a patient's own page: her pregnancies and gynaecology entries. */
    @Transactional
    public Map<String, Object> patient(long patientId) {
        clinic.chart(patientId);
        List<Row> rows = db.list(LIST + " AND g.patient_id = :p ORDER BY g.id DESC", map("p", patientId));
        rows.forEach(this::age);
        return map("patient", clinic.patient(patientId), "pregnancies", rows, "entries", entries.list("x.patient_id = :p AND x.pregnancy_id IS NULL AND x.file_id IS NULL", map("p", patientId)));
    }

    private Map<String, Object> columns(PregnancyForm f, Row cycle) {
        LocalDate due = f.dueOn();
        String from = f.dueFrom();
        if (due == null && cycle != null) {
            // Counted from fertilisation: the transfer day less the age of the embryo.
            Row t = db.one("SELECT x.happened_at, (SELECT MIN(e.formed_on) FROM embryos e WHERE e.tenant_id = x.tenant_id AND e.used_cycle_id = x.cycle_id AND e.status = 'TRANSFERRED') AS formed, (SELECT COUNT(*) FROM embryos e WHERE e.tenant_id = x.tenant_id AND e.used_cycle_id = x.cycle_id AND e.status = 'TRANSFERRED' AND e.cycle_id <> x.cycle_id) AS frozen FROM specialty_entries x WHERE x.tenant_id = :tenantId AND x.cycle_id = :c AND x.kind IN ('TRANSFER','INSEMINATION') AND x.void_reason IS NULL ORDER BY x.id DESC LIMIT 1", map("c", cycle.lng("id"))).orElse(null);
            if (t != null && t.integer("frozen") == 0) {
                LocalDate formed = t.date("formed") != null ? t.date("formed") : t.instant("happenedAt").atZone(staff.zone()).toLocalDate();
                due = formed.plusDays(FROM_FERTILISATION);
                from = "TRANSFER";
            }
        }
        if (due == null && f.lastPeriod() != null) {
            due = f.lastPeriod().plusDays(TERM);
            from = "PERIOD";
        }
        if (due == null) throw ApiException.rule("DUE_DATE", "Enter the first day of the last period, or the date the baby is due.");
        LocalDate today = staff.today();
        if (f.lastPeriod() != null && f.lastPeriod().isAfter(today)) throw ApiException.rule("DATE", "The last period cannot be in the future.");
        if (due.isBefore(today.minusDays(60)) || due.isAfter(today.plusDays(TERM))) throw ApiException.rule("DUE_DATE", "Check the dates: a baby due on " + due + " does not fit a pregnancy now.");
        if ("HIGH".equals(f.risk()) && Clinic.text(f.riskReason()) == null) throw ApiException.rule("RISK_REASON", "Say why the risk is high.");
        if (f.clinicianId() != null) clinic.person(f.clinicianId());
        return map("clinician_id", f.clinicianId(), "last_period", f.lastPeriod(), "due_on", due, "due_from", from == null ? "SCAN" : from, "times_pregnant", f.timesPregnant(), "times_delivered", f.timesDelivered(), "earlier", Clinic.text(f.earlier()), "risk", f.risk() == null ? "NORMAL" : f.risk(), "risk_reason", Clinic.text(f.riskReason()),
                "birth_plan", Clinic.text(f.birthPlan()), "partner_name", Clinic.text(f.partnerName()));
    }

    @Transactional
    public DocRef book(PregnancyForm f) {
        clinic.chart(f.patientId());
        Row p = clinic.active(f.patientId());
        if ("MALE".equals(p.str("sex"))) throw ApiException.rule("PATIENT", p.str("fullName") + " is registered as male. Correct the registration first if that is wrong.");
        Row cycle = f.cycleId() == null ? null : db.require("Cycle", "SELECT c.id, c.outcome FROM fertility_cycles c JOIN fertility_files x ON x.tenant_id = c.tenant_id AND x.id = c.file_id WHERE c.tenant_id = :tenantId AND c.id = :c AND x.patient_id = :p", map("c", f.cycleId(), "p", f.patientId()));
        Map<String, Object> c = columns(f, cycle);
        String no = numbers.next(DocType.PREGNANCY);
        c.putAll(map("pregnancy_no", no, "patient_id", f.patientId(), "cycle_id", f.cycleId(), "booked_on", staff.today()));
        long id;
        try {
            id = db.insertDoc("pregnancies", c);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_EXPECTING", p.str("fullName") + " already has a pregnancy open.");
        }
        clinic.event("PREGNANCY", id, "BOOKED", null, "EXPECTING", "Due " + c.get("due_on"));
        audit.record("PREGNANCY_BOOKED", "PATIENT", f.patientId(), staff.actor() + " booked pregnancy " + no + " for " + p.str("patientNo"));
        return new DocRef(id, no);
    }

    /** Changes the booking details. What they were before stays in the record's history. */
    @Transactional
    public void change(long id, PregnancyForm f) {
        Row g = find(id, true);
        expecting(g);
        if (!Objects.equals(g.lng("patientId"), f.patientId())) throw ApiException.badRequest("PATIENT", "A pregnancy cannot be moved to another patient.");
        Map<String, Object> c = columns(new PregnancyForm(f.patientId(), null, f.clinicianId(), f.lastPeriod(), f.dueOn(), f.dueFrom(), f.timesPregnant(), f.timesDelivered(), f.earlier(), f.risk(), f.riskReason(), f.birthPlan(), f.partnerName()), null);
        StringBuilder was = new StringBuilder(), set = new StringBuilder();
        Map<String, String> names = new LinkedHashMap<>(Map.of("due_on", "due date", "risk", "risk", "risk_reason", "reason for the risk", "last_period", "last period", "birth_plan", "birth plan", "earlier", "earlier pregnancies", "times_pregnant", "times pregnant", "times_delivered", "times delivered"));
        for (var e : names.entrySet()) {
            Object old = g.get(camel(e.getKey()));
            if (!Objects.equals(old == null ? null : String.valueOf(old), c.get(e.getKey()) == null ? null : String.valueOf(c.get(e.getKey())))) was.append(was.isEmpty() ? "Before: " : "; ").append(e.getValue()).append(" ").append(old == null ? "empty" : old);
        }
        c.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        c.putAll(map("id", id, "now", Clock.now()));
        db.update("UPDATE pregnancies SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
        clinic.event("PREGNANCY", id, "CHANGED", null, null, was.isEmpty() ? null : was.toString());
    }

    private static String camel(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.split("_")) b.append(b.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1));
        return b.toString();
    }

    private static void expecting(Row g) {
        if (!List.of("EXPECTING", "LABOUR").contains(g.str("status"))) throw ApiException.conflict("PREGNANCY_ENDED", "This pregnancy has ended.");
    }

    private void status(long id, String from, String to, LocalDate on, String kind, String note) {
        db.update("UPDATE pregnancies SET status = :s, ended_on = :on, end_kind = :k, end_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "on", on, "k", kind, "n", Clinic.text(note), "now", Clock.now(), "id", id));
        clinic.event("PREGNANCY", id, CHANGED.get(to), from, to, note);
    }

    private Entries.About about(Row g) {
        // Booked today does not mean nothing came before: earlier checks may be written in from a card.
        return new Entries.About(g.lng("patientId"), g.lng("id"), null, null, g.date("dueOn").minusDays(TERM + 30L));
    }

    @Transactional
    public long add(long id, Entries.EntryForm f) {
        Row g = find(id, true);
        RecordForms.Form form = RecordForms.of(f.kind());
        if (!"PREGNANCY".equals(form.of())) throw ApiException.badRequest("KIND", "That entry does not belong to a pregnancy.");
        if ("DELIVERY".equals(f.kind())) throw ApiException.badRequest("KIND", "Record the birth together with the baby.");
        boolean after = f.kind().startsWith("POSTNATAL");
        if (after && !"DELIVERED".equals(g.str("status"))) throw ApiException.rule("NOT_DELIVERED", "Record the birth first.");
        if (!after) expecting(g);
        if ("LABOUR_START".equals(f.kind()) && "LABOUR".equals(g.str("status"))) throw ApiException.conflict("IN_LABOUR", "Labour was already started.");
        if ("LABOUR_CHECK".equals(f.kind()) && !"LABOUR".equals(g.str("status"))) throw ApiException.rule("NOT_IN_LABOUR", "Record the start of labour first.");
        long entry = entries.add(f, about(g));
        if ("LABOUR_START".equals(f.kind())) status(id, "EXPECTING", "LABOUR", null, null, null);
        return entry;
    }

    @Transactional
    public long birth(long id, BirthForm f) {
        Row g = find(id, true);
        expecting(g);
        Instant last = f.babies().stream().map(Baby::bornAt).max(Instant::compareTo).orElseThrow(), first = f.babies().stream().map(Baby::bornAt).min(Instant::compareTo).orElseThrow();
        if (first.isBefore(last.minus(7, ChronoUnit.DAYS))) throw ApiException.rule("DATE", "Check the times of birth: they are too far apart.");
        long entry = entries.add(new Entries.EntryForm("DELIVERY", first, f.data(), null, null), about(g));
        if (last.isAfter(Clock.now().plusSeconds(300))) throw ApiException.rule("FUTURE", "A time of birth cannot be in the future.");
        int no = 0;
        for (Baby b : f.babies()) db.insertDoc("newborns", map("pregnancy_id", id, "entry_id", entry, "baby_no", ++no, "born_at", b.bornAt(), "sex", b.sex(), "outcome", b.outcome(), "weight_g", b.weightG(), "length_cm", b.lengthCm(), "head_cm", b.headCm(), "apgar_1", b.apgar1(), "apgar_5", b.apgar5(), "apgar_10", b.apgar10(), "notes", Clinic.text(b.notes())));
        status(id, g.str("status"), "DELIVERED", first.atZone(staff.zone()).toLocalDate(), "BIRTH", f.babies().size() == 1 ? "1 baby" : f.babies().size() + " babies");
        audit.record("BIRTH_RECORDED", "PATIENT", g.lng("patientId"), staff.actor() + " recorded a birth for pregnancy " + g.str("pregnancyNo"));
        return entry;
    }

    /** Gives a baby born here its own patient record, so its vaccines, weight and visits have somewhere to go. */
    @Transactional
    public Row register(long baby, String fullName) {
        Row b = db.require("Baby", "SELECT b.*, g.patient_id AS mother_id FROM newborns b JOIN pregnancies g ON g.tenant_id = b.tenant_id AND g.id = b.pregnancy_id WHERE b.tenant_id = :tenantId AND b.id = :id AND b.void_reason IS NULL FOR UPDATE OF b", map("id", baby));
        clinic.chart(b.lng("motherId"));
        if (b.lng("patientId") != null) throw ApiException.conflict("ALREADY_REGISTERED", "This baby already has a patient record.");
        if ("STILLBORN".equals(b.str("outcome"))) throw ApiException.rule("STILLBORN", "Only a baby born alive is registered as a patient.");
        Row mother = db.require("Mother", "SELECT full_name, phone, address_line FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", b.lng("motherId")));
        Row p = patients.save(null, new PatientService.PatientForm(null, fullName, b.str("sex"), b.instant("bornAt").atZone(staff.zone()).toLocalDate(), null, mother.str("addressLine"), mother.str("fullName"), mother.str("phone"), null, "DIED".equals(b.str("outcome")) ? "DECEASED" : "ACTIVE", true,
                null, null, null, null, null, null, "Mother", null, null, null, null));
        db.update("UPDATE newborns SET patient_id = :p, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", p.lng("id"), "now", Clock.now(), "id", baby));
        // Whoever looks after the mother, and whoever registers the baby, looks after the baby too.
        Map<Long, String> team = new LinkedHashMap<>();
        for (Row c : db.list("SELECT employee_id, kind FROM patient_assignments WHERE tenant_id = :tenantId AND patient_id = :m AND ended_at IS NULL ORDER BY id", map("m", b.lng("motherId")))) team.putIfAbsent(c.lng("employeeId"), c.str("kind"));
        staff.me().ifPresent(e -> team.putIfAbsent(e.lng("id"), Principals.can("clinical.consult") ? "DOCTOR" : "NURSE"));
        team.forEach((e, kind) -> db.insertDoc("patient_assignments", map("patient_id", p.lng("id"), "employee_id", e, "kind", kind, "reason", "Born to a patient in their care", "assigned_by_name", staff.actor())));
        return p;
    }

    @Transactional
    public void end(long id, EndForm f) {
        Row g = find(id, true);
        expecting(g);
        if (f.on().isAfter(staff.today()) || f.on().isBefore(g.date("dueOn").minusDays(TERM))) throw ApiException.rule("DATE", "Check the date.");
        status(id, g.str("status"), "ENDED", f.on(), f.kind(), f.note());
        audit.record("PREGNANCY_ENDED", "PATIENT", g.lng("patientId"), staff.actor() + " closed pregnancy " + g.str("pregnancyNo"));
    }

    @Transactional
    public void strike(long entry, String reason) {
        Row e = entries.find(entry);
        if (e.lng("fileId") != null) throw ApiException.notFound("Entry");
        clinic.chart(e.lng("patientId"));
        Row g = e.lng("pregnancyId") == null ? null : find(e.lng("pregnancyId"), true);
        if ("DELIVERY".equals(e.str("kind"))) {
            if (db.count("SELECT COUNT(*) FROM newborns WHERE tenant_id = :tenantId AND entry_id = :e AND patient_id IS NOT NULL", map("e", entry)) > 0) throw ApiException.rule("BABY_REGISTERED", "The baby already has a patient record, so this birth cannot be crossed out. Add a note instead.");
            if (db.count("SELECT COUNT(*) FROM specialty_entries WHERE tenant_id = :tenantId AND pregnancy_id = :g AND kind LIKE 'POSTNATAL%' AND void_reason IS NULL", map("g", g.lng("id"))) > 0) throw ApiException.rule("CHECKS_AFTER", "There are checks after this birth. Cross those out first.");
        }
        entries.strike(e, reason);
        if (g == null) return;
        boolean labour = db.count("SELECT COUNT(*) FROM specialty_entries WHERE tenant_id = :tenantId AND pregnancy_id = :g AND kind = 'LABOUR_START' AND void_reason IS NULL", map("g", g.lng("id"))) > 0;
        if ("DELIVERY".equals(e.str("kind"))) {
            db.update("UPDATE newborns SET void_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND entry_id = :e", map("r", reason.trim(), "now", Clock.now(), "e", entry));
            status(g.lng("id"), "DELIVERED", labour ? "LABOUR" : "EXPECTING", null, null, "Birth crossed out: " + reason.trim());
        } else if ("LABOUR_START".equals(e.str("kind")) && "LABOUR".equals(g.str("status"))) status(g.lng("id"), "LABOUR", "EXPECTING", null, null, "Start of labour crossed out: " + reason.trim());
    }

    // ------------------------------------------------------------------ gynaecology

    @Transactional
    public long gynae(long patientId, Entries.EntryForm f) {
        clinic.chart(patientId);
        Row p = clinic.active(patientId);
        if (!"PATIENT".equals(RecordForms.of(f.kind()).of())) throw ApiException.badRequest("KIND", "That entry does not belong here.");
        if ("MALE".equals(p.str("sex"))) throw ApiException.rule("PATIENT", p.str("fullName") + " is registered as male. Correct the registration first if that is wrong.");
        return entries.add(f, new Entries.About(patientId, null, null, null, p.date("dateOfBirth")));
    }

    /** Gynaecology and family planning patients with a return date, the soonest and the late ones first. */
    @Transactional(readOnly = true)
    public List<Row> returning(int days) {
        clinic.clinician(false);
        return db.list("""
                SELECT x.id, x.kind, x.data, x.next_on, x.patient_id, p.full_name AS patient_name, p.patient_no, p.phone, x.author_name FROM specialty_entries x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id
                 WHERE x.tenant_id = :tenantId AND x.pregnancy_id IS NULL AND x.file_id IS NULL AND x.void_reason IS NULL AND x.next_on <= :until
                   AND NOT EXISTS (SELECT 1 FROM specialty_entries n WHERE n.tenant_id = x.tenant_id AND n.patient_id = x.patient_id AND n.kind = x.kind AND n.void_reason IS NULL AND n.happened_at > x.happened_at)""" + clinic.only() + " ORDER BY x.next_on, x.id LIMIT 300", clinic.reader(map("until", staff.today().plusDays(Math.clamp(days, 0, 365)))));
    }
}
