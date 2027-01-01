package com.inventrypro.hospital.transfer;

import static com.inventrypro.common.SqlRows.map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Brings patients and their history in from the system a hospital used before. Patients keep the numbers they know. History stays
 * marked with the system it came from and can never be changed. Each patient and entry carries its reference there, so the same
 * file can be sent again, after an interruption or on the last day of the old system, and only what is new comes in.
 */
@Service
@RequiredArgsConstructor
public class PatientImportService {
    private static final String REGISTRATION = "REGISTRATION";
    private final TenantDb db;
    private final Numbers numbers;
    private final Staff staff;
    private final Clinic clinic;
    private final AuditService audit;
    private final ObjectMapper json;

    public record Start(@NotBlank @Size(max = 80) String source, @Size(max = 200) String fileName, @Min(0) int patients, @Min(0) int records) {}

    /** {@code ref} is how the previous system identifies the patient; the patient number will do. */
    public record Person(@NotBlank @Size(max = 120) String ref, @Size(max = 200) String patientNo, @NotBlank @Size(max = 400) String fullName, @Size(max = 40) String sex, LocalDate dateOfBirth, @Size(max = 200) String phone, @Size(max = 300) String email,
                         @Size(max = 1000) String address, @Size(max = 200) String state, @Size(max = 40) String bloodGroup, @Size(max = 400) String nextOfKin, @Size(max = 200) String nextOfKinPhone, @Size(max = 200) String nextOfKinRelationship,
                         @Size(max = 400) String emergencyName, @Size(max = 200) String emergencyPhone, @Size(max = 200) String emergencyRelationship, @Size(max = 400) String insuranceProvider, @Size(max = 200) String insuranceNo, @Size(max = 50) List<@NotBlank @Size(max = 400) String> allergies,
                         LocalDate registeredOn, boolean deceased, @Size(max = 20000) String other) {}

    public record Entry(@NotBlank @Size(max = 120) String ref, @NotBlank @Size(max = 120) String patientRef,
                        @NotNull @Pattern(regexp = "VISIT|NOTE|DIAGNOSIS|PRESCRIPTION|DOSE|VITALS|LAB|APPOINTMENT|ADMISSION|PROCEDURE|MATERNITY|HISTORY|BILL|OTHER") String kind, LocalDateTime happenedAt, @NotBlank @Size(max = 300) String title,
                        @Size(max = 200000) String details, @Size(max = 160) String recordedBy, @Size(max = 60) String state, BigDecimal amount, BigDecimal balance) {}

    public record Batch(@Size(max = 200) List<@Valid Person> patients, @Size(max = 1000) List<@Valid Entry> records) {}

    public record Check(@NotBlank @Size(max = 80) String source, @NotNull @Size(max = 20000) List<@Valid Brief> patients) {}

    public record Brief(@NotBlank @Size(max = 120) String ref, @Size(max = 200) String patientNo, @Size(max = 400) String fullName, LocalDate dateOfBirth, @Size(max = 200) String phone) {}

    // ------------------------------------------------------------------ before anything is saved

