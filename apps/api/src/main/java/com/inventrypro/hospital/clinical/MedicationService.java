package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.DispensingService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A medicine from the doctor's decision to the patient. Prescribing, dispensing and giving are three records, as in FHIR's
 * MedicationRequest, MedicationDispense and MedicationAdministration. Stock leaves the shelf once: when the pharmacy dispenses,
 * or, if a nurse uses the ward's own stock, when the dose is given. A dose given from what was dispensed only draws on that
 * dispensing (medication_uses) and never touches stock.
 */
@Service
@RequiredArgsConstructor
public class MedicationService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final OrgSettings settings;
    private final Numbers numbers;
    private final StoreService stores;
    private final DispensingService dispensing;
    private final NotificationService notifications;
    private final AuditService audit;

    /** How many doses a day, and the usual times. AS_NEEDED has no timetable. */
    enum Frequency {
        STAT(0), OD(1, 8), NOCTE(1, 21), BD(2, 8, 20), TDS(3, 6, 14, 22), QDS(4, 6, 12, 18, 23), Q4H(6, 2, 6, 10, 14, 18, 22), Q6H(4, 0, 6, 12, 18), Q8H(3, 6, 14, 22), Q12H(2, 8, 20), WEEKLY(0, 8), AS_NEEDED(0);

        final int perDay;
        final int[] hours;

        Frequency(int perDay, int... hours) {
            this.perDay = perDay;
            this.hours = hours;
        }

        BigDecimal doses(int days) {
            return BigDecimal.valueOf(switch (this) {
                case STAT, AS_NEEDED -> 1;
                case WEEKLY -> Math.max(1, (days + 6) / 7);
                default -> (long) perDay * days;
            });
        }

        String times() {
            return String.join(",", Arrays.stream(hours).mapToObj("%02d:00"::formatted).toList());
        }
    }

    public record LineForm(Long productId, @Size(max = 180) String name, @Size(max = 40) String form, @NotNull @Positive @DecimalMin("0.001") BigDecimal dose, @NotBlank @Size(max = 20) String doseUnit,
                           @Positive BigDecimal unitsPerDose, @NotBlank @Size(max = 30) String route, @NotBlank @Size(max = 20) String frequency, @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d(,([01]\\d|2[0-3]):[0-5]\\d){0,11}") String times,
                           @Size(max = 80) String rate, @Min(1) @Max(365) int durationDays, @Positive BigDecimal quantity, @Min(0) @Max(12) Integer refills, LocalDate startDate, @Size(max = 500) String instructions, @Size(max = 500) String dispensingNote,
                           @Size(max = 500) String overrideReason, Long replacesId) {}

    public record PrescriptionForm(@NotNull Long patientId, Long encounterId, Long warehouseId, @Pattern(regexp = "ROUTINE|URGENT|STAT") String priority, @Size(max = 500) String indication, @NotEmpty @Size(max = 30) List<@Valid LineForm> lines) {}

    public record Alert(String kind, String level, String message, String source) {}

    // ------------------------------------------------------------------ choosing a medicine

    /** Stores a prescription can go to: the pharmacy's, or the main store where there is no pharmacy store. */
    @Transactional(readOnly = true)
    public List<Row> pharmacies() {
        List<Row> all = db.list("""
                \nSELECT w.id, w.name, w.branch_id, w.is_default, (w.name ILIKE '%pharm%' OR COALESCE(d.name, '') ILIKE '%pharm%') AS pharmacy FROM warehouses w LEFT JOIN departments d ON d.tenant_id = w.tenant_id AND d.id = w.department_id
                 WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' ORDER BY w.is_default DESC, w.id""");
        List<Row> p = all.stream().filter(r -> r.bool("pharmacy")).toList();
        return p.isEmpty() ? all.stream().filter(r -> r.bool("isDefault")).toList() : p;
    }

    private static final String MEDICINES = """
            \nSELECT p.id AS product_id, p.name, u.code AS unit_code, u.allows_fraction, m.generic_name, m.brand_name, m.active_ingredients, m.strength, m.form, m.route, m.drug_class, COALESCE(m.formulary, 'FORMULARY') AS formulary, m.controlled_class, m.synonyms, m.storage,
                   m.pack_size, m.manufacturer, m.registration_no, (SELECT COUNT(*) FROM medication_lines x WHERE x.tenant_id = p.tenant_id AND COALESCE(x.product_id, x.matched_product_id) = p.id) AS uses
              FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id LEFT JOIN medicine_details m ON m.tenant_id = p.tenant_id AND m.product_id = p.id
              LEFT JOIN product_categories c ON c.tenant_id = p.tenant_id AND c.id = p.category_id
             WHERE p.tenant_id = :tenantId AND p.status = 'ACTIVE' AND p.is_stocked AND (c.supply_type = 'PHARMACEUTICALS' OR m.id IS NOT NULL)""";

    /** The list that narrows as the doctor types: the hospital's own medicines with what the pharmacy holds, then what doctors typed before. */
    @Transactional(readOnly = true)
    public List<Row> medicines(String q, Long warehouseId, int limit) {
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        List<Long> at = warehouseId != null ? List.of(warehouseId) : pharmacies().stream().map(r -> r.lng("id")).toList();
        List<Row> out = db.list("SELECT z.* FROM (" + MEDICINES + """
                 \nAND (CAST(:like AS text) IS NULL OR concat_ws(' ', p.name, m.generic_name, m.brand_name, m.active_ingredients, m.synonyms) ILIKE :like)) z ORDER BY (CAST(:start AS text) IS NOT NULL AND z.name ILIKE :start) DESC, z.uses DESC, z.name LIMIT :n""",
                map("like", like, "start", like == null ? null : like.substring(1), "n", limit));
        if (!out.isEmpty()) {
            Map<String, Object> p = map("ids", out.stream().map(r -> r.lng("productId")).toList(), "at", at.isEmpty() ? List.of(0L) : at);
            List<Row> held = db.list("""
                    \nSELECT b.product_id, b.warehouse_id, w.name AS warehouse_name, b.quantity FROM stock_balances b JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                     WHERE b.tenant_id = :tenantId AND b.product_id IN (:ids) AND b.warehouse_id IN (:at) AND b.quantity > 0 ORDER BY w.name""", p);
            List<Row> batches = db.list("""
                    \nSELECT m.product_id, m.warehouse_id, m.batch_no, b.expiry_date, SUM(m.quantity) AS quantity FROM stock_movements m LEFT JOIN product_batches b ON b.tenant_id = m.tenant_id AND b.product_id = m.product_id AND b.batch_no = m.batch_no
                     WHERE m.tenant_id = :tenantId AND m.product_id IN (:ids) AND m.warehouse_id IN (:at) AND m.batch_no IS NOT NULL GROUP BY m.product_id, m.warehouse_id, m.batch_no, b.expiry_date HAVING SUM(m.quantity) > 0 ORDER BY b.expiry_date NULLS LAST""", p);
            stores.expiry(out, "productId", at);
            for (Row r : out) {
                Long id = r.lng("productId");
                List<Row> mine = held.stream().filter(h -> h.lng("productId").equals(id)).toList();
                r.put("form", form(r.str("form"), r.str("unitCode"), r.str("name")));
                // Expired stock is still held, but nobody can be given it.
                r.put("available", mine.stream().map(h -> h.dec("quantity")).reduce(BigDecimal.ZERO, BigDecimal::add).subtract(r.dec("expiredQuantity")).max(BigDecimal.ZERO));
                r.put("stores", mine);
                r.put("batches", batches.stream().filter(b -> b.lng("productId").equals(id)).toList());
            }
        }
        for (Row t : db.list("SELECT id AS choice_id, label AS name, form, product_id FROM typed_choices WHERE tenant_id = :tenantId AND kind = 'MEDICINE' AND status = 'ACTIVE' AND product_id IS NULL AND (CAST(:like AS text) IS NULL OR label ILIKE :like) ORDER BY uses DESC, label LIMIT 20", map("like", like))) {
            t.put("typed", true);
            t.put("form", form(t.str("form"), "", t.str("name")));
            t.put("available", BigDecimal.ZERO);
            out.add(t);
        }
        return out;
    }

    /** TABLET, CAPSULE, SYRUP, INJECTION, FLUID, CREAM, DROPS, INHALER, SUPPOSITORY or OTHER. It decides which questions the doctor is asked. */
    static String form(String known, String unit, String name) {
        String k = known == null || known.isBlank() ? "" : known.toUpperCase(Locale.ROOT), n = name.toLowerCase(Locale.ROOT);
        if (!k.isEmpty()) return k;
        if (n.matches(".*(infusion|saline|ringer|dextrose \\d|iv fluid).*") || "BAG".equals(unit)) return "FLUID";
        if (List.of("VIAL", "AMP").contains(unit) || n.matches(".*\\b(inj|injection)\\b.*")) return "INJECTION";
        if ("CAP".equals(unit) || n.contains("capsule")) return "CAPSULE";
        if ("TUBE".equals(unit) || n.matches(".*(cream|ointment|gel).*")) return "CREAM";
        if (n.contains("drops")) return "DROPS";
        if ("BTL".equals(unit) || n.matches(".*(syrup|suspension).*")) return "SYRUP";
        return "TAB".equals(unit) || n.contains("tablet") ? "TABLET" : "OTHER";
    }

    /** Remembers something a doctor typed, so next time it is in the list. */
    @Transactional
    public Long remember(String kind, String label, String form) {
        String l = Clinic.cut(label.trim().replaceAll("\\s+", " "), 180);
        db.update("""
                \nINSERT INTO typed_choices (tenant_id, kind, label, form, added_by_name, created_by, created_at, updated_at) VALUES (:tenantId, :k, :l, :f, :by, :u, :now, :now)
                ON CONFLICT (tenant_id, kind, lower(label)) DO UPDATE SET uses = typed_choices.uses + 1, status = 'ACTIVE', updated_at = :now""", map("k", kind, "l", l, "f", form, "by", staff.actor(), "u", Principals.userIdOrNull(), "now", Clock.now()));
        return db.one("SELECT product_id FROM typed_choices WHERE tenant_id = :tenantId AND kind = :k AND lower(label) = lower(:l)", map("k", kind, "l", l)).map(r -> r.lng("productId")).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<Row> choices(String kind) {
        return db.list("SELECT id, label, uses FROM typed_choices WHERE tenant_id = :tenantId AND kind = :k AND status = 'ACTIVE' ORDER BY uses DESC, label LIMIT 200", map("k", kind));
    }

    public record DetailsForm(@NotBlank @Size(max = 160) String genericName, @Size(max = 160) String brandName, @Size(max = 300) String activeIngredients, @Size(max = 60) String strength, @Size(max = 40) String form, @Size(max = 30) String route, @Size(max = 60) String packSize,
                              @Size(max = 160) String manufacturer, @Size(max = 60) String registrationNo, @Size(max = 160) String drugClass, @Pattern(regexp = "FORMULARY|RESTRICTED|NON_FORMULARY") String formulary, @Size(max = 40) String controlledClass, @Size(max = 160) String storage, @Size(max = 300) String synonyms) {}

    @Transactional
    public void details(long productId, DetailsForm f) {
        Row p = stores.item(productId);
        Map<String, Object> c = map("generic_name", f.genericName().trim(), "brand_name", Clinic.text(f.brandName()), "active_ingredients", Clinic.text(f.activeIngredients()), "strength", Clinic.text(f.strength()), "form", Clinic.text(f.form()) == null ? null : f.form().toUpperCase(Locale.ROOT), "route", Clinic.text(f.route()),
                "pack_size", Clinic.text(f.packSize()), "manufacturer", Clinic.text(f.manufacturer()), "registration_no", Clinic.text(f.registrationNo()), "drug_class", Clinic.text(f.drugClass()), "formulary", f.formulary() == null ? "FORMULARY" : f.formulary(), "controlled_class", Clinic.text(f.controlledClass()),
                "storage", Clinic.text(f.storage()), "synonyms", Clinic.text(f.synonyms()));
        Row old = db.one("SELECT id FROM medicine_details WHERE tenant_id = :tenantId AND product_id = :p", map("p", productId)).orElse(null);
        if (old == null) {
            c.put("product_id", productId);
            db.insertDoc("medicine_details", c);
        } else {
            StringBuilder set = new StringBuilder();
            c.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
            c.put("id", old.lng("id"));
            c.put("now", Clock.now());
            db.update("UPDATE medicine_details SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
        }
        audit.record("MEDICINE_DETAILS", "PRODUCT", productId, "Saved the medicine details of " + p.str("name"));
    }

    public record RuleForm(@NotNull @Pattern(regexp = "INTERACTION|DOSE|PRECAUTION") String kind, @NotBlank @Size(max = 160) String ingredient, @Size(max = 160) String otherIngredient, @Positive BigDecimal maxDailyDose, @Size(max = 20) String doseUnit,
                           @NotNull @Pattern(regexp = "INFO|REVIEW|HARD_STOP") String level, @NotBlank @Size(max = 500) String message, @NotBlank @Size(max = 255) String source, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional(readOnly = true)
    public List<Row> rules() {
        return db.list("SELECT id, kind, ingredient, other_ingredient, max_daily_dose, dose_unit, level, message, source, status FROM medicine_rules WHERE tenant_id = :tenantId ORDER BY status, kind, ingredient");
    }

    @Transactional
    public long rule(Long id, RuleForm f) {
        if ("INTERACTION".equals(f.kind()) && Clinic.text(f.otherIngredient()) == null) throw ApiException.rule("OTHER_INGREDIENT", "Name the second medicine of the interaction.");
        if ("DOSE".equals(f.kind()) && (f.maxDailyDose() == null || Clinic.text(f.doseUnit()) == null)) throw ApiException.rule("MAX_DOSE", "Enter the highest daily dose and its unit.");
        Map<String, Object> c = map("kind", f.kind(), "ingredient", f.ingredient().trim(), "other_ingredient", Clinic.text(f.otherIngredient()), "max_daily_dose", f.maxDailyDose(), "dose_unit", Clinic.text(f.doseUnit()), "level", f.level(), "message", f.message().trim(), "source", f.source().trim(),
                "status", f.status() == null ? "ACTIVE" : f.status());
        if (id == null) id = db.insertDoc("medicine_rules", c);
        else {
            c.put("id", id);
            c.put("now", Clock.now());
            db.updateOne("""
                    \nUPDATE medicine_rules SET kind = :kind, ingredient = :ingredient, other_ingredient = :other_ingredient, max_daily_dose = :max_daily_dose, dose_unit = :dose_unit, level = :level, message = :message, source = :source, status = :status, updated_at = :now
                     WHERE tenant_id = :tenantId AND id = :id""", c, "NOT_FOUND", "Rule was not found.");
        }
        audit.record("MEDICINE_RULE", "MEDICINE_RULE", id, "Saved a safety rule about " + f.ingredient().trim() + " from " + f.source().trim());
        return id;
    }

    // ------------------------------------------------------------------ safety

    /** Active prescriptions: what the patient is taking now. */
    private static final String TAKING = """
            \nSELECT l.id, l.order_id, COALESCE(l.product_id, l.matched_product_id) AS product_id, l.medicine_name, l.strength, l.form, l.dose, l.dose_unit, l.units_per_dose, l.route, l.frequency, l.times, l.rate, l.duration_days, l.quantity, l.unit_code, l.start_date, l.stop_date, l.instructions, l.status,
                   o.order_no, o.clinician_name, o.inpatient, (SELECT MIN(x.expiry_date) FROM dispensing_lines x WHERE x.tenant_id = l.tenant_id AND x.medication_line_id = l.id AND x.original_line_id IS NULL) AS supplied_expiry, m.generic_name, m.active_ingredients, m.drug_class
              FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id LEFT JOIN medicine_details m ON m.tenant_id = l.tenant_id AND m.product_id = COALESCE(l.product_id, l.matched_product_id)
             WHERE l.tenant_id = :tenantId AND l.patient_id = :p AND l.stop_date >= :today AND l.status NOT IN ('STOPPED','CANCELLED','REJECTED')""";

    @Transactional(readOnly = true)
    public List<Row> taking(long patientId) {
        return db.list(TAKING + " ORDER BY l.id DESC", map("p", patientId, "today", staff.today()));
    }

    private record Drug(LineForm line, Row product, Row details, String name, String form, Frequency frequency) {
        String words() {
            return (name + " " + (details == null ? "" : String.join(" ", List.of(n(details.str("genericName")), n(details.str("brandName")), n(details.str("activeIngredients")), n(details.str("drugClass")))))).toLowerCase(Locale.ROOT);
        }

        private static String n(String s) {
            return s == null ? "" : s;
        }
    }

    private Drug drug(LineForm f) {
        Row product = null, d = null;
        String name = Clinic.text(f.name());
        Long id = f.productId();
        if (id == null) {
            if (name == null) throw ApiException.badRequest("MEDICINE", "Choose or type a medicine.");
            // Typed before, and the pharmacy has since said which stock item it is.
            id = db.one("SELECT product_id FROM typed_choices WHERE tenant_id = :tenantId AND kind = 'MEDICINE' AND lower(label) = lower(:l) AND product_id IS NOT NULL", map("l", name)).map(r -> r.lng("productId")).orElse(null);
        }
        if (id != null) {
            product = stores.item(id);
            d = db.one("SELECT * FROM medicine_details WHERE tenant_id = :tenantId AND product_id = :p", map("p", id)).orElse(null);
            name = product.str("name");
        }
        Frequency freq;
        try {
            freq = Frequency.valueOf(f.frequency().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("FREQUENCY", "Choose how often " + name + " is taken.");
        }
        return new Drug(f, product, d, name, form(f.form() != null ? f.form() : d == null ? null : d.str("form"), product == null ? "" : product.str("unitCode"), name), freq);
    }

    private static boolean mentions(String words, String term) {
        String t = term.trim().toLowerCase(Locale.ROOT);
        return t.length() >= 3 && words.contains(t);
    }

    /** Only what this hospital has recorded: the patient's allergies and medicines, and rules it entered with their source. */
    private List<Alert> alerts(long patientId, Drug d, List<Drug> all, List<Row> allergies, String freeText, List<Row> taking, List<Row> rules) {
        List<Alert> out = new ArrayList<>();
        String words = d.words();
        for (Row a : allergies) if (mentions(words, a.str("substance"))) {
            out.add(new Alert("ALLERGY", "HARD_STOP", "Recorded allergy to " + a.str("substance") + (a.str("reaction") == null ? "" : " (" + a.str("reaction") + ")") + ".", "Patient's allergy record"));
        }
        if (out.isEmpty() && freeText != null) for (String t : freeText.split("[,;/\\n]+")) if (mentions(words, t)) out.add(new Alert("ALLERGY", "HARD_STOP", "Recorded allergy: " + t.trim() + ".", "Patient's allergy record"));
        Long product = d.product() == null ? null : d.product().lng("id");
        String generic = d.details() == null ? null : d.details().str("genericName"), cls = d.details() == null ? null : d.details().str("drugClass");
        for (Row t : taking) {
            if (t.lng("id").equals(d.line().replacesId())) continue;
            if ((product != null && product.equals(t.lng("productId"))) || t.str("medicineName").equalsIgnoreCase(d.name()) || (generic != null && generic.equalsIgnoreCase(t.str("genericName")))) {
                out.add(new Alert("DUPLICATE", "REVIEW", "Already prescribed " + t.str("medicineName") + " until " + t.date("stopDate") + " by " + t.str("clinicianName") + ".", "Patient's prescriptions"));
            } else if (cls != null && cls.equalsIgnoreCase(t.str("drugClass"))) {
                out.add(new Alert("SAME_CLASS", "REVIEW", "Already taking " + t.str("medicineName") + ", also in the class " + cls + ".", "Hospital's medicine list"));
            }
        }
        if (all.stream().filter(o -> o.name().equalsIgnoreCase(d.name())).count() > 1) out.add(new Alert("DUPLICATE", "REVIEW", d.name() + " is on this prescription more than once.", "This prescription"));
        if (d.details() != null && d.details().str("route") != null && !d.details().str("route").equalsIgnoreCase(d.line().route())) out.add(new Alert("ROUTE", "REVIEW", "The medicine list gives the route as " + d.details().str("route") + ".", "Hospital's medicine list"));
        if (d.details() != null && "RESTRICTED".equals(d.details().str("formulary"))) out.add(new Alert("FORMULARY", "INFO", "Restricted medicine in this hospital.", "Hospital's medicine list"));
        if (product != null) {
            for (Row h : dispensing.current(patientId)) if (product.equals(h.lng("productId")) && !h.bool("due")) {
                out.add(new Alert("STILL_HAS_SUPPLY", "REVIEW", "Was given " + StoreService.plain(h.dec("quantity")) + " " + h.str("unitCode") + " on " + h.date("dispensedOn") + ", enough until " + h.date("nextRefillDate") + ".", "Dispensing record"));
            }
        }
        for (Row r : rules) {
            if (!mentions(words, r.str("ingredient")) && !("INTERACTION".equals(r.str("kind")) && mentions(words, r.str("otherIngredient")))) continue;
            switch (r.str("kind")) {
                case "INTERACTION" -> {
                    String other = mentions(words, r.str("ingredient")) ? r.str("otherIngredient") : r.str("ingredient");
                    boolean present = all.stream().anyMatch(o -> o != d && mentions(o.words(), other))
                            || taking.stream().anyMatch(t -> mentions((t.str("medicineName") + " " + t.str("genericName") + " " + t.str("activeIngredients") + " " + t.str("drugClass")).toLowerCase(Locale.ROOT), other));
                    if (present) out.add(new Alert("INTERACTION", r.str("level"), r.str("message"), r.str("source")));
                }
                case "DOSE" -> {
                    BigDecimal daily = d.line().dose().multiply(BigDecimal.valueOf(Math.max(1, d.frequency().perDay)));
                    if (d.line().doseUnit().equalsIgnoreCase(r.str("doseUnit")) && daily.compareTo(r.dec("maxDailyDose")) > 0) out.add(new Alert("DOSE", r.str("level"), r.str("message"), r.str("source")));
                }
                default -> out.add(new Alert("PRECAUTION", r.str("level"), r.str("message"), r.str("source")));
            }
        }
        return out;
    }

    private List<List<Alert>> check(long patientId, List<Drug> drugs) {
        List<Row> allergies = db.list("SELECT substance, reaction FROM patient_allergies WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'ACTIVE'", map("p", patientId));
        String free = db.require("Patient", "SELECT allergies FROM patients WHERE tenant_id = :tenantId AND id = :p", map("p", patientId)).str("allergies");
        List<Row> taking = taking(patientId), rules = db.list("SELECT * FROM medicine_rules WHERE tenant_id = :tenantId AND status = 'ACTIVE'");
        return drugs.stream().map(d -> alerts(patientId, d, drugs, allergies, free, taking, rules)).toList();
    }

    /** What the doctor is told before signing. */
    @Transactional
    public List<List<Alert>> check(PrescriptionForm f) {
        clinic.chart(f.patientId());
        return check(f.patientId(), f.lines().stream().map(this::drug).toList());
    }

    // ------------------------------------------------------------------ prescribing

    @Transactional
    public DocRef prescribe(PrescriptionForm f) {
        clinic.chart(f.patientId());
        return prescribe(f, null);
    }

    /** {@code admission}: medicines for an inpatient, given by nurses to a timetable. No stock moves here. */
    DocRef prescribe(PrescriptionForm f, Long admission) {
        Row patient = clinic.active(f.patientId());
        if (admission == null) admission = patient.lng("admissionId");
        Row enc = f.encounterId() == null ? null : db.require("Visit", "SELECT id, patient_id, department_id, branch_id FROM encounters WHERE tenant_id = :tenantId AND id = :id", map("id", f.encounterId()));
        if (enc != null && !enc.lng("patientId").equals(f.patientId())) throw ApiException.rule("WRONG_PATIENT", "That visit belongs to another patient.");
        List<Row> pharmacies = pharmacies();
        if (pharmacies.isEmpty()) throw ApiException.rule("NO_PHARMACY", "The hospital has no active store to dispense from.");
        Row pharmacy = f.warehouseId() == null ? pharmacies.getFirst() : pharmacies.stream().filter(p -> p.lng("id").equals(f.warehouseId())).findFirst().orElseThrow(() -> ApiException.notFound("Pharmacy"));
        List<Drug> drugs = f.lines().stream().map(this::drug).toList();
        List<List<Alert>> alerts = check(f.patientId(), drugs);
        List<Map<String, Object>> stops = new ArrayList<>();
        for (int i = 0; i < drugs.size(); i++) {
            String why = Clinic.text(drugs.get(i).line().overrideReason());
            if (alerts.get(i).stream().anyMatch(a -> "HARD_STOP".equals(a.level())) && (why == null || why.length() < 5)) stops.add(map("line", i, "name", drugs.get(i).name(), "alerts", alerts.get(i)));
        }
        if (!stops.isEmpty()) throw ApiException.rule("SAFETY_STOP", stops.getFirst().get("name") + ": " + ((Alert) ((List<?>) stops.getFirst().get("alerts")).getFirst()).message() + " Choose another medicine, or give a reason to go ahead.", Map.of("lines", stops));

        String no = numbers.next(DocType.CLINICAL_ORDER);
        Instant now = Clock.now();
        LocalDate today = staff.today();
        Long me = clinic.employee();
        long order = db.insertDoc("clinical_orders", map("order_no", no, "kind", "MEDICATION", "patient_id", f.patientId(), "encounter_id", f.encounterId(), "admission_id", admission, "department_id", enc == null ? null : enc.lng("departmentId"), "warehouse_id", pharmacy.lng("id"),
                "branch_id", pharmacy.lng("branchId"), "clinician_id", me, "clinician_user_id", Principals.userIdOrNull(), "clinician_name", staff.actor(), "priority", f.priority() == null ? "ROUTINE" : f.priority(),
                "title", Clinic.cut(String.join(", ", drugs.stream().map(Drug::name).toList()), 255), "indication", Clinic.text(f.indication()), "inpatient", admission != null, "status", "PENDING", "ordered_at", now));
        for (int i = 0; i < drugs.size(); i++) {
            Drug d = drugs.get(i);
            LineForm l = d.line();
            BigDecimal per = l.unitsPerDose() == null ? BigDecimal.ONE : l.unitsPerDose(), quantity = l.quantity() != null ? Money.qty(l.quantity()) : Money.qty(per.multiply(d.frequency().doses(l.durationDays())));
            // Whole tablets, vials and bottles only: the quantity to hand over is rounded up.
            if (d.product() == null || !d.product().bool("allowsFraction")) quantity = quantity.setScale(0, RoundingMode.CEILING);
            LocalDate start = l.startDate() == null ? today : l.startDate();
            if (start.isBefore(today)) throw ApiException.rule("START_DATE", d.name() + " cannot start in the past.");
            if (d.product() == null) remember("MEDICINE", d.name(), d.form());
            String times = l.times() != null ? l.times() : d.frequency().hours.length == 0 ? null : d.frequency().times();
            long line = db.insert("medication_lines", map("order_id", order, "line_no", i + 1, "patient_id", f.patientId(), "product_id", d.product() == null ? null : d.product().lng("id"), "medicine_name", d.name(), "strength", d.details() == null ? null : d.details().str("strength"), "form", d.form(),
                    "unit_code", d.product() == null ? unit(d.form()) : d.product().str("unitCode"), "dose", l.dose(), "dose_unit", l.doseUnit().trim(), "units_per_dose", per, "route", l.route().trim(), "frequency", d.frequency().name(), "times", times, "as_needed", d.frequency() == Frequency.AS_NEEDED,
                    "rate", Clinic.text(l.rate()), "duration_days", l.durationDays(), "quantity", quantity, "refills", l.refills() == null ? 0 : l.refills(), "start_date", start, "stop_date", start.plusDays(l.durationDays() - 1L), "instructions", Clinic.text(l.instructions()),
                    "dispensing_note", Clinic.text(l.dispensingNote()), "replaces_id", l.replacesId(), "created_at", now, "updated_at", now));
            for (Alert a : alerts.get(i)) {
                boolean stop = "HARD_STOP".equals(a.level());
                db.insert("medication_alerts", map("line_id", line, "kind", a.kind(), "level", a.level(), "message", Clinic.cut(a.message(), 500), "source", a.source(), "override_reason", Clinic.text(l.overrideReason()), "override_by", stop ? Principals.userIdOrNull() : null,
                        "override_by_name", stop ? staff.actor() : null, "created_at", now));
                if (stop) audit.record("PRESCRIBED_AGAINST_WARNING", "PATIENT", f.patientId(), staff.actor() + " prescribed against a safety stop on " + no + ". Reason: " + l.overrideReason().trim());
            }
            if (l.replacesId() != null) {
                Row old = db.require("Prescription", "SELECT patient_id FROM medication_lines WHERE tenant_id = :tenantId AND id = :id", map("id", l.replacesId()));
                if (!old.lng("patientId").equals(f.patientId())) throw ApiException.rule("WRONG_PATIENT", "That prescription belongs to another patient.");
                stop(l.replacesId(), "Replaced by " + no, false);
            }
            if (admission != null) timetable(line, f.patientId(), d.frequency(), times, start, l.durationDays(), now);
        }
        clinic.event("ORDER", order, "PRESCRIBED", null, "PENDING", null);
        audit.record("PRESCRIBED", "ORDER", order, staff.actor() + " prescribed " + drugs.size() + " medicine(s) for " + patient.str("patientNo") + ". " + no, pharmacy.lng("branchId"), null);
        notifications.sendToOthers(NotificationEvent.PRESCRIPTION_NEW, "STAT".equals(f.priority()) ? "WARNING" : "INFO", ("STAT".equals(f.priority()) ? "Urgent prescription " : "New prescription ") + no, drugs.size() + " medicine(s) from " + staff.actor() + ".", "/hospital/pharmacy?open=" + order, pharmacy.lng("branchId"));
        return new DocRef(order, no);
    }

    private static String unit(String form) {
        return switch (form) {
            case "TABLET" -> "TAB";
            case "CAPSULE" -> "CAP";
            case "INJECTION" -> "VIAL";
            case "FLUID" -> "BAG";
            case "CREAM" -> "TUBE";
            case "SYRUP", "DROPS" -> "BTL";
            default -> "UNIT";
        };
    }

    private void timetable(long line, long patient, Frequency freq, String times, LocalDate start, int days, Instant now) {
        List<Instant> due = new ArrayList<>();
        if (freq == Frequency.STAT) due.add(now);
        else if (freq != Frequency.AS_NEEDED) for (int d = 0; d < days; d += freq == Frequency.WEEKLY ? 7 : 1) for (String t : times.split(",")) due.add(clinic.at(start.plusDays(d), LocalTime.parse(t)));
        // Doses whose time had passed when the doctor wrote the prescription were never due.
        for (Instant t : due) if (!t.isBefore(now)) db.insert("medication_doses", map("line_id", line, "patient_id", patient, "due_at", t, "updated_at", now));
    }

    /** A signed prescription is not edited: it is stopped, with a reason, and a new one written. */
    @Transactional
    public void stop(long lineId, String reason) {
        Row l = line(lineId);
        clinic.chart(l.lng("patientId"));
        stop(lineId, reason, true);
    }

    private void stop(long lineId, String reason, boolean tell) {
        Row l = db.require("Prescription", "SELECT * FROM medication_lines WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", lineId));
        if (List.of("STOPPED", "CANCELLED", "REJECTED").contains(l.str("status"))) throw ApiException.conflict("ALREADY_STOPPED", l.str("medicineName") + " is already stopped.");
        boolean given = db.count("SELECT COUNT(*) FROM dispensing_lines WHERE tenant_id = :tenantId AND medication_line_id = :id", map("id", lineId)) > 0;
        status(l, given ? "STOPPED" : "CANCELLED", reason);
        db.update("UPDATE medication_lines SET stopped_at = :now, stopped_by_name = :by WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "by", staff.actor(), "id", lineId));
        db.update("UPDATE medication_doses SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND line_id = :id AND status = 'DUE'", map("now", Clock.now(), "id", lineId));
        audit.record("PRESCRIPTION_STOPPED", "ORDER", l.lng("orderId"), staff.actor() + " stopped a medicine. Reason: " + reason);
        if (tell) notifications.sendToOthers(NotificationEvent.PRESCRIPTION_NEW, "WARNING", "A medicine was stopped", "Check the prescription before giving anything more.", "/hospital/pharmacy?open=" + l.lng("orderId"), null);
    }

    private Row line(long id) {
        return db.require("Prescription", "SELECT * FROM medication_lines WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    private void status(Row line, String to, String note) {
        db.update("UPDATE medication_lines SET status = :s, status_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "n", Clinic.cut(note, 500), "now", Clock.now(), "id", line.lng("id")));
        clinic.event("PRESCRIPTION", line.lng("id"), to, line.str("status"), to, note);
        settle(line.lng("orderId"));
    }

    /** The prescription's own status follows its medicines. */
    private void settle(long order) {
        List<String> s = db.list("SELECT status FROM medication_lines WHERE tenant_id = :tenantId AND order_id = :o", map("o", order)).stream().map(r -> r.str("status")).toList();
        List<String> ended = List.of("DISPENSED", "CLOSED_SHORT", "STOPPED", "CANCELLED", "REJECTED");
        String to = s.stream().allMatch("CANCELLED"::equals) ? "CANCELLED" : s.stream().allMatch(x -> List.of("REJECTED", "CANCELLED").contains(x)) ? "REJECTED" : s.stream().allMatch(ended::contains) ? "COMPLETED"
                : s.stream().anyMatch(x -> List.of("PARTIAL", "DISPENSED").contains(x)) ? "IN_PROGRESS" : s.stream().allMatch("PENDING"::equals) ? "PENDING" : "ACCEPTED";
        db.update("UPDATE clinical_orders SET status = :s, completed_at = CASE WHEN :s = 'COMPLETED' THEN COALESCE(completed_at, :now) END, updated_at = :now WHERE tenant_id = :tenantId AND id = :o AND status <> :s", map("s", to, "now", Clock.now(), "o", order));
    }

    // ------------------------------------------------------------------ the pharmacy's queue

    private static final String NET = """
            \nCOALESCE((SELECT SUM(CASE WHEN x.original_line_id IS NULL THEN x.quantity ELSE -x.quantity END) FROM dispensing_lines x LEFT JOIN dispensing_lines y ON y.tenant_id = x.tenant_id AND y.id = x.original_line_id
                       WHERE x.tenant_id = l.tenant_id AND COALESCE(x.medication_line_id, y.medication_line_id) = l.id), 0)""";
    private static final String LINES = "SELECT l.*, COALESCE(l.product_id, l.matched_product_id) AS item_id, i.name AS item_name, " + NET + """
             \nAS dispensed, m.controlled_class, m.storage FROM medication_lines l LEFT JOIN products i ON i.tenant_id = l.tenant_id AND i.id = COALESCE(l.product_id, l.matched_product_id)
              LEFT JOIN medicine_details m ON m.tenant_id = i.tenant_id AND m.product_id = i.id WHERE l.tenant_id = :tenantId""";

    /** WAITING (new and unfinished), PARTIAL, DONE or ALL. Only what dispensing needs is shown, not the chart. */
    @Transactional(readOnly = true)
    public List<Row> queue(String view, String q, LocalDate from, LocalDate to) {
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        List<Row> orders = db.list("""
                \nSELECT o.id, o.order_no, o.patient_id, p.patient_no, p.full_name AS patient_name, p.sex, p.date_of_birth, o.clinician_name, d.name AS department_name, o.priority, o.ordered_at, o.status, o.inpatient, o.warehouse_id, w.name AS warehouse_name, k.name AS ward_name, b.label AS bed_label
                  FROM clinical_orders o JOIN patients p ON p.tenant_id = o.tenant_id AND p.id = o.patient_id LEFT JOIN departments d ON d.tenant_id = o.tenant_id AND d.id = o.department_id LEFT JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id
                  LEFT JOIN admissions a ON a.tenant_id = o.tenant_id AND a.id = o.admission_id LEFT JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id LEFT JOIN beds b ON b.tenant_id = a.tenant_id AND b.id = a.bed_id
                 WHERE o.tenant_id = :tenantId AND o.kind = 'MEDICATION' AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR o.order_no ILIKE :like OR o.title ILIKE :like)
                   AND CASE :view WHEN 'WAITING' THEN o.status IN ('PENDING','ACCEPTED','IN_PROGRESS') WHEN 'PARTIAL' THEN o.status = 'IN_PROGRESS' WHEN 'DONE' THEN o.status NOT IN ('PENDING','ACCEPTED','IN_PROGRESS') ELSE TRUE END
                   AND (CAST(:from AS date) IS NULL OR o.ordered_at >= :from) AND (CAST(:to AS date) IS NULL OR o.ordered_at < CAST(:to AS date) + 1)""" + com.inventrypro.common.BranchScope.clause("o.branch_id") + """
                 \nORDER BY CASE WHEN o.status IN ('PENDING','ACCEPTED','IN_PROGRESS') THEN CASE o.priority WHEN 'STAT' THEN 0 WHEN 'URGENT' THEN 1 ELSE 2 END ELSE 3 END, CASE WHEN :view = 'WAITING' THEN o.id ELSE -o.id END LIMIT 200""",
                com.inventrypro.common.BranchScope.params(map("like", like, "view", view == null ? "WAITING" : view, "from", from, "to", to)));
        if (orders.isEmpty()) return orders;
        List<Row> lines = db.list(LINES + " AND l.order_id IN (:o) ORDER BY l.order_id, l.line_no", map("o", orders.stream().map(r -> r.lng("id")).toList()));
        orders.forEach(o -> o.put("lines", lines.stream().filter(l -> l.lng("orderId").equals(o.lng("id"))).toList()));
        return orders;
    }

    /** One prescription as the pharmacist checks it: the patient, allergies, warnings, what they still hold, and what is on the shelf. */
    @Transactional(readOnly = true)
    public Row prescription(long id) {
        Row o = db.require("Prescription", "SELECT o.*, w.name AS warehouse_name FROM clinical_orders o LEFT JOIN warehouses w ON w.tenant_id = o.tenant_id AND w.id = o.warehouse_id WHERE o.tenant_id = :tenantId AND o.id = :id AND o.kind = 'MEDICATION'", map("id", id));
        long patient = o.lng("patientId");
        Row p = clinic.patient(patient);
        List.of("encounterId", "stage", "admissionReason").forEach(p::remove);
        o.put("patient", p);
        o.put("allergies", db.list("SELECT substance, reaction, severity FROM patient_allergies WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'ACTIVE'", map("p", patient)));
        o.put("holding", dispensing.current(patient));
        List<Row> lines = db.list(LINES + " AND l.order_id = :o ORDER BY l.line_no", map("o", id));
        stores.expiry(lines, "itemId", o.lng("warehouseId") == null ? List.of() : List.of(o.lng("warehouseId")));
        for (Row l : lines) {
            l.put("alerts", db.list("SELECT kind, level, message, source, override_reason, override_by_name FROM medication_alerts WHERE tenant_id = :tenantId AND line_id = :l ORDER BY id", map("l", l.lng("id"))));
            l.put("history", clinic.events("PRESCRIPTION", l.lng("id")));
            l.put("batches", l.lng("itemId") == null ? List.of() : stores.batches(l.lng("itemId"), o.lng("warehouseId"), null));
            l.put("available", l.lng("itemId") == null ? BigDecimal.ZERO : db.decimal("SELECT COALESCE(SUM(quantity - reserved_quantity), 0) FROM stock_balances WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w", map("p", l.lng("itemId"), "w", o.lng("warehouseId"))).subtract(l.get("expiredQuantity") == null ? BigDecimal.ZERO : l.dec("expiredQuantity")).max(BigDecimal.ZERO));
        }
        o.put("lines", lines);
        o.put("dispensings", db.list("SELECT id, dispense_no, kind, given_by_name, received_by_name, received_by_relation, warehouse_id, dispensed_on, created_at, from_ward_stock, early_refill FROM dispensings WHERE tenant_id = :tenantId AND (order_id = :o OR original_id IN (SELECT x.id FROM dispensings x WHERE x.tenant_id = :tenantId AND x.order_id = :o)) ORDER BY id", map("o", id)));
        return o;
    }

    /** Says which stock item a typed medicine is. The doctor's words stay on the prescription. */
    @Transactional
    public void match(long lineId, long productId) {
        Row l = db.require("Prescription", "SELECT * FROM medication_lines WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", lineId));
        if (l.get("productId") != null) throw ApiException.rule("ALREADY_MATCHED", "The doctor chose this item. Ask the doctor to change the prescription if it should be something else.");
        Row p = stores.item(productId);
        db.update("UPDATE medication_lines SET matched_product_id = :p, unit_code = :u, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", productId, "u", p.str("unitCode"), "now", Clock.now(), "id", lineId));
        db.update("UPDATE typed_choices SET product_id = :p, updated_at = :now WHERE tenant_id = :tenantId AND kind = 'MEDICINE' AND lower(label) = lower(:l)", map("p", productId, "now", Clock.now(), "l", l.str("medicineName")));
        clinic.event("PRESCRIPTION", lineId, "MATCHED", null, null, l.str("medicineName") + " is the stock item " + p.str("name"));
        audit.record("PRESCRIPTION_MATCHED", "ORDER", l.lng("orderId"), staff.actor() + " matched the typed medicine " + l.str("medicineName") + " to " + p.str("name"));
    }

    /** ACCEPT, CLARIFY, UNAVAILABLE, REJECT, CLOSE_SHORT (nothing more will be given) or NOTE (a pharmacist's intervention). */
    @Transactional
    public void act(long lineId, String action, String note) {
        Row l = db.require("Prescription", "SELECT l.*, o.clinician_user_id, o.order_no FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = :tenantId AND l.id = :id FOR UPDATE OF l", map("id", lineId));
        String why = Clinic.text(note);
        if (!"ACCEPT".equals(action) && (why == null || why.length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Write a short note for the doctor.");
        if (List.of("STOPPED", "CANCELLED", "REJECTED", "CLOSED_SHORT").contains(l.str("status"))) throw ApiException.rule("PRESCRIPTION_CLOSED", l.str("medicineName") + " is closed.");
        boolean given = db.decimal("SELECT " + NET + " FROM medication_lines l WHERE l.tenant_id = :tenantId AND l.id = :id", map("id", lineId)).signum() > 0;
        if ("REJECT".equals(action) && given) throw ApiException.rule("ALREADY_DISPENSED", "Some was already dispensed. Close the rest instead.");
        if ("NOTE".equals(action)) clinic.event("PRESCRIPTION", lineId, "PHARMACIST_NOTE", null, null, why);
        else status(l, switch (action) {
            case "ACCEPT" -> given ? "PARTIAL" : "ACCEPTED";
            case "CLARIFY" -> "CLARIFICATION";
            case "UNAVAILABLE" -> "UNAVAILABLE";
            case "REJECT" -> "REJECTED";
            default -> "CLOSED_SHORT";
        }, why);
        if ("REJECT".equals(action)) db.update("UPDATE medication_doses SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND line_id = :id AND status = 'DUE'", map("now", Clock.now(), "id", lineId));
        if (!"ACCEPT".equals(action) && l.lng("clinicianUserId") != null) {
            notifications.sendTo(List.of(l.lng("clinicianUserId")), NotificationEvent.PRESCRIPTION_UPDATE, "WARNING", "The pharmacy replied about " + l.str("orderNo"), staff.actor() + ": " + why, "/hospital/clinical/patients/" + l.lng("patientId"), null);
        }
    }

    public record DispenseLine(@NotNull Long lineId, @NotNull @Positive BigDecimal quantity, @Size(max = 60) String batchNo, @Size(max = 500) String earlyReason) {}

    public record DispenseForm(@NotNull Long warehouseId, boolean identityChecked, @Size(max = 160) String receivedByName, @Size(max = 60) String receivedByRelation, Long receivedByEmployeeId, @Size(max = 500) String notes, @NotEmpty @Size(max = 30) List<@Valid DispenseLine> lines) {}

    /** Hands over what is really given, which may be less than prescribed. The rest stays waiting. */
    @Transactional
    public DocRef dispense(long orderId, DispenseForm f) {
        if (!f.identityChecked()) throw ApiException.rule("IDENTITY", "Confirm that you checked the patient's name and number.");
        Row o = db.require("Prescription", "SELECT * FROM clinical_orders WHERE tenant_id = :tenantId AND id = :id AND kind = 'MEDICATION' FOR UPDATE", map("id", orderId));
        Row patient = clinic.patient(o.lng("patientId"));
        boolean inpatient = o.bool("inpatient");
        String who = Clinic.text(f.receivedByName()), relation = Clinic.text(f.receivedByRelation());
        if (f.receivedByEmployeeId() != null) {
            who = clinic.person(f.receivedByEmployeeId()).str("fullName");
            relation = "Nurse";
        } else if (inpatient) {
            throw ApiException.rule("RECEIVING_NURSE", "Choose the nurse collecting these medicines for the ward.");
        }
        if (who == null) {
            who = patient.str("fullName");
            relation = "Patient";
        }
        LocalDate today = staff.today();
        List<DispensingService.PrescribedLine> out = new ArrayList<>();
        List<Row> lines = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (DispenseLine d : f.lines()) {
            if (!seen.add(d.lineId())) throw ApiException.rule("DUPLICATE_LINE", "A medicine is listed twice.");
            Row l = db.require("Medicine", "SELECT l.*, COALESCE(l.product_id, l.matched_product_id) AS item_id, " + NET + " AS dispensed FROM medication_lines l WHERE l.tenant_id = :tenantId AND l.id = :id AND l.order_id = :o FOR UPDATE", map("id", d.lineId(), "o", orderId));
            String name = l.str("medicineName");
            if (l.lng("itemId") == null) throw ApiException.rule("NOT_MATCHED", name + " was typed by the doctor. Choose which stock item it is first.");
            if (List.of("STOPPED", "CANCELLED", "REJECTED", "CLOSED_SHORT").contains(l.str("status"))) throw ApiException.rule("PRESCRIPTION_CLOSED", name + " is no longer to be given.");
            if ("CLARIFICATION".equals(l.str("status"))) throw ApiException.rule("AWAITING_DOCTOR", name + " is waiting for the doctor's answer. Accept it once that is settled.");
            BigDecimal one = l.dec("quantity"), all = one.multiply(BigDecimal.valueOf(1L + l.integer("refills"))), net = l.dec("dispensed"), left = all.subtract(net);
            if (d.quantity().compareTo(left) > 0) throw ApiException.rule("MORE_THAN_PRESCRIBED", "Only " + StoreService.plain(left.max(BigDecimal.ZERO)) + " " + l.str("unitCode") + " of " + name + " is left on this prescription.");
            // The second part of a supply that was short continues it; it is not an early refill.
            BigDecimal part = net.remainder(one);
            boolean finishing = part.signum() > 0 && d.quantity().compareTo(one.subtract(part)) <= 0;
            Integer days = inpatient ? null : days(l, finishing ? part.add(d.quantity()) : d.quantity());
            if (finishing && days != null) {
                Row first = db.require("Dispensing", """
                        \nSELECT d.dispensed_on FROM dispensing_lines x JOIN dispensings d ON d.tenant_id = x.tenant_id AND d.id = x.dispensing_id WHERE x.tenant_id = :tenantId AND x.medication_line_id = :l AND x.original_line_id IS NULL ORDER BY x.id DESC LIMIT 1""", map("l", d.lineId()));
                days = (int) Math.max(1, days - ChronoUnit.DAYS.between(first.date("dispensedOn"), today));
            }
            out.add(new DispensingService.PrescribedLine(d.lineId(), l.lng("itemId"), d.quantity(), d.batchNo(), days, !inpatient && !finishing, directions(l), d.earlyReason()));
            lines.add(l);
        }
        DocRef doc = dispensing.forPrescription(new DispensingService.Prescribed(o.lng("patientId"), orderId, o.lng("admissionId"), f.warehouseId(), false, o.str("clinicianName"), who, relation == null ? "Not stated" : relation, f.receivedByEmployeeId(), f.notes(), out));
        for (int i = 0; i < lines.size(); i++) {
            Row l = lines.get(i);
            BigDecimal net = l.dec("dispensed").add(out.get(i).quantity());
            status(l, net.compareTo(l.dec("quantity")) >= 0 ? "DISPENSED" : "PARTIAL", StoreService.plain(out.get(i).quantity()) + " " + l.str("unitCode") + " dispensed on " + doc.number());
        }
        String link = inpatient ? "/hospital/clinical/ward" : "/hospital/clinical/patients/" + o.lng("patientId");
        if (inpatient) {
            Row a = db.require("Admission", "SELECT ward_id FROM admissions WHERE tenant_id = :tenantId AND id = :id", map("id", o.lng("admissionId")));
            notifications.sendTo(clinic.wardNurses(a.lng("wardId")), NotificationEvent.PRESCRIPTION_UPDATE, "SUCCESS", "Medicines ready for the ward", o.str("orderNo") + ", collected by " + who + ".", link, null);
        }
        return doc;
    }

    /** How long a quantity lasts at the prescribed dose. */
    private static int days(Row l, BigDecimal quantity) {
        Frequency f = Frequency.valueOf(l.str("frequency"));
        if (f.perDay == 0) return Math.max(1, l.integer("durationDays"));
        return Math.max(1, quantity.divide(l.dec("unitsPerDose").multiply(BigDecimal.valueOf(f.perDay)), 0, RoundingMode.DOWN).intValue());
    }

    static String directions(Row l) {
        String how = StoreService.plain(l.dec("dose")) + " " + l.str("doseUnit") + ", " + l.str("route").toLowerCase(Locale.ROOT) + ", " + often(l.str("frequency")) + (l.str("rate") == null ? "" : ", " + l.str("rate")) + ", for " + l.integer("durationDays") + (l.integer("durationDays") == 1 ? " day" : " days");
        return Clinic.cut(how + (l.str("instructions") == null ? "" : ". " + l.str("instructions")), 255);
    }

    static String often(String f) {
        return switch (Frequency.valueOf(f)) {
            case STAT -> "once now";
            case OD -> "once a day";
            case NOCTE -> "at night";
            case BD -> "twice a day";
            case TDS -> "three times a day";
            case QDS -> "four times a day";
            case Q4H -> "every 4 hours";
            case Q6H -> "every 6 hours";
            case Q8H -> "every 8 hours";
            case Q12H -> "every 12 hours";
            case WEEKLY -> "once a week";
            case AS_NEEDED -> "when needed";
        };
    }

    // ------------------------------------------------------------------ giving medicines on the ward

    private static final String LEFT = """
            \nx.quantity - COALESCE((SELECT SUM(u.quantity) FROM medication_uses u WHERE u.tenant_id = x.tenant_id AND u.dispensing_line_id = x.id), 0)
              - COALESCE((SELECT SUM(r.quantity) FROM dispensing_lines r WHERE r.tenant_id = x.tenant_id AND r.original_line_id = x.id AND NOT EXISTS (SELECT 1 FROM medication_losses z WHERE z.tenant_id = r.tenant_id AND z.return_dispensing_id = r.dispensing_id)), 0)""";
    private static final String ON_HAND = "COALESCE((SELECT SUM(" + LEFT + ") FROM dispensing_lines x WHERE x.tenant_id = l.tenant_id AND x.medication_line_id = l.id AND x.original_line_id IS NULL), 0)";

    /** The timetable of a ward's patients, or of one admission, with what is due, late, given and left out. */
    @Transactional
    public Map<String, Object> round(Long wardId, Long admissionId, LocalDate date) {
        LocalDate day = date == null ? staff.today() : date;
        if (admissionId != null) clinic.chart(db.require("Admission", "SELECT patient_id FROM admissions WHERE tenant_id = :tenantId AND id = :id", map("id", admissionId)).lng("patientId"));
        else if (wardId == null || !Principals.can("clinical.nursing") && !Principals.can("clinical.consult")) throw ApiException.forbidden("NOT_PERMITTED", "Choose a ward you work on.");
        Row rules = db.require("Hospital settings", "SELECT overdue_dose_minutes, missed_dose_minutes, administration_checks FROM hospital_profiles WHERE tenant_id = :tenantId", map());
        Instant now = Clock.now();
        Map<String, Object> p = map("w", wardId, "a", admissionId, "from", clinic.at(day, LocalTime.MIN), "to", clinic.at(day.plusDays(1), LocalTime.MIN), "today", day);
        List<Row> lines = db.list("SELECT l.*, COALESCE(l.product_id, l.matched_product_id) AS item_id, a.id AS admission_id, a.ward_id, k.name AS ward_name, k.warehouse_id AS ward_store_id, b.label AS bed_label, p.full_name AS patient_name, p.patient_no, p.allergies, o.order_no, o.clinician_name, " + ON_HAND + """
                 \nAS on_hand FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id AND o.inpatient JOIN admissions a ON a.tenant_id = o.tenant_id AND a.id = o.admission_id AND a.status = 'ADMITTED'
                  JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id LEFT JOIN beds b ON b.tenant_id = a.tenant_id AND b.id = a.bed_id JOIN patients p ON p.tenant_id = l.tenant_id AND p.id = l.patient_id
                 WHERE l.tenant_id = :tenantId AND (CAST(:w AS bigint) IS NULL OR a.ward_id = :w) AND (CAST(:a AS bigint) IS NULL OR a.id = :a) AND l.start_date <= :today AND (l.stop_date >= :today OR EXISTS (SELECT 1 FROM medication_doses d WHERE d.tenant_id = l.tenant_id AND d.line_id = l.id AND d.status = 'DUE' AND d.due_at < :to))
                   AND (l.status NOT IN ('CANCELLED','REJECTED','STOPPED') OR EXISTS (SELECT 1 FROM medication_administrations g WHERE g.tenant_id = l.tenant_id AND g.line_id = l.id AND g.given_at >= :from AND g.given_at < :to)) ORDER BY b.label, p.full_name, l.id""", p);
        List<Long> ids = lines.isEmpty() ? List.of(0L) : lines.stream().map(r -> r.lng("id")).toList();
        p.put("ids", ids);
        List<Row> doses = db.list("""
                \nSELECT d.id, d.line_id, d.due_at, d.status, g.given_at, g.nurse_name, g.dose, g.dose_unit, g.reason FROM medication_doses d LEFT JOIN medication_administrations g ON g.tenant_id = d.tenant_id AND g.dose_id = d.id
                 WHERE d.tenant_id = :tenantId AND d.line_id IN (:ids) AND d.status <> 'CANCELLED' AND ((d.due_at >= :from AND d.due_at < :to) OR (d.status = 'DUE' AND d.due_at < :to)) ORDER BY d.due_at""", p);
        int overdue = 0, missed = 0, due = 0;
        for (Row d : doses) if ("DUE".equals(d.str("status"))) {
            long late = ChronoUnit.MINUTES.between(d.instant("dueAt"), now);
            String s = late >= rules.integer("missedDoseMinutes") ? "MISSED_UNRECORDED" : late >= rules.integer("overdueDoseMinutes") ? "OVERDUE" : late >= -30 ? "DUE_NOW" : "LATER";
            d.put("status", s);
            if ("OVERDUE".equals(s)) overdue++;
            else if ("DUE_NOW".equals(s)) due++;
            else if ("MISSED_UNRECORDED".equals(s)) missed++;
        }
        List<Row> given = db.list("SELECT id, line_id, dose_id, outcome, dose, dose_unit, quantity, given_at, nurse_name, reason, response, adverse_reaction FROM medication_administrations WHERE tenant_id = :tenantId AND line_id IN (:ids) AND given_at >= :from AND given_at < :to ORDER BY given_at", p);
        LocalDate today = staff.today();
        List<Row> held = db.list("SELECT z.* FROM (SELECT x.medication_line_id AS line_id, x.expiry_date, " + LEFT + " AS \"left\" FROM dispensing_lines x WHERE x.tenant_id = :tenantId AND x.medication_line_id IN (:ids) AND x.original_line_id IS NULL) z WHERE z.\"left\" > 0", p);
        for (Row l : lines) {
            List<Row> mine = held.stream().filter(h -> h.lng("lineId").equals(l.lng("id")) && h.get("expiryDate") != null).toList();
            l.put("suppliedExpiry", mine.stream().map(h -> h.date("expiryDate")).filter(e -> !e.isBefore(today)).min(java.util.Comparator.naturalOrder()).orElse(null));
            l.put("expiredOnHand", mine.stream().filter(h -> h.date("expiryDate").isBefore(today)).map(h -> h.dec("left")).reduce(BigDecimal.ZERO, BigDecimal::add));
            l.put("doses", doses.stream().filter(d -> d.lng("lineId").equals(l.lng("id"))).toList());
            l.put("given", given.stream().filter(d -> d.lng("lineId").equals(l.lng("id"))).toList());
            l.put("wardStock", l.lng("wardStoreId") == null || l.lng("itemId") == null ? BigDecimal.ZERO : stores.usable(l.lng("itemId"), l.lng("wardStoreId")));
        }
        return map("date", day, "lines", lines, "due", due, "overdue", overdue, "missed", missed, "checks", List.of(rules.str("administrationChecks").split(",")));
    }

    public record GiveForm(Long doseId, @NotNull @Pattern(regexp = "GIVEN|PARTIAL|WITHHELD|REFUSED|MISSED|NOT_AVAILABLE") String outcome, @Positive BigDecimal dose, @Positive BigDecimal quantity, @Size(max = 30) String route, @Size(max = 80) String site, Instant givenAt,
                           @Pattern(regexp = "WRISTBAND|NAME_AND_NUMBER|KNOWN") String identityCheck, List<@Size(max = 80) String> checks, @Size(max = 500) String response, @Size(max = 500) String reason, @Size(max = 1000) String adverseReaction, @Size(max = 160) String witnessName, boolean fromWardStock,
                           @Size(max = 60) String batchNo) {}

    /** Records the outcome of a dose. What was dispensed for this patient is used first and never leaves stock again. */
    @Transactional
    public Row give(long lineId, GiveForm f) {
        Row l = db.require("Prescription", """
                \nSELECT l.*, COALESCE(l.product_id, l.matched_product_id) AS item_id, o.admission_id, o.id AS order_id, o.clinician_name, o.clinician_user_id, o.order_no, a.ward_id, a.status AS admission_status, k.warehouse_id AS ward_store_id
                  FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id LEFT JOIN admissions a ON a.tenant_id = o.tenant_id AND a.id = o.admission_id LEFT JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id
                 WHERE l.tenant_id = :tenantId AND l.id = :id FOR UPDATE OF l""", map("id", lineId));
        long patient = l.lng("patientId");
        clinic.chart(patient);
        if (l.lng("admissionId") == null) throw ApiException.rule("NOT_INPATIENT", "This prescription is for the patient to take home.");
        if (!"ADMITTED".equals(l.str("admissionStatus"))) throw ApiException.rule("DISCHARGED", "The patient has been discharged.");
        if (List.of("STOPPED", "CANCELLED", "REJECTED").contains(l.str("status"))) throw ApiException.rule("PRESCRIPTION_CLOSED", l.str("medicineName") + " was stopped. Do not give it.");
        Instant now = Clock.now(), at = f.givenAt() == null ? now : f.givenAt();
        if (at.isAfter(now.plusSeconds(60)) || at.isBefore(now.minus(24, ChronoUnit.HOURS))) throw ApiException.rule("GIVEN_AT", "Enter a time within the last 24 hours.");
        boolean given = List.of("GIVEN", "PARTIAL").contains(f.outcome());
        if (!l.bool("asNeeded") && f.doseId() == null) throw ApiException.rule("CHOOSE_DOSE", "Choose which dose this is.");
        if (f.doseId() != null) {
            Row d = db.require("Dose", "SELECT status, due_at FROM medication_doses WHERE tenant_id = :tenantId AND id = :d AND line_id = :l FOR UPDATE", map("d", f.doseId(), "l", lineId));
            if (!"DUE".equals(d.str("status"))) throw ApiException.conflict("ALREADY_RECORDED", "This dose has already been recorded.");
            if (given && d.instant("dueAt").isAfter(now.plus(2, ChronoUnit.HOURS))) throw ApiException.rule("TOO_EARLY", "This dose is not due yet.");
        }
        BigDecimal quantity = given ? Money.qty(f.quantity() == null ? l.dec("unitsPerDose") : f.quantity()) : BigDecimal.ZERO, dose = given ? f.dose() == null ? l.dec("dose") : f.dose() : BigDecimal.ZERO;
        String reason = Clinic.text(f.reason());
        if (given && f.identityCheck() == null) throw ApiException.rule("IDENTITY", "Say how you checked who the patient is.");
        if (!"GIVEN".equals(f.outcome()) && (reason == null || reason.length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        if (given) {
            List<String> required = List.of(db.require("Hospital settings", "SELECT administration_checks FROM hospital_profiles WHERE tenant_id = :tenantId", map()).str("administrationChecks").split(","));
            if (f.checks() == null || !new HashSet<>(f.checks()).containsAll(required)) throw ApiException.rule("CHECKS", "Tick every safety check before giving the medicine.");
        }
        List<Object[]> take = new ArrayList<>();
        if (given) {
            BigDecimal left = quantity;
            LocalDate day = LocalDate.ofInstant(at, staff.zone()), expired = null;
            for (Row x : supplies(lineId)) {
                if (x.get("expiryDate") != null && x.date("expiryDate").isBefore(day)) {
                    expired = x.date("expiryDate");
                    continue;
                }
                BigDecimal t = left.min(x.dec("left"));
                if (t.signum() > 0) take.add(new Object[] {x.lng("id"), t});
                left = left.subtract(t);
            }
            if (left.signum() > 0) {
                if (!f.fromWardStock() && expired != null) throw ApiException.rule("BATCH_EXPIRED", "The " + l.str("medicineName") + " held for this patient expired on " + expired + ". Do not give it. Record it under Return or waste, and ask the pharmacy for more.");
                if (!f.fromWardStock()) throw ApiException.rule("NOT_DISPENSED", "The pharmacy has not dispensed enough " + l.str("medicineName") + " for this dose. Use ward stock if the ward has it, or record that it was not available.", map("missing", left));
                if (l.lng("wardStoreId") == null || l.lng("itemId") == null) throw ApiException.rule("NO_WARD_STORE", "This ward has no store of its own to take the medicine from.");
                DocRef doc = dispensing.forPrescription(new DispensingService.Prescribed(patient, l.lng("orderId"), l.lng("admissionId"), l.lng("wardStoreId"), true, l.str("clinicianName"), staff.actor(), "Nurse", clinic.employee(), null,
                        List.of(new DispensingService.PrescribedLine(lineId, l.lng("itemId"), left, f.batchNo(), null, false, directions(l), null))));
                for (Row x : db.list("SELECT id, quantity FROM dispensing_lines WHERE tenant_id = :tenantId AND dispensing_id = :d", map("d", doc.id()))) take.add(new Object[] {x.lng("id"), x.dec("quantity")});
            }
        }
        Long me = clinic.employee();
        long id = db.insert("medication_administrations", map("line_id", lineId, "dose_id", f.doseId(), "patient_id", patient, "admission_id", l.lng("admissionId"), "ward_id", l.lng("wardId"), "outcome", f.outcome(), "dose", dose, "dose_unit", l.str("doseUnit"), "quantity", quantity,
                "route", f.route() == null ? l.str("route") : f.route(), "site", Clinic.text(f.site()), "given_at", at, "identity_check", given ? f.identityCheck() : null, "checks", f.checks() == null ? null : Clinic.cut(String.join(", ", f.checks()), 500), "response", Clinic.text(f.response()), "reason", reason,
                "adverse_reaction", Clinic.text(f.adverseReaction()), "witness_name", Clinic.text(f.witnessName()), "nurse_id", me, "nurse_user_id", Principals.userIdOrNull(), "nurse_name", staff.actor(), "created_at", now));
        for (Object[] t : take) db.insert("medication_uses", map("dispensing_line_id", t[0], "administration_id", id, "quantity", t[1], "created_at", now));
        if (f.doseId() != null) db.update("UPDATE medication_doses SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :d", map("s", f.outcome(), "now", now, "d", f.doseId()));
        clinic.event("PRESCRIPTION", lineId, f.outcome(), null, null, given ? StoreService.plain(quantity) + " " + l.str("unitCode") : reason);
        if (Clinic.text(f.adverseReaction()) != null && l.lng("clinicianUserId") != null) {
            notifications.sendTo(List.of(l.lng("clinicianUserId")), NotificationEvent.PATIENT_ESCALATION, "CRITICAL", "A reaction to a medicine was reported", staff.actor() + " reported a reaction on " + l.str("orderNo") + ".", "/hospital/clinical/patients/" + patient, null);
        }
        return db.require("Record", "SELECT * FROM medication_administrations WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    private List<Row> supplies(long lineId) {
        return db.list("SELECT x.id, x.batch_no, x.expiry_date, " + LEFT + " AS \"left\" FROM dispensing_lines x WHERE x.tenant_id = :tenantId AND x.medication_line_id = :l AND x.original_line_id IS NULL ORDER BY x.expiry_date NULLS LAST, x.id FOR UPDATE OF x", map("l", lineId)).stream().filter(x -> x.dec("left").signum() > 0).toList();
    }

    // ------------------------------------------------------------------ not given: returned, wasted, broken

    public record LossForm(@NotNull Long medicationLineId, Long dispensingLineId, @NotNull @Pattern(regexp = "RETURN|WASTAGE|DAMAGED|EXPIRED|SPILLAGE|PART_USED") String kind, @NotNull @Positive BigDecimal quantity, boolean opened, @NotBlank @Size(min = 3, max = 500) String reason) {}

    @Transactional
    public List<Long> lose(LossForm f) {
        Row l = db.require("Prescription", "SELECT l.*, a.ward_id, k.department_id FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id LEFT JOIN admissions a ON a.tenant_id = o.tenant_id AND a.id = o.admission_id LEFT JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id WHERE l.tenant_id = :tenantId AND l.id = :id FOR UPDATE OF l", map("id", f.medicationLineId()));
        if (!Principals.can("hospital.dispensing.create")) clinic.chart(l.lng("patientId"));
        List<Long> out = new ArrayList<>();
        BigDecimal left = Money.qty(f.quantity());
        for (Row s : supplies(f.medicationLineId())) {
            if (f.dispensingLineId() != null && !f.dispensingLineId().equals(s.lng("id"))) continue;
            BigDecimal t = left.min(s.dec("left"));
            if (t.signum() <= 0) break;
            Row d = db.require("Dispensing", "SELECT product_id, batch_no, value, quantity FROM dispensing_lines WHERE tenant_id = :tenantId AND id = :id", map("id", s.lng("id")));
            Instant now = Clock.now();
            boolean back = "RETURN".equals(f.kind());
            long id = db.insert("medication_losses", map("loss_no", numbers.next(DocType.MEDICINE_LOSS), "kind", f.kind(), "dispensing_line_id", s.lng("id"), "medication_line_id", f.medicationLineId(), "patient_id", l.lng("patientId"), "department_id", l.lng("departmentId"), "product_id", d.lng("productId"),
                    "batch_no", d.str("batchNo"), "quantity", t, "value", Money.share(d.dec("value"), t, d.dec("quantity")), "opened", f.opened(), "reason", f.reason().trim(), "status", back ? "AWAITING_INSPECTION" : "RECORDED", "reported_by", Principals.userIdOrNull(), "reported_by_name", staff.actor(), "created_at", now, "updated_at", now));
            db.insert("medication_uses", map("dispensing_line_id", s.lng("id"), "loss_id", id, "quantity", t, "created_at", now));
            clinic.event("PRESCRIPTION", f.medicationLineId(), f.kind(), null, null, StoreService.plain(t) + " " + l.str("unitCode") + ". " + f.reason().trim());
            out.add(id);
            left = left.subtract(t);
            if (left.signum() == 0) break;
        }
        if (left.signum() > 0) throw ApiException.rule("NOT_THAT_MUCH", "Only " + StoreService.plain(f.quantity().subtract(left)) + " " + l.str("unitCode") + " of " + l.str("medicineName") + " is still unused.");
        audit.record("MEDICINE_" + f.kind(), "ORDER", l.lng("orderId"), staff.actor() + " recorded " + StoreService.plain(f.quantity()) + " " + l.str("unitCode") + " as " + f.kind().toLowerCase(Locale.ROOT).replace('_', ' ') + ": " + f.reason().trim());
        return out;
    }

    /** Only a sealed return that somebody else has inspected goes back on the shelf it came from. */
    @Transactional
    public void inspect(long lossId, boolean restock, String note) {
        Row r = db.require("Return", "SELECT r.*, x.dispensing_id FROM medication_losses r JOIN dispensing_lines x ON x.tenant_id = r.tenant_id AND x.id = r.dispensing_line_id WHERE r.tenant_id = :tenantId AND r.id = :id FOR UPDATE OF r", map("id", lossId));
        if (!"AWAITING_INSPECTION".equals(r.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This return has been dealt with.");
        if (r.lng("reportedBy") != null && r.lng("reportedBy").equals(Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "Somebody other than the person returning it must inspect it.");
        if (restock && r.bool("opened")) throw ApiException.rule("OPENED", "Opened medicine cannot go back on the shelf.");
        String why = Clinic.text(note);
        if (why == null || why.length() < 3) throw ApiException.rule("REASON_REQUIRED", "Write what you found.");
        Long back = null;
        if (restock) {
            Row b = db.one("SELECT expiry_date FROM dispensing_lines WHERE tenant_id = :tenantId AND id = :id", map("id", r.lng("dispensingLineId"))).orElseThrow();
            if (b.get("expiryDate") != null && b.date("expiryDate").isBefore(staff.today())) throw ApiException.rule("BATCH_EXPIRED", "This batch has expired and must be destroyed.");
            back = dispensing.giveBack(r.lng("dispensingId"), new DispensingService.ReturnForm(List.of(new DispensingService.ReturnLine(r.lng("dispensingLineId"), r.dec("quantity"))), r.str("reportedByName"), Clinic.cut("Inspected return " + r.str("lossNo") + ": " + why, 500)), true).id();
        }
        db.update("UPDATE medication_losses SET status = :s, decided_by = :u, decided_by_name = :by, decided_at = :now, decision_note = :n, return_dispensing_id = :b, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", restock ? "RESTOCKED" : "DESTROYED", "u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "n", why, "b", back, "id", lossId));
        clinic.event("PRESCRIPTION", r.lng("medicationLineId"), restock ? "RESTOCKED" : "DESTROYED", null, null, why);
        audit.record(restock ? "RETURN_RESTOCKED" : "RETURN_DESTROYED", "MEDICINE_LOSS", lossId, staff.actor() + (restock ? " put back on the shelf " : " destroyed ") + r.str("lossNo") + ": " + why);
    }

    @Transactional(readOnly = true)
    public List<Row> losses(String status) {
        return db.list("""
                \nSELECT r.*, i.name AS product_name, u.code AS unit_code, p.full_name AS patient_name, p.patient_no, d.name AS department_name FROM medication_losses r JOIN products i ON i.tenant_id = r.tenant_id AND i.id = r.product_id JOIN units u ON u.tenant_id = i.tenant_id AND u.id = i.base_unit_id
                  JOIN patients p ON p.tenant_id = r.tenant_id AND p.id = r.patient_id LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id WHERE r.tenant_id = :tenantId AND (CAST(:s AS text) IS NULL OR r.status = :s) ORDER BY r.id DESC LIMIT 200""", map("s", Clinic.text(status)));
    }

    /** What was dispensed for a stay and never given, returned or written off. */
    @Transactional(readOnly = true)
    public List<Row> unused(long admissionId) {
        return db.list("SELECT z.* FROM (SELECT l.id, l.medicine_name, l.unit_code, " + ON_HAND + " AS on_hand FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = :tenantId AND o.admission_id = :a) z WHERE z.on_hand > 0", map("a", admissionId));
    }

    // ------------------------------------------------------------------ the whole story of one medicine

    /** Who prescribed, dispensed, collected and gave it, from which store and batch, and where the rest is. */
    @Transactional(readOnly = true)
    public Row trace(long lineId) {
        Row l = db.require("Prescription", """
                \nSELECT l.id, l.medicine_name, l.unit_code, l.quantity, l.refills, l.status, l.status_note, l.dose, l.dose_unit, l.route, l.frequency, l.duration_days, l.rate, l.instructions, l.patient_id, o.order_no, o.ordered_at, o.clinician_name, o.inpatient, p.full_name AS patient_name, p.patient_no
                  FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id JOIN patients p ON p.tenant_id = l.tenant_id AND p.id = l.patient_id WHERE l.tenant_id = :tenantId AND l.id = :id""", map("id", lineId));
        Map<String, Object> p = map("id", lineId);
        List<Row> supplied = db.list("SELECT x.id, d.id AS dispensing_id, d.dispense_no, d.created_at, d.given_by_name, d.received_by_name, d.received_by_relation, d.from_ward_stock, w.name AS warehouse_name, x.product_name, x.batch_no, x.expiry_date, x.quantity, x.early_refill, x.early_reason, x.next_refill_date, " + LEFT + """
                 \nAS "left", (SELECT COALESCE(SUM(r.quantity), 0) FROM dispensing_lines r WHERE r.tenant_id = x.tenant_id AND r.original_line_id = x.id) AS returned,
                       (SELECT string_agg(CAST(m.id AS text), ', ') FROM stock_movements m WHERE m.tenant_id = x.tenant_id AND m.source_type = 'DISPENSING' AND m.source_id = d.id AND m.source_line_id = x.id) AS movements
                  FROM dispensing_lines x JOIN dispensings d ON d.tenant_id = x.tenant_id AND d.id = x.dispensing_id JOIN warehouses w ON w.tenant_id = d.tenant_id AND w.id = d.warehouse_id WHERE x.tenant_id = :tenantId AND x.medication_line_id = :id AND x.original_line_id IS NULL ORDER BY x.id""", p);
        List<Row> given = db.list("""
                \nSELECT g.id, g.outcome, g.quantity, g.dose, g.dose_unit, g.given_at, g.nurse_name, g.reason, g.response, g.adverse_reaction, k.name AS ward_name, (SELECT string_agg(DISTINCT x.batch_no, ', ') FROM medication_uses u JOIN dispensing_lines x ON x.tenant_id = u.tenant_id AND x.id = u.dispensing_line_id WHERE u.tenant_id = g.tenant_id AND u.administration_id = g.id) AS batches
                  FROM medication_administrations g LEFT JOIN wards k ON k.tenant_id = g.tenant_id AND k.id = g.ward_id WHERE g.tenant_id = :tenantId AND g.line_id = :id ORDER BY g.given_at, g.id""", p);
        List<Row> lost = db.list("SELECT id, loss_no, kind, quantity, batch_no, opened, reason, status, reported_by_name, decided_by_name, decided_at, decision_note, created_at FROM medication_losses WHERE tenant_id = :tenantId AND medication_line_id = :id ORDER BY id", p);
        BigDecimal dispensed = sum(supplied, "quantity"), administered = sum(given, "quantity"), wasted = sum(lost.stream().filter(r -> !"RETURN".equals(r.str("kind")) || "DESTROYED".equals(r.str("status"))).toList(), "quantity"), returned = sum(supplied, "returned"),
                inspecting = sum(lost.stream().filter(r -> "AWAITING_INSPECTION".equals(r.str("status"))).toList(), "quantity");
        return l.with("supplied", supplied).with("given", given).with("losses", lost).with("history", clinic.events("PRESCRIPTION", lineId)).with("dispensed", dispensed).with("administered", administered).with("wasted", wasted).with("returned", returned).with("awaitingInspection", inspecting)
                .with("remaining", sum(supplied, "left")).with("outstanding", l.dec("quantity").multiply(BigDecimal.valueOf(1L + l.integer("refills"))).subtract(dispensed).add(returned).max(BigDecimal.ZERO));
    }

    static BigDecimal sum(List<Row> rows, String key) {
        return rows.stream().map(r -> r.dec(key)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
