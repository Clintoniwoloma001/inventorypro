package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.management.ManagementService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Figures for each role's first page and for management. Counts and patient numbers only: nobody's diagnosis is named here. */
@Service
@RequiredArgsConstructor
public class InsightService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final AuditService audit;
    private final com.inventrypro.hospital.StoreService stores;

    /** What is waiting for the person signed in, by what their role can do. */
    @Transactional(readOnly = true)
    public Map<String, Object> home() {
        Instant now = Clock.now();
        LocalDate day = staff.today();
        long me = clinic.employee() == null ? 0 : clinic.employee();
        Map<String, Object> p = map("me", me, "user", Principals.userIdOrNull() == null ? 0L : Principals.userIdOrNull(), "now", now, "soon", now.plus(1, ChronoUnit.HOURS), "day", day, "from", clinic.at(day, LocalTime.MIN), "expiry", day.plusDays(60));
        Map<String, Object> out = new LinkedHashMap<>();
        if (Principals.can("clinical.queue")) out.put("queue", db.require("Queue", """
                SELECT COUNT(*) FILTER (WHERE stage = 'FRONT_DESK') AS desk, COUNT(*) FILTER (WHERE stage = 'VITALS') AS vitals, COUNT(*) FILTER (WHERE stage IN ('DOCTOR','WITH_DOCTOR')) AS doctor, COUNT(*) FILTER (WHERE stage = 'TESTS') AS tests, COUNT(*) FILTER (WHERE arrival = 'EMERGENCY') AS emergency
                  FROM encounters WHERE tenant_id = :tenantId AND status NOT IN ('COMPLETED','CANCELLED','SCHEDULED')""", p));
        if (Principals.can("appointments.view")) out.put("appointments", db.require("Appointments", """
                SELECT COUNT(*) FILTER (WHERE status IN ('PENDING','CONFIRMED')) AS expected, COUNT(*) FILTER (WHERE status IN ('ARRIVED','IN_PROGRESS','COMPLETED')) AS arrived, COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS missed,
                       (SELECT COUNT(*) FROM appointments x WHERE x.tenant_id = :tenantId AND x.status = 'NEEDS_NEW_TIME') AS need_time FROM appointments WHERE tenant_id = :tenantId AND appointment_date = :day""", p));
        if (Principals.can("clinical.consult")) out.put("doctor", db.require("Patients", """
                SELECT COUNT(*) FILTER (WHERE stage = 'DOCTOR' AND (clinician_id = :me OR clinician_id IS NULL)) AS waiting, COUNT(*) FILTER (WHERE stage = 'WITH_DOCTOR' AND clinician_id = :me) AS open, COUNT(*) FILTER (WHERE clinician_id = :me AND completed_at >= :from) AS seen,
                       (SELECT COUNT(*) FROM admissions a WHERE a.tenant_id = :tenantId AND a.clinician_id = :me AND a.status = 'ADMITTED') AS inpatients,
                       (SELECT COUNT(*) FROM clinical_orders o WHERE o.tenant_id = :tenantId AND o.clinician_id = :me AND o.kind <> 'MEDICATION' AND o.status = 'RESULT_AVAILABLE' AND o.reviewed_at IS NULL) AS results,
                       (SELECT COUNT(*) FROM medication_lines l JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE l.tenant_id = :tenantId AND o.clinician_id = :me AND l.status = 'CLARIFICATION') AS questions
                  FROM encounters WHERE tenant_id = :tenantId AND status <> 'CANCELLED'""", p));
        if (Principals.can("clinical.nursing")) out.put("nurse", db.require("Ward", """
                SELECT (SELECT COUNT(*) FROM admissions a WHERE a.tenant_id = :tenantId AND a.status = 'ADMITTED' AND a.ward_id IN (SELECT id FROM mine)) AS patients,
                       (SELECT COUNT(*) FROM medication_doses d JOIN admissions a ON a.tenant_id = d.tenant_id AND a.patient_id = d.patient_id AND a.status = 'ADMITTED' WHERE d.tenant_id = :tenantId AND d.status = 'DUE' AND d.due_at BETWEEN :now AND :soon AND a.ward_id IN (SELECT id FROM mine)) AS due_soon,
                       (SELECT COUNT(*) FROM medication_doses d JOIN admissions a ON a.tenant_id = d.tenant_id AND a.patient_id = d.patient_id AND a.status = 'ADMITTED' WHERE d.tenant_id = :tenantId AND d.status = 'DUE' AND d.due_at < :now AND a.ward_id IN (SELECT id FROM mine)) AS late,
                       (SELECT COUNT(*) FROM handovers h WHERE h.tenant_id = :tenantId AND h.to_employee_id = :me AND h.status = 'SUBMITTED') AS handovers""".replaceFirst("SELECT", MINE + "SELECT"), p));
        if (Principals.can("hospital.dispensing.create")) out.put("pharmacy", db.require("Pharmacy", """
                SELECT COUNT(*) FILTER (WHERE l.status IN ('PENDING','ACCEPTED')) AS waiting, COUNT(*) FILTER (WHERE l.status = 'PARTIAL') AS part, COUNT(*) FILTER (WHERE l.status = 'CLARIFICATION') AS questions, COUNT(*) FILTER (WHERE l.status = 'UNAVAILABLE') AS unavailable,
                       (SELECT COUNT(*) FROM medication_losses x WHERE x.tenant_id = :tenantId AND x.status = 'AWAITING_INSPECTION') AS returns, (SELECT COUNT(*) FROM product_batches b WHERE b.tenant_id = :tenantId AND b.expiry_date BETWEEN :day AND :expiry) AS expiring
                  FROM medication_lines l WHERE l.tenant_id = :tenantId""", p));
        if (Principals.can("lab.work")) out.put("lab", db.require("Laboratory", "SELECT COUNT(*) FILTER (WHERE status IN ('ORDERED','AWAITING_COLLECTION','REJECTED_SPECIMEN')) AS collect, COUNT(*) FILTER (WHERE status IN ('COLLECTED','RECEIVED','PROCESSING')) AS working, COUNT(*) FILTER (WHERE status = 'AWAITING_VERIFICATION') AS verify, COUNT(*) FILTER (WHERE released_at >= :from) AS released FROM lab_items WHERE tenant_id = :tenantId", p));
        if (Principals.can("clinical.reports")) out.put("services", db.require("Services", "SELECT COUNT(*) AS waiting FROM clinical_orders WHERE tenant_id = :tenantId AND kind IN ('IMAGING','PROCEDURE','OTHER') AND status IN ('SUBMITTED','PENDING','ACCEPTED','IN_PROGRESS')", p));
        return out;
    }

    public record RulesForm(boolean restrictCharts, @NotBlank @Size(max = 500) String administrationChecks, @Min(5) @Max(720) int overdueDoseMinutes, @Min(30) @Max(1440) int missedDoseMinutes, @NotNull @PositiveOrZero BigDecimal highVarianceValue, boolean waitlistEnabled, @Min(1) @Max(365) int bookingWindowDays, @Min(0) @Max(10080) int bookingNoticeMinutes) {}

    @Transactional(readOnly = true)
    public Row rules() {
        return db.require("Hospital settings", "SELECT restrict_charts, administration_checks, overdue_dose_minutes, missed_dose_minutes, high_variance_value, waitlist_enabled, booking_window_days, booking_notice_minutes FROM hospital_profiles WHERE tenant_id = :tenantId", map());
    }

    @Transactional
    public Row rules(RulesForm f) {
        if (f.missedDoseMinutes() <= f.overdueDoseMinutes()) throw ApiException.rule("DOSE_TIMES", "A dose must be late before it counts as missed.");
        String checks = String.join(",", java.util.Arrays.stream(f.administrationChecks().split(",")).map(String::trim).filter(c -> !c.isEmpty()).distinct().toList());
        if (checks.isEmpty()) throw ApiException.rule("CHECKS", "Keep at least one bedside check.");
        Row before = rules();
        db.update("""
                UPDATE hospital_profiles SET restrict_charts = :c, administration_checks = :k, overdue_dose_minutes = :o, missed_dose_minutes = :m, high_variance_value = :v, waitlist_enabled = :w, booking_window_days = :d, booking_notice_minutes = :n, updated_at = :now WHERE tenant_id = :tenantId""",
                map("c", f.restrictCharts(), "k", checks, "o", f.overdueDoseMinutes(), "m", f.missedDoseMinutes(), "v", f.highVarianceValue(), "w", f.waitlistEnabled(), "d", f.bookingWindowDays(), "n", f.bookingNoticeMinutes(), "now", Clock.now()));
        audit.record("CLINICAL_RULES", "ORGANISATION", null, "Changed the clinical and booking rules", null, map("before", before, "after", f));
        return rules();
    }

    /** No contact details and nothing from the staff file. */
    @Transactional(readOnly = true)
    public List<Row> people(String can) {
        return db.list("""
                \nSELECT e.id, e.full_name, e.job_title, d.name AS department_name FROM employees e LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id WHERE e.tenant_id = :tenantId AND e.status = 'ACTIVE'
                   AND (CAST(:can AS text) IS NULL OR EXISTS (SELECT 1 FROM users o WHERE o.tenant_id = e.tenant_id AND o.id = e.user_id AND o.is_owner) OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp ON rp.role_id = ur.role_id AND rp.permission_code = :can WHERE ur.tenant_id = e.tenant_id AND ur.user_id = e.user_id)) ORDER BY e.full_name LIMIT 1000""", map("can", Clinic.text(can)));
    }

    private static final String MINE = """
            WITH mine AS (SELECT w.id FROM wards w WHERE w.tenant_id = :tenantId AND (w.department_id = (SELECT e.department_id FROM employees e WHERE e.tenant_id = :tenantId AND e.id = :me)
              OR EXISTS (SELECT 1 FROM ward_assignments a WHERE a.tenant_id = w.tenant_id AND a.ward_id = w.id AND a.employee_id = :me AND a.from_date <= :day AND (a.to_date IS NULL OR a.to_date >= :day))))
            """;

    // ------------------------------------------------------------------ management

    private static final Set<String> STEPS = Set.of("day", "week", "month", "quarter");

    @Transactional(readOnly = true)
    public Map<String, Object> analytics(LocalDate from, LocalDate to, String step) {
        LocalDate b = to == null ? staff.today() : to, a = from == null ? b.minusDays(29) : from;
        if (a.isAfter(b) || a.isBefore(b.minusYears(3))) throw ApiException.badRequest("DATES", "Choose a period of up to three years.");
        String g = step == null ? "day" : step;
        if (!STEPS.contains(g)) throw ApiException.badRequest("STEP", "Group by day, week, month or quarter.");
        Map<String, Object> p = map("a", clinic.at(a, LocalTime.MIN), "b", clinic.at(b.plusDays(1), LocalTime.MIN), "da", a, "db", b, "zone", staff.zone().getId(), "now", Clock.now());
        Map<String, Object> out = map("from", a, "to", b, "step", g);
        String visit = ManagementService.old("VISIT"), test = ManagementService.old("LAB") + " AND r.state ~* '(complete|released|verified|final)'";
        out.put("patients", db.require("Patients", """
                SELECT (SELECT COUNT(*) FROM patients WHERE tenant_id = :tenantId AND status <> 'DUPLICATE') AS registered, (SELECT COUNT(*) FROM patients WHERE tenant_id = :tenantId AND status <> 'DUPLICATE' AND registered_on BETWEEN :da AND :db) AS new_patients,
                       (SELECT COUNT(DISTINCT z.patient_id) FROM (SELECT y.patient_id, y.at, MIN(y.at) OVER (PARTITION BY y.patient_id) AS first_at FROM (SELECT patient_id, (arrived_at AT TIME ZONE 'UTC') AT TIME ZONE :zone AS at FROM encounters WHERE tenant_id = :tenantId AND status <> 'CANCELLED' AND arrived_at IS NOT NULL UNION ALL SELECT r.patient_id, r.happened_at#VISIT#) y) z
                          WHERE z.at > z.first_at AND CAST(z.at AS date) BETWEEN :da AND :db) AS returning_patients,
                       (SELECT COUNT(*) FROM admissions WHERE tenant_id = :tenantId AND status = 'ADMITTED') AS inpatients, (SELECT COUNT(*) FROM admissions WHERE tenant_id = :tenantId AND admitted_at >= :a AND admitted_at < :b) AS admitted, (SELECT COUNT(*) FROM admissions WHERE tenant_id = :tenantId AND discharged_at >= :a AND discharged_at < :b) AS discharged,
                       (SELECT ROUND(AVG(EXTRACT(EPOCH FROM (discharged_at - admitted_at)) / 86400), 1) FROM admissions WHERE tenant_id = :tenantId AND discharged_at >= :a AND discharged_at < :b) AS average_stay, (SELECT COUNT(*) FROM procedures WHERE tenant_id = :tenantId AND started_at >= :a AND started_at < :b) AS operations""".replace("#VISIT#", visit), p));
        // What the old system held, on the days it happened.
        out.put("brought", db.require("History", "SELECT (SELECT COUNT(*)" + visit + " AND CAST(r.happened_at AS date) BETWEEN :da AND :db) AS visits, (SELECT COUNT(*)" + test + " AND CAST(r.happened_at AS date) BETWEEN :da AND :db) AS tests", p));
        out.put("visits", db.require("Visits", """
                SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed, COUNT(*) FILTER (WHERE status <> 'COMPLETED') AS pending, COUNT(*) FILTER (WHERE arrival = 'EMERGENCY') AS emergency, COUNT(*) FILTER (WHERE arrival = 'REFERRED') AS referred, COUNT(*) FILTER (WHERE arrival = 'APPOINTMENT') AS booked, COUNT(*) FILTER (WHERE arrival = 'WALK_IN') AS walk_in,
                       COUNT(*) FILTER (WHERE disposition = 'ADMIT') AS admitted, COUNT(*) FILTER (WHERE follow_up_on IS NOT NULL) AS follow_ups, ROUND(AVG(EXTRACT(EPOCH FROM (started_at - arrived_at)) / 60) FILTER (WHERE started_at IS NOT NULL)) AS wait_minutes, ROUND(AVG(EXTRACT(EPOCH FROM (completed_at - arrived_at)) / 60) FILTER (WHERE completed_at IS NOT NULL)) AS visit_minutes
                  FROM encounters WHERE tenant_id = :tenantId AND status <> 'CANCELLED' AND arrived_at >= :a AND arrived_at < :b""", p));
        out.put("trend", db.list("""
                SELECT z.day, SUM(z.visits) AS visits, SUM(z.new_patients) AS new_patients, SUM(z.admissions) AS admissions, SUM(z.prescriptions) AS prescriptions, SUM(z.tests) AS tests FROM (
                  SELECT bucket(arrived_at) AS day, 1 AS visits, 0 AS new_patients, 0 AS admissions, 0 AS prescriptions, 0 AS tests FROM encounters WHERE tenant_id = :tenantId AND status <> 'CANCELLED' AND arrived_at >= :a AND arrived_at < :b
                  UNION ALL SELECT CAST(date_trunc('#STEP#', CAST(registered_on AS timestamp)) AS date), 0, 1, 0, 0, 0 FROM patients WHERE tenant_id = :tenantId AND status <> 'DUPLICATE' AND registered_on BETWEEN :da AND :db
                  UNION ALL SELECT CAST(date_trunc('#STEP#', r.happened_at) AS date), 1, 0, 0, 0, 0#VISIT# AND CAST(r.happened_at AS date) BETWEEN :da AND :db
                  UNION ALL SELECT CAST(date_trunc('#STEP#', r.happened_at) AS date), 0, 0, 0, 0, 1#TEST# AND CAST(r.happened_at AS date) BETWEEN :da AND :db
                  UNION ALL SELECT bucket(admitted_at), 0, 0, 1, 0, 0 FROM admissions WHERE tenant_id = :tenantId AND admitted_at >= :a AND admitted_at < :b
                  UNION ALL SELECT bucket(ordered_at), 0, 0, 0, 1, 0 FROM clinical_orders WHERE tenant_id = :tenantId AND kind = 'MEDICATION' AND ordered_at >= :a AND ordered_at < :b
                  UNION ALL SELECT bucket(released_at), 0, 0, 0, 0, 1 FROM lab_items WHERE tenant_id = :tenantId AND released_at >= :a AND released_at < :b) z GROUP BY z.day ORDER BY z.day"""
                .replaceAll("bucket\\((\\w+)\\)", "CAST(date_trunc('" + g + "', ($1 AT TIME ZONE 'UTC') AT TIME ZONE :zone) AS date)").replace("#STEP#", g).replace("#VISIT#", visit).replace("#TEST#", test), p));
        out.put("doctors", db.list("""
                SELECT e.full_name AS name, COUNT(*) AS visits, COUNT(*) FILTER (WHERE v.status = 'COMPLETED') AS completed, ROUND(AVG(EXTRACT(EPOCH FROM (v.completed_at - v.started_at)) / 60) FILTER (WHERE v.completed_at IS NOT NULL)) AS minutes
                  FROM encounters v JOIN employees e ON e.tenant_id = v.tenant_id AND e.id = v.clinician_id WHERE v.tenant_id = :tenantId AND v.status <> 'CANCELLED' AND v.arrived_at >= :a AND v.arrived_at < :b GROUP BY e.full_name ORDER BY visits DESC LIMIT 30""", p));
        out.put("bookings", db.list("""
                SELECT d.display_name AS doctor, s.name AS specialty, COUNT(*) AS booked, COUNT(*) FILTER (WHERE a.status IN ('ARRIVED','IN_PROGRESS','COMPLETED')) AS attended, COUNT(*) FILTER (WHERE a.status = 'NO_SHOW') AS missed, COUNT(*) FILTER (WHERE a.status = 'CANCELLED') AS cancelled, COUNT(*) FILTER (WHERE a.source = 'PUBLIC') AS online,
                       (d.max_per_day * COUNT(DISTINCT a.appointment_date)) AS places FROM appointments a JOIN doctor_profiles d ON d.tenant_id = a.tenant_id AND d.id = a.doctor_id LEFT JOIN specialties s ON s.tenant_id = a.tenant_id AND s.id = a.specialty_id
                 WHERE a.tenant_id = :tenantId AND a.status <> 'RESCHEDULED' AND a.appointment_date BETWEEN :da AND :db GROUP BY d.display_name, s.name, d.max_per_day ORDER BY booked DESC LIMIT 30""", p));
        out.put("medicines", db.require("Medicines", """
                SELECT (SELECT COUNT(*) FROM clinical_orders WHERE tenant_id = :tenantId AND kind = 'MEDICATION' AND ordered_at >= :a AND ordered_at < :b) AS prescriptions, COUNT(*) AS lines, COUNT(*) FILTER (WHERE l.status IN ('PENDING','ACCEPTED','CLARIFICATION','UNAVAILABLE')) AS waiting, COUNT(*) FILTER (WHERE l.status = 'PARTIAL') AS part, COUNT(*) FILTER (WHERE l.status = 'DISPENSED') AS dispensed,
                       (SELECT COUNT(*) FROM medication_doses d WHERE d.tenant_id = :tenantId AND d.due_at >= :a AND d.due_at < LEAST(:b, :now) AND d.status <> 'CANCELLED') AS doses_due, (SELECT COUNT(*) FROM medication_doses d WHERE d.tenant_id = :tenantId AND d.due_at >= :a AND d.due_at < LEAST(:b, :now) AND d.status IN ('GIVEN','PARTIAL')) AS doses_given,
                       (SELECT COUNT(*) FROM medication_doses d WHERE d.tenant_id = :tenantId AND d.due_at >= :a AND d.due_at < LEAST(:b, :now) AND d.status = 'MISSED') AS doses_missed, (SELECT COUNT(*) FROM medication_doses d WHERE d.tenant_id = :tenantId AND d.due_at >= :a AND d.due_at < LEAST(:b, :now) AND d.status = 'DUE') AS doses_unrecorded,
                       (SELECT COALESCE(SUM(value), 0) FROM medication_losses x WHERE x.tenant_id = :tenantId AND x.created_at >= :a AND x.created_at < :b AND x.status IN ('RECORDED','DESTROYED')) AS lost_value, (SELECT COUNT(*) FROM medication_losses x WHERE x.tenant_id = :tenantId AND x.created_at >= :a AND x.created_at < :b AND x.kind = 'RETURN') AS returns
                  FROM medication_lines l WHERE l.tenant_id = :tenantId AND l.created_at >= :a AND l.created_at < :b""", p));
        List<Row> prescribed = db.list("SELECT l.medicine_name AS name, COUNT(*) AS times, SUM(l.quantity) AS quantity, l.unit_code, MAX(COALESCE(l.product_id, l.matched_product_id)) AS product_id FROM medication_lines l WHERE l.tenant_id = :tenantId AND l.created_at >= :a AND l.created_at < :b GROUP BY l.medicine_name, l.unit_code ORDER BY times DESC LIMIT 15", p);
        out.put("prescribed", prescribed);
        stores.expiry(prescribed, "productId", null);
        // Every batch of medicine in stock, the first to expire first, whatever period is chosen.
        out.put("expiry", stores.batches(null, null, null).stream().filter(x -> "PHARMACEUTICALS".equals(x.str("supplyType"))).toList());
        out.put("early", db.require("Early supplies", "SELECT COUNT(*) AS n, COUNT(DISTINCT d.patient_id) AS patients, COUNT(DISTINCT d.given_by_user_id) AS staff FROM dispensings d WHERE d.tenant_id = :tenantId AND d.early_refill AND d.dispensed_on BETWEEN :da AND :db", p));
        // Groups of one or two people are left out, so a figure never points at a patient.
        out.put("conditions", db.list("SELECT g.title AS name, g.code, COUNT(DISTINCT g.patient_id) AS patients FROM diagnoses g WHERE g.tenant_id = :tenantId AND g.diagnosed_on BETWEEN :da AND :db GROUP BY g.title, g.code HAVING COUNT(DISTINCT g.patient_id) >= 3 ORDER BY patients DESC LIMIT 15", p));
        out.put("lab", db.require("Laboratory", """
                SELECT COUNT(*) FILTER (WHERE i.created_at >= :a AND i.created_at < :b) AS ordered, COUNT(*) FILTER (WHERE i.released_at >= :a AND i.released_at < :b) AS released, COUNT(*) FILTER (WHERE i.status NOT IN ('RELEASED','CANCELLED')) AS waiting, ROUND(CAST(AVG(EXTRACT(EPOCH FROM (i.released_at - i.created_at)) / 3600) FILTER (WHERE i.released_at >= :a AND i.released_at < :b) AS numeric), 1) AS hours,
                       COUNT(*) FILTER (WHERE i.released_at >= :a AND i.released_at < :b AND i.released_at > i.created_at + COALESCE(t.turnaround_hours, 24) * INTERVAL '1 hour') AS late FROM lab_items i LEFT JOIN lab_tests t ON t.tenant_id = i.tenant_id AND t.id = i.test_id WHERE i.tenant_id = :tenantId""", p));
        out.put("tests", db.list("SELECT i.test_name AS name, COUNT(*) AS times FROM lab_items i WHERE i.tenant_id = :tenantId AND i.created_at >= :a AND i.created_at < :b AND i.status <> 'CANCELLED' GROUP BY i.test_name ORDER BY times DESC LIMIT 15", p));
        out.put("stores", db.list("""
                SELECT w.name, (SELECT COALESCE(SUM(s.total_value), 0) FROM stock_balances s WHERE s.tenant_id = w.tenant_id AND s.warehouse_id = w.id) AS stock_value, COALESCE(-SUM(m.value) FILTER (WHERE m.movement_type IN ('DISPENSE','PATIENT_USE')), 0) AS patient_use, COALESCE(-SUM(m.value) FILTER (WHERE m.movement_type IN ('DEPARTMENT_USE','DEPARTMENT_ISSUE')), 0) AS department_use,
                       COALESCE(-SUM(m.value) FILTER (WHERE m.movement_type IN ('WASTAGE','DAMAGE')), 0) AS wasted, COALESCE(-SUM(m.value) FILTER (WHERE m.movement_type = 'TRANSFER_OUT'), 0) AS sent, COALESCE(SUM(m.value) FILTER (WHERE m.movement_type = 'TRANSFER_IN'), 0) AS received
                  FROM warehouses w LEFT JOIN stock_movements m ON m.tenant_id = w.tenant_id AND m.warehouse_id = w.id AND m.movement_date BETWEEN :da AND :db WHERE w.tenant_id = :tenantId AND w.status = 'ACTIVE' GROUP BY w.tenant_id, w.id, w.name ORDER BY w.name""", p));
        return out;
    }

    // ------------------------------------------------------------------ can the figures be trusted

    private record Check(String key, String title, String why, String link, String sql) {}

    /** Gaps in what people record, each with what it does to the figures and where to put it right. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> quality() {
        Map<String, Object> p = map("now", Clock.now(), "day", Clock.now().minus(1, ChronoUnit.DAYS), "week", Clock.now().minus(7, ChronoUnit.DAYS), "month", Clock.now().minus(30, ChronoUnit.DAYS), "today", staff.today());
        List<Check> checks = List.of(
                new Check("IDENTITY", "Patients without a phone number or date of birth", "They are harder to tell apart, so the same person may be registered twice.", "/hospital/patients", "FROM patients x WHERE x.tenant_id = :tenantId AND x.status = 'ACTIVE' AND (x.phone IS NULL OR x.date_of_birth IS NULL)|x.patient_no"),
                new Check("DUPLICATES", "Possible duplicate patients not yet decided", "A medicine collected twice under two records gives no warning.", "/hospital/patients/duplicates", "FROM patient_duplicates x JOIN patients q ON q.tenant_id = x.tenant_id AND q.id = x.patient_id WHERE x.tenant_id = :tenantId AND x.status = 'OPEN'|q.patient_no"),
                new Check("OPEN_VISITS", "Visits still open after a day", "Waiting times and the number of patients here look higher than they are.", "/hospital/front-desk", "FROM encounters x WHERE x.tenant_id = :tenantId AND x.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED') AND x.arrived_at < :day AND NOT EXISTS (SELECT 1 FROM admissions a WHERE a.tenant_id = x.tenant_id AND a.patient_id = x.patient_id AND a.status = 'ADMITTED')|x.encounter_no"),
                new Check("NO_DIAGNOSIS", "Finished visits with no diagnosis, last 30 days", "They are missing from every report on conditions treated.", "/hospital/analytics", "FROM encounters x WHERE x.tenant_id = :tenantId AND x.status = 'COMPLETED' AND x.completed_at >= :month AND NOT EXISTS (SELECT 1 FROM diagnoses g WHERE g.tenant_id = x.tenant_id AND g.encounter_id = x.id)|x.encounter_no"),
                new Check("NO_VITALS", "Inpatients with no observations in a day", "A change in the patient could go unseen.", "/hospital/ward", "FROM admissions x WHERE x.tenant_id = :tenantId AND x.status = 'ADMITTED' AND x.admitted_at < :day AND NOT EXISTS (SELECT 1 FROM observations o WHERE o.tenant_id = x.tenant_id AND o.patient_id = x.patient_id AND o.taken_at >= :day)|x.admission_no"),
                new Check("DOSES", "Doses past their time with nothing recorded", "Nobody can say whether the medicine was given.", "/hospital/ward", "FROM medication_doses x JOIN patients q ON q.tenant_id = x.tenant_id AND q.id = x.patient_id WHERE x.tenant_id = :tenantId AND x.status = 'DUE' AND x.due_at < :now - (SELECT h.missed_dose_minutes * INTERVAL '1 minute' FROM hospital_profiles h WHERE h.tenant_id = :tenantId)|q.patient_no"),
                new Check("TYPED", "Typed medicines not matched to a stock item", "They cannot be checked against stock or dispensed.", "/hospital/pharmacy", "FROM medication_lines x WHERE x.tenant_id = :tenantId AND x.product_id IS NULL AND x.matched_product_id IS NULL AND x.status IN ('PENDING','ACCEPTED')|x.medicine_name"),
                new Check("NOT_FOR_WHOM", "Ward and theatre items used without naming a patient, last 7 days", "You can see how much gauze went, but not on whom.", "/hospital/usage", "FROM stock_usages x JOIN wards w ON w.tenant_id = x.tenant_id AND w.id = x.ward_id WHERE x.tenant_id = :tenantId AND x.purpose = 'DEPARTMENT' AND x.created_at >= :week|x.usage_no"),
                new Check("NO_COST", "Items in stock with no cost", "Use, waste and losses of these items show as nothing.", "/hospital/inventory", "FROM stock_balances x JOIN products i ON i.tenant_id = x.tenant_id AND i.id = x.product_id WHERE x.tenant_id = :tenantId AND x.quantity > 0 AND x.total_value = 0|i.name"),
                new Check("NO_EXPIRY", "Batches in stock with no expiry date", "They never appear in expiry warnings.", "/hospital/stores", BATCHES + " AND b.expiry_date IS NULL|i.name || ' ' || x.batch_no"),
                new Check("EXPIRED", "Expired batches still in stock", "They count as usable stock but cannot be given.", "/hospital/stores", BATCHES + " AND b.expiry_date < :today|i.name || ' ' || x.batch_no"),
                new Check("LATE_RESULTS", "Results waiting over a day to be verified", "The doctor cannot see them yet.", "/hospital/laboratory", "FROM lab_items x WHERE x.tenant_id = :tenantId AND x.status = 'AWAITING_VERIFICATION' AND x.updated_at < :day|x.test_name"),
                new Check("ALLERGIES", "Patients seen in the last 30 days with no allergy answer", "The allergy warning can only speak for what was written down, even if the answer is none.", "/hospital/patients", "FROM patients x WHERE x.tenant_id = :tenantId AND x.status = 'ACTIVE' AND COALESCE(TRIM(x.allergies), '') = '' AND NOT EXISTS (SELECT 1 FROM patient_allergies y WHERE y.tenant_id = x.tenant_id AND y.patient_id = x.id) AND EXISTS (SELECT 1 FROM encounters e WHERE e.tenant_id = x.tenant_id AND e.patient_id = x.id AND e.arrived_at >= :month)|x.patient_no"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Check c : checks) {
            int bar = c.sql().indexOf('|');
            List<Row> found = db.list("SELECT " + c.sql().substring(bar + 1) + " AS name, COUNT(*) OVER () AS n " + c.sql().substring(0, bar) + " ORDER BY 1 LIMIT 8", p);
            out.add(map("key", c.key(), "title", c.title(), "why", c.why(), "link", c.link(), "count", found.isEmpty() ? 0 : found.getFirst().lng("n"), "examples", found.stream().map(r -> r.str("name")).distinct().toList()));
        }
        return out;
    }

    private static final String BATCHES = "FROM (SELECT m.tenant_id, m.product_id, m.batch_no FROM stock_movements m WHERE m.tenant_id = :tenantId AND m.batch_no IS NOT NULL GROUP BY m.tenant_id, m.product_id, m.batch_no HAVING SUM(m.quantity) > 0) x JOIN products i ON i.tenant_id = x.tenant_id AND i.id = x.product_id LEFT JOIN product_batches b ON b.tenant_id = x.tenant_id AND b.product_id = x.product_id AND b.batch_no = x.batch_no WHERE x.tenant_id = :tenantId";
}