    /** Who is already here, and who looks like somebody already registered. Nothing is merged: a person decides that later. */
    @Transactional(readOnly = true)
    public Map<String, Object> check(Check c) {
        List<Row> rows = db.list("""
                \nWITH f AS (SELECT * FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS x (ref text, no text, name text, dob date, phone text))
                SELECT f.ref, f.no AS patient_no, f.name AS full_name, CASE WHEN l.id IS NOT NULL THEN 'KNOWN' WHEN n.id IS NOT NULL AND lower(n.full_name) = lower(f.name) AND (f.dob IS NULL OR n.date_of_birth IS NULL OR n.date_of_birth = f.dob) THEN 'SAME_PATIENT' WHEN n.id IS NOT NULL THEN 'NUMBER_TAKEN' ELSE 'LOOKS_ALIKE' END AS finding,
                       COALESCE(n.patient_no, a.patient_no) AS other_no, COALESCE(n.full_name, a.full_name) AS other_name
                  FROM f LEFT JOIN patient_import_links l ON l.tenant_id = :tenantId AND l.source = :s AND l.source_ref = f.ref
                  LEFT JOIN patients n ON n.tenant_id = :tenantId AND f.no <> '' AND upper(n.patient_no) = upper(f.no)
                  LEFT JOIN LATERAL (SELECT p.id, p.patient_no, p.full_name FROM patients p WHERE p.tenant_id = :tenantId AND (lower(p.full_name) = lower(f.name) AND (f.dob IS NULL OR p.date_of_birth IS NULL OR p.date_of_birth = f.dob)
                       OR (length(f.phone) >= 7 AND right(regexp_replace(p.phone, '[^0-9]', '', 'g'), 10) = right(f.phone, 10))) ORDER BY p.id LIMIT 1) a ON TRUE
                 WHERE l.id IS NOT NULL OR n.id IS NOT NULL OR a.id IS NOT NULL""",
                map("s", c.source().trim(), "rows", write(c.patients().stream().map(p -> map("ref", p.ref().trim(), "no", nn(p.patientNo()), "name", nn(p.fullName()), "dob", p.dateOfBirth(), "phone", nn(p.phone()).replaceAll("[^0-9]", ""))).toList())));
        Map<String, Long> by = rows.stream().collect(Collectors.groupingBy(r -> r.str("finding"), Collectors.counting()));
        long here = by.getOrDefault("KNOWN", 0L) + by.getOrDefault("SAME_PATIENT", 0L);
        return map("fresh", c.patients().size() - here, "known", here, "findings", rows.stream().filter(r -> !List.of("KNOWN", "SAME_PATIENT").contains(r.str("finding"))).limit(200).toList());
    }

    // ------------------------------------------------------------------ bringing them in

    @Transactional
    public Row start(Start s) {
        long id = db.insertDoc("patient_imports", map("source", s.source().trim(), "file_name", Clinic.text(s.fileName()), "expected_patients", s.patients(), "expected_records", s.records(), "created_by_name", staff.actor()));
        audit.record("PATIENT_IMPORT_STARTED", "PATIENT_IMPORT", id, staff.actor() + " started bringing in " + s.patients() + " patients and " + s.records() + " history entries from " + s.source().trim());
        return get(id);
    }

    /** One part of the file. All of it is saved or none of it, so a part that fails can simply be sent again. */
    @Transactional
    public Row add(long id, Batch b) {
        Row i = db.require("Import", "SELECT id, source, status FROM patient_imports WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"OPEN".equals(i.str("status"))) throw ApiException.rule("IMPORT_FINISHED", "This import has finished. Start another to bring in more.");
        String source = i.str("source");
        List<Map<String, Object>> problems = new ArrayList<>();
        int added = 0, known = 0, entries = 0, entriesKnown = 0;
        List<Entry> records = new ArrayList<>(b.records() == null ? List.of() : b.records());
        for (Person p : b.patients() == null ? List.<Person>of() : b.patients()) {
            if (link(source, p.ref()) != null) known++;
            else if (person(id, source, p, problems)) added++;
            else known++;
            // The registration as it stood there, whole: whatever has no field of its own here, or is too long for it, is not lost.
            records.add(new Entry(p.ref().trim(), p.ref(), "OTHER", p.registeredOn() == null ? null : p.registeredOn().atStartOfDay(), "Registration details", registration(p), null, null, null, null));
        }
        int registrations = b.patients() == null ? 0 : b.patients().size();
        if (!records.isEmpty()) {
            int[] n = history(id, source, records, registrations, problems);
            entries = n[0];
            entriesKnown = n[1];
        }
        db.update("UPDATE patient_imports SET patients_added = patients_added + :a, patients_known = patients_known + :k, records_added = records_added + :e, records_known = records_known + :ek, problems = problems || CAST(:p AS jsonb), updated_at = :now"
                + " WHERE tenant_id = :tenantId AND id = :id", map("a", added, "k", known, "e", entries, "ek", entriesKnown, "p", write(problems), "now", Clock.now(), "id", id));
        return map2("patientsAdded", added, "patientsKnown", known, "recordsAdded", entries, "recordsKnown", entriesKnown, "problems", problems);
    }

    private Long link(String source, String ref) {
        return db.one("SELECT patient_id FROM patient_import_links WHERE tenant_id = :tenantId AND source = :s AND source_ref = :r", map("s", source, "r", ref.trim())).map(r -> r.lng("patientId")).orElse(null);
    }

    /** Registers the patient, or recognises the one who already has this number and name. Returns whether somebody new was added. */
    private boolean person(long id, String source, Person p, List<Map<String, Object>> problems) {
        String name = p.fullName().trim().replaceAll("\\s+", " "), no = p.patientNo() == null ? "" : p.patientNo().trim().replaceAll("\\s+", " ");
        if (!no.isEmpty() && (no.length() > 40 || !no.matches("[A-Za-z0-9 ./_-]+"))) {
            problems.add(problem(p.ref(), no, "The patient number has characters that cannot be used, so a new number was given"));
            no = "";
        }
        Row same = no.isEmpty() ? null : db.one("SELECT id, full_name, date_of_birth FROM patients WHERE tenant_id = :tenantId AND upper(patient_no) = upper(:n)", map("n", no)).orElse(null);
        Long patient = null;
        if (same != null && same.str("fullName").equalsIgnoreCase(name) && (p.dateOfBirth() == null || same.get("dateOfBirth") == null || p.dateOfBirth().toString().equals(same.str("dateOfBirth")))) patient = same.lng("id");
        else if (same != null) {
            problems.add(problem(p.ref(), no, "Another patient already has this number, so a new number was given"));
            no = "";
        }
        boolean fresh = patient == null;
        if (fresh) {
            String blood = nn(p.bloodGroup()).trim().toUpperCase().replace(" ", "");
            String email = nn(p.email()).trim();
            LocalDate born = p.dateOfBirth() != null && p.dateOfBirth().isAfter(staff.today()) ? null : p.dateOfBirth();
            if (born == null && p.dateOfBirth() != null) problems.add(problem(p.ref(), no, "The date of birth is in the future, so it was left out"));
            patient = db.insertDoc("patients", map("patient_no", no.isEmpty() ? numbers.next(DocType.PATIENT) : no, "full_name", Clinic.cut(name, 160), "sex", sex(p.sex()), "date_of_birth", born, "phone", cut(p.phone(), 40), "email", email.length() > 190 || !email.contains("@") ? null : email,
                    "address_line", cut(p.address(), 255), "state", cut(p.state(), 80), "blood_group", blood.matches("(A|B|AB|O)[+-]") ? blood : null, "next_of_kin", cut(p.nextOfKin(), 160), "next_of_kin_phone", cut(p.nextOfKinPhone(), 40), "next_of_kin_relationship", cut(p.nextOfKinRelationship(), 60),
                    "emergency_name", cut(p.emergencyName(), 160), "emergency_phone", cut(p.emergencyPhone(), 40), "emergency_relationship", cut(p.emergencyRelationship(), 60), "insurance_provider", cut(p.insuranceProvider(), 160), "insurance_no", cut(p.insuranceNo(), 80),
                    "allergies", p.allergies() == null || p.allergies().isEmpty() ? null : Clinic.cut(String.join(", ", p.allergies()), 500), "status", p.deceased() ? "DECEASED" : "ACTIVE", "registered_on", p.registeredOn() == null ? staff.today() : p.registeredOn()));
        }
        if (p.allergies() != null) for (String a : p.allergies().stream().map(String::trim).distinct().toList()) {
            if (db.count("SELECT COUNT(*) FROM patient_allergies WHERE tenant_id = :tenantId AND patient_id = :p AND lower(substance) = lower(:a)", map("p", patient, "a", Clinic.cut(a, 160))) == 0)
                db.insertDoc("patient_allergies", map("patient_id", patient, "substance", Clinic.cut(a, 160), "severity", "UNKNOWN", "status", "ACTIVE", "recorded_by_name", Clinic.cut("From " + source, 160)));
        }
        db.insert("patient_import_links", map("source", source, "source_ref", p.ref().trim(), "patient_id", patient, "import_id", id, "created_at", Clock.now()));
        return fresh;
    }

    /** Saves entries in one statement. An entry that changed there since the last import is kept as another version. */
    private int[] history(long id, String source, List<Entry> records, int registrations, List<Map<String, Object>> problems) {
        Set<String> refs = records.stream().map(r -> r.patientRef().trim()).collect(Collectors.toSet());
        Map<String, Long> who = new HashMap<>();
        db.list("SELECT source_ref, patient_id FROM patient_import_links WHERE tenant_id = :tenantId AND source = :s AND source_ref IN (:refs)", map("s", source, "refs", refs)).forEach(r -> who.put(r.str("sourceRef"), r.lng("patientId")));
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int skipped = 0, n = 0;
        for (Entry e : records) {
            boolean registration = ++n > records.size() - registrations;
            Long patient = who.get(e.patientRef().trim());
            String ref = registration ? REGISTRATION + ":" + e.ref().trim() : e.ref().trim();
            if (ref.length() > 120) ref = hash(ref);
            if (patient == null) {
                problems.add(problem(e.ref(), e.kind(), "This entry belongs to a patient who is not in the file"));
                skipped++;
            } else if (!seen.add(e.kind() + "|" + ref)) {
                problems.add(problem(e.ref(), e.kind(), "Two entries in the file have the same reference; the first was kept"));
                skipped++;
            } else {
                String details = Clinic.text(e.details());
                rows.add(map("patient_id", patient, "ref", ref, "kind", e.kind(), "happened_at", e.happenedAt(), "title", e.title().trim(), "details", details, "recorded_by", Clinic.text(e.recordedBy()), "state", Clinic.text(e.state()), "amount", e.amount(), "balance", e.balance(),
                        "fingerprint", hash(Stream.of(patient, e.happenedAt(), e.title().trim(), details, Clinic.text(e.recordedBy()), Clinic.text(e.state()), plain(e.amount()), plain(e.balance())).map(Objects::toString).collect(Collectors.joining("\u001f")))));
            }
        }
        if (rows.isEmpty()) return new int[] {0, 0};
        int added = db.update("""
                \nINSERT INTO previous_records (tenant_id, patient_id, import_id, source, source_ref, version_no, kind, happened_at, title, details, recorded_by, state, amount, balance, fingerprint, created_at)
                SELECT :tenantId, x.patient_id, :id, :s, x.ref, COALESCE(v.latest, 0) + 1, x.kind, x.happened_at, x.title, x.details, x.recorded_by, x.state, x.amount, x.balance, x.fingerprint, :now
                  FROM jsonb_to_recordset(CAST(:rows AS jsonb)) AS x (patient_id bigint, ref text, kind text, happened_at timestamp, title text, details text, recorded_by text, state text, amount numeric, balance numeric, fingerprint text)
                  LEFT JOIN LATERAL (SELECT MAX(r.version_no) AS latest FROM previous_records r WHERE r.tenant_id = :tenantId AND r.source = :s AND r.kind = x.kind AND r.source_ref = x.ref) v ON TRUE
                 WHERE NOT EXISTS (SELECT 1 FROM previous_records r WHERE r.tenant_id = :tenantId AND r.source = :s AND r.kind = x.kind AND r.source_ref = x.ref AND r.version_no = v.latest AND r.fingerprint = x.fingerprint)""",
                map("id", id, "s", source, "now", Clock.now(), "rows", write(rows)));
        return new int[] {added, rows.size() - added};
    }

    @Transactional
    public Row finish(long id) {
        db.updateOne("UPDATE patient_imports SET status = 'FINISHED', finished_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status = 'OPEN'", map("now", Clock.now(), "id", id), "IMPORT_FINISHED", "This import has already finished.");
        Row r = get(id);
        audit.record("PATIENT_IMPORT_FINISHED", "PATIENT_IMPORT", id, staff.actor() + " finished bringing in patients from " + r.str("source") + ": " + r.get("patientsAdded") + " added, " + r.get("patientsKnown") + " already here, " + r.get("recordsAdded") + " history entries"
                + (r.bool("complete") ? "" : ". Not everything in the file came in"));
        return r;
    }

    // ------------------------------------------------------------------ reading

    private static final String COMPLETE = "(i.patients_added + i.patients_known >= i.expected_patients AND i.records_added + i.records_known >= i.expected_records + i.expected_patients) AS complete";

    @Transactional(readOnly = true)
    public List<Row> list() {
        return db.list("SELECT i.id, i.source, i.file_name, i.expected_patients, i.expected_records, i.patients_added, i.patients_known, i.records_added, i.records_known, jsonb_array_length(i.problems) AS problem_count, i.status, i.created_by_name, i.created_at, i.finished_at, " + COMPLETE
                + " FROM patient_imports i WHERE i.tenant_id = :tenantId ORDER BY i.id DESC LIMIT 100");
    }

    /** What the file said against what is now held, counted from the records themselves. */
    @Transactional(readOnly = true)
    public Row get(long id) {
        Row i = db.require("Import", "SELECT i.*, " + COMPLETE + " FROM patient_imports i WHERE i.tenant_id = :tenantId AND i.id = :id", map("id", id));
        return i.with("held", db.list("SELECT r.kind, COUNT(DISTINCT r.source_ref) AS entries, COUNT(DISTINCT r.patient_id) AS patients, MIN(r.happened_at) AS first_at, MAX(r.happened_at) AS last_at FROM previous_records r WHERE r.tenant_id = :tenantId AND r.source = :s"
                + " AND r.source_ref NOT LIKE '" + REGISTRATION + ":%' GROUP BY r.kind ORDER BY r.kind", map("s", i.str("source"))))
                .with("heldPatients", db.count("SELECT COUNT(DISTINCT patient_id) FROM patient_import_links WHERE tenant_id = :tenantId AND source = :s", map("s", i.str("source"))));
    }

    /** A patient's history from before, for those who may open the chart. */
    @Transactional // opening a record is written to its access log
    public PageResult previous(long patientId, String kind, int page, int size) {
        clinic.chart(patientId);
        return db.page("r.id, r.source, r.kind, r.version_no, r.happened_at, r.title, r.details, r.recorded_by, r.state, r.amount, r.balance", """
                \nFROM previous_records r WHERE r.tenant_id = :tenantId AND r.patient_id IN (SELECT p.id FROM patients p WHERE p.tenant_id = :tenantId AND (p.id = :p OR p.merged_into_id = :p))
                   AND (CAST(:k AS text) IS NULL OR r.kind = :k)
                   AND NOT EXISTS (SELECT 1 FROM previous_records n WHERE n.tenant_id = r.tenant_id AND n.source = r.source AND n.kind = r.kind AND n.source_ref = r.source_ref AND n.version_no > r.version_no)""",
                "r.happened_at DESC NULLS LAST, r.id DESC", map("p", patientId, "k", Clinic.text(kind)), page, size);
    }

    /** What to know first about somebody treated before: their last visit, the newest plan and note, medicines and doses given. */
    @Transactional // opening a record is written to its access log
    public Map<String, Object> previousSummary(long patientId) {
        clinic.chart(patientId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("visit", latest(patientId, "VISIT", "", 1).stream().findFirst().orElse(null));
        // Plans were written inside the notes, under a heading of their own.
        Row plan = latest(patientId, "NOTE", "AND r.details ~* '(^|\\n)\\s*(treatment )?plan\\M'", 1).stream().findFirst().orElse(null);
        Row note = latest(patientId, "NOTE", "", 1).stream().findFirst().orElse(null);
        out.put("plan", plan);
        out.put("note", plan != null && note != null && plan.lng("id").equals(note.lng("id")) ? null : note);
        out.put("medicines", latest(patientId, "PRESCRIPTION", "", 5));
        out.put("doses", latest(patientId, "DOSE", "AND r.state = 'Administered'", 5));
        return out;
    }

    private List<Row> latest(long patientId, String kind, String only, int n) {
        return db.list("""
                SELECT r.id, r.source, r.kind, r.version_no, r.happened_at, r.title, r.details, r.recorded_by, r.state FROM previous_records r
                 WHERE r.tenant_id = :tenantId AND r.kind = :k AND r.patient_id IN (SELECT p.id FROM patients p WHERE p.tenant_id = :tenantId AND (p.id = :p OR p.merged_into_id = :p))
                   AND NOT EXISTS (SELECT 1 FROM previous_records n WHERE n.tenant_id = r.tenant_id AND n.source = r.source AND n.kind = r.kind AND n.source_ref = r.source_ref AND n.version_no > r.version_no)
                 """ + only + " ORDER BY r.happened_at DESC NULLS LAST, r.id DESC LIMIT " + n, map("p", patientId, "k", kind));
    }

    @Transactional // opening a record is written to its access log
    public List<Row> previousKinds(long patientId) {
        clinic.chart(patientId);
        return db.list("SELECT r.source, r.kind, COUNT(DISTINCT r.source_ref) AS entries FROM previous_records r WHERE r.tenant_id = :tenantId AND r.patient_id IN (SELECT p.id FROM patients p WHERE p.tenant_id = :tenantId AND (p.id = :p OR p.merged_into_id = :p)) GROUP BY 1, 2 ORDER BY 1, 2", map("p", patientId));
    }

    // ------------------------------------------------------------------ helpers

    private static String registration(Person p) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("Patient number", p.patientNo());
        f.put("Name", p.fullName());
        f.put("Sex", p.sex());
        f.put("Date of birth", p.dateOfBirth());
        f.put("Phone", p.phone());
        f.put("Email", p.email());
        f.put("Address", p.address());
        f.put("State", p.state());
        f.put("Blood group", p.bloodGroup());
        f.put("Next of kin", join(p.nextOfKin(), p.nextOfKinRelationship(), p.nextOfKinPhone()));
        f.put("Emergency contact", join(p.emergencyName(), p.emergencyRelationship(), p.emergencyPhone()));
        f.put("Insurance", join(p.insuranceProvider(), p.insuranceNo()));
        f.put("Allergies", p.allergies() == null || p.allergies().isEmpty() ? null : String.join(", ", p.allergies()));
        f.put("Registered", p.registeredOn());
        String s = f.entrySet().stream().filter(e -> e.getValue() != null && !e.getValue().toString().isBlank()).map(e -> e.getKey() + ": " + e.getValue().toString().trim()).collect(Collectors.joining("\n"));
        return Clinic.text(p.other()) == null ? s : s + "\n" + p.other().trim();
    }

    private static String join(String... parts) {
        return Stream.of(parts).filter(x -> x != null && !x.isBlank()).map(String::trim).collect(Collectors.joining(", "));
    }

    private static String sex(String s) {
        return switch (nn(s).trim().toUpperCase()) {
            case "" -> null;
            case "F", "FEMALE", "WOMAN", "GIRL" -> "FEMALE";
            case "M", "MALE", "MAN", "BOY" -> "MALE";
            default -> "OTHER";
        };
    }

    private static Map<String, Object> problem(String ref, String about, String what) {
        return map("ref", ref, "about", about, "problem", what);
    }

    private static Row map2(Object... kv) {
        Row r = new Row();
        for (int i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i + 1]);
        return r;
    }

    private static String cut(String s, int max) {
        return Clinic.cut(Clinic.text(s), max);
    }

    private static String plain(BigDecimal b) {
        return b == null ? null : b.stripTrailingZeros().toPlainString();
    }

    private static String nn(String s) {
        return s == null ? "" : s;
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
