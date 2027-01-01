package com.inventrypro.hospital.management;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.RestockService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How the hospital is doing, for its owner and administrators. Every measure is one query over the records themselves: the card, the
 * comparison with the period before, the chart, the breakdowns and the list behind it can therefore never disagree. A filter that a
 * measure has no record of is named as not applied, rather than quietly ignored.
 */
@Service
@RequiredArgsConstructor
public class ManagementService {
    public record Filter(LocalDate from, LocalDate to, Long branchId, Long departmentId, Long doctorId, Long patientId, String caseType) {}

    /** {@code from} carries the joins and fixed conditions; the rest are columns of it, null where it has none. */
    private record Measure(String key, String group, String label, String about, String unit, String good, String from, String value, String on, String branch, String department, String doctor, String patient, String caseType, Map<String, String> by, String columns) {}

    private static final String LOCAL = "CAST((%s AT TIME ZONE 'UTC') AT TIME ZONE :zone AS date)";
    private static final String PEOPLE = " LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = %s LEFT JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = %s";
    private static final String DEPARTMENT = "COALESCE(d.name, 'No department')", DOCTOR = "COALESCE(e.full_name, 'No doctor named')";

    private static String local(String c) {
        return LOCAL.formatted(c);
    }

    private static Map<String, String> by(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static final String VISITS = "encounters x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id" + PEOPLE.formatted("x.department_id", "x.clinician_id") + " WHERE x.tenant_id = :tenantId AND x.arrived_at IS NOT NULL AND x.status <> 'CANCELLED'";
    private static final String HERE = "Hospital OS", RECORDED = "Recorded in", RECORDED_IN = "COALESCE(x.source, '" + HERE + "')";

    /** The last version of each entry of one kind in the history brought in from another system. It belongs to the main branch and names no department or doctor. */
    public static String old(String kind) {
        return " FROM previous_records r WHERE r.tenant_id = :tenantId AND r.kind = '" + kind + "' AND r.happened_at IS NOT NULL AND NOT EXISTS (SELECT 1 FROM previous_records n WHERE n.tenant_id = r.tenant_id AND n.source = r.source AND n.kind = r.kind AND n.source_ref = r.source_ref AND n.version_no > r.version_no)";
    }

    /** Visits made here and those the old system held, so that activity covers the same days as the bills brought in with it. */
    private static final String SEEN = "(SELECT v.tenant_id, v.id, v.encounter_no, v.patient_id, v.branch_id, v.department_id, v.clinician_id, v.kind, v.arrival, " + local("v.arrived_at") + " AS day, NULL AS source FROM encounters v WHERE v.tenant_id = :tenantId AND v.arrived_at IS NOT NULL AND v.status <> 'CANCELLED'"
            + " UNION ALL SELECT r.tenant_id, r.id, r.title, r.patient_id, CAST(:home AS bigint), NULL, NULL, NULL, NULL, CAST(r.happened_at AS date), r.source" + old("VISIT") + ") x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id" + PEOPLE.formatted("x.department_id", "x.clinician_id") + " WHERE x.tenant_id = :tenantId";
    private static final String BOOKED = "(SELECT v.tenant_id, v.id, v.booking_ref, v.full_name, v.patient_id, v.branch_id, v.doctor_id, v.status, CASE v.source WHEN 'PUBLIC' THEN 'Patient, online' ELSE 'Staff' END AS booked_by, v.appointment_date AS day, NULL AS source FROM appointments v WHERE v.tenant_id = :tenantId AND v.status <> 'RESCHEDULED'"
            + " UNION ALL SELECT r.tenant_id, r.id, r.title, q.full_name, r.patient_id, CAST(:home AS bigint), NULL, COALESCE(r.state, 'Not recorded'), 'Old system', CAST(r.happened_at AS date), r.source FROM patients q JOIN (SELECT r.*" + old("APPOINTMENT") + ") r ON r.tenant_id = q.tenant_id AND r.patient_id = q.id) x"
            + " LEFT JOIN doctor_profiles dp ON dp.tenant_id = x.tenant_id AND dp.id = x.doctor_id LEFT JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = dp.employee_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = e.department_id WHERE x.tenant_id = :tenantId";
    private static final String RESULTS = "(SELECT i.tenant_id, i.id, o.order_no, i.patient_id, o.branch_id, COALESCE(v.department_id, o.department_id) AS department_id, o.clinician_id, v.kind, i.test_name, " + local("i.released_at") + " AS day, NULL AS source FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id LEFT JOIN encounters v ON v.tenant_id = i.tenant_id AND v.id = o.encounter_id WHERE i.tenant_id = :tenantId AND i.released_at IS NOT NULL"
            + " UNION ALL SELECT r.tenant_id, r.id, r.source_ref, r.patient_id, CAST(:home AS bigint), NULL, NULL, NULL, r.title, CAST(r.happened_at AS date), r.source" + old("LAB") + " AND r.state ~* '(complete|released|verified|final)') x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id" + PEOPLE.formatted("x.department_id", "x.clinician_id") + " WHERE x.tenant_id = :tenantId";
    private static final String BROUGHT = "(SELECT MIN(r.source) FROM patient_import_links r WHERE r.tenant_id = x.tenant_id AND r.patient_id = x.id)";
    private static final String VISIT_ROW = "x.id AS ref, x.encounter_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, " + DEPARTMENT + " AS department, x.kind AS detail";
    private static final String ADMISSIONS = "admissions x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id JOIN wards w ON w.tenant_id = x.tenant_id AND w.id = x.ward_id" + PEOPLE.formatted("w.department_id", "x.clinician_id") + " WHERE x.tenant_id = :tenantId";
    private static final String APPOINTMENTS = "appointments x JOIN doctor_profiles dp ON dp.tenant_id = x.tenant_id AND dp.id = x.doctor_id JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = dp.employee_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = e.department_id WHERE x.tenant_id = :tenantId AND x.status <> 'RESCHEDULED'";
    private static final String APPOINTMENT_ROW = "x.id AS ref, x.booking_ref AS number, x.full_name AS patient, NULL AS patient_no, e.full_name AS doctor, " + DEPARTMENT + " AS department, x.status AS detail";
    /** What each bill line was for, and through that the doctor who ordered it. A discount is shared over the bill's lines. */
    private static final String INCOME = "patient_bill_lines l JOIN patient_bills x ON x.tenant_id = l.tenant_id AND x.id = l.bill_id LEFT JOIN service_prices s ON s.tenant_id = l.tenant_id AND s.id = l.service_id"
            + " LEFT JOIN lab_items li ON li.tenant_id = l.tenant_id AND l.source_type = 'LAB' AND li.id = l.source_id LEFT JOIN dispensing_lines dl ON dl.tenant_id = l.tenant_id AND l.source_type = 'DISPENSED' AND dl.id = l.source_id LEFT JOIN dispensings dg ON dg.tenant_id = l.tenant_id AND dg.id = dl.dispensing_id"
            + " LEFT JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = CASE l.source_type WHEN 'LAB' THEN li.order_id WHEN 'ORDER' THEN l.source_id WHEN 'DISPENSED' THEN dg.order_id END"
            + " LEFT JOIN procedures pr ON pr.tenant_id = l.tenant_id AND l.source_type = 'PROCEDURE' AND pr.id = l.source_id LEFT JOIN encounters v ON v.tenant_id = l.tenant_id AND v.id = CASE WHEN l.source_type = 'VISIT' THEN l.source_id ELSE o.encounter_id END"
            + " LEFT JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = COALESCE(o.clinician_id, pr.surgeon_id, v.clinician_id) LEFT JOIN departments d ON d.tenant_id = l.tenant_id AND d.id = COALESCE(v.department_id, e.department_id) WHERE l.tenant_id = :tenantId AND x.status <> 'CANCELLED'";
    private static final String STOCK_OUT = "stock_movements x JOIN products i ON i.tenant_id = x.tenant_id AND i.id = x.product_id JOIN warehouses w ON w.tenant_id = x.tenant_id AND w.id = x.warehouse_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = w.department_id WHERE x.tenant_id = :tenantId";
    private static final String LEDGER = "journal_lines x JOIN journal_entries j ON j.tenant_id = x.tenant_id AND j.id = x.journal_entry_id JOIN accounts a ON a.tenant_id = x.tenant_id AND a.id = x.account_id LEFT JOIN branches b ON b.tenant_id = x.tenant_id AND b.id = x.branch_id WHERE x.tenant_id = :tenantId AND j.entry_type <> 'CLOSING'";

    private static final List<Measure> MEASURES = List.of(
            new Measure("visits", "PATIENTS", "Patients seen", "Visits, by the day the patient arrived, with those the old system held", "COUNT", "UP", SEEN, "COUNT(*)", "x.day", "x.branch_id", "x.department_id", "x.clinician_id", "x.patient_id", "x.kind",
                    by("Kind of visit", "COALESCE(x.kind, 'Not recorded')", "Department", DEPARTMENT, "Doctor", DOCTOR, "How they came", "COALESCE(x.arrival, 'Not recorded')", RECORDED, RECORDED_IN), VISIT_ROW + ", x.source AS imported_from, x.patient_id"),
            new Measure("newPatients", "PATIENTS", "New patients", "By the day they were first registered, here or in the old system", "COUNT", "UP",
                    "patients x LEFT JOIN users u ON u.tenant_id = x.tenant_id AND u.id = x.created_by WHERE x.tenant_id = :tenantId AND x.status <> 'DUPLICATE'", "COUNT(*)", "x.registered_on", null, null, null, "x.id", null,
                    by("Sex", "COALESCE(x.sex, 'Not recorded')", "Registered by", "CASE WHEN " + BROUGHT + " IS NOT NULL THEN 'Old system' ELSE COALESCE(u.full_name, 'Not recorded') END", RECORDED, "COALESCE(" + BROUGHT + ", '" + HERE + "')"), "x.id AS ref, x.patient_no AS number, x.full_name AS patient, x.patient_no, NULL AS doctor, NULL AS department, x.sex AS detail"),
            new Measure("wait", "PATIENTS", "Wait to see a doctor", "Average minutes from arriving to the start of the consultation", "MINUTES", "DOWN", VISITS + " AND x.started_at IS NOT NULL", "ROUND(AVG(EXTRACT(EPOCH FROM x.started_at - x.arrived_at) / 60))", local("x.arrived_at"), "x.branch_id", "x.department_id", "x.clinician_id", "x.patient_id", "x.kind",
                    by("Department", DEPARTMENT, "Doctor", DOCTOR, "Kind of visit", "x.kind"), VISIT_ROW),
            new Measure("admissions", "PATIENTS", "Admissions", "Patients admitted to a ward", "COUNT", null, ADMISSIONS, "COUNT(*)", local("x.admitted_at"), "x.branch_id", "w.department_id", "x.clinician_id", "x.patient_id", "x.source",
                    by("Ward", "w.name", "How they came", "x.source", "Doctor", DOCTOR), "x.id AS ref, x.admission_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, w.name AS department, x.status AS detail"),
            new Measure("stay", "PATIENTS", "Length of stay", "Average days on the ward, for patients discharged in the period", "DAYS", null, ADMISSIONS + " AND x.status = 'DISCHARGED'", "ROUND(CAST(AVG(EXTRACT(EPOCH FROM x.discharged_at - x.admitted_at) / 86400) AS numeric), 1)", local("x.discharged_at"), "x.branch_id", "w.department_id", "x.clinician_id", "x.patient_id", "x.source",
                    by("Ward", "w.name", "Outcome", "x.outcome", "Doctor", DOCTOR), "x.id AS ref, x.admission_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, w.name AS department, x.outcome AS detail"),
            new Measure("appointments", "PATIENTS", "Appointments", "Booked for the period, online, by staff or in the old system", "COUNT", "UP", BOOKED, "COUNT(*)", "x.day", "x.branch_id", "e.department_id", "dp.employee_id", "x.patient_id", null,
                    by("Doctor", DOCTOR, "Status", "x.status", "Booked by", "x.booked_by", RECORDED, RECORDED_IN), APPOINTMENT_ROW + ", x.source AS imported_from, x.patient_id"),
            new Measure("missed", "PATIENTS", "Missed appointments", "Patients who did not come", "COUNT", "DOWN", APPOINTMENTS + " AND x.status = 'NO_SHOW'", "COUNT(*)", "x.appointment_date", "x.branch_id", "e.department_id", "dp.employee_id", "x.patient_id", null, by("Doctor", "e.full_name"), APPOINTMENT_ROW),

            new Measure("billed", "MONEY", "Billed", "Patient bills made, after discounts, whether paid yet or not", "MONEY", "UP", INCOME, "COALESCE(ROUND(SUM(l.amount * x.total / NULLIF(x.subtotal, 0)), 2), 0)", "x.billed_on", "x.branch_id", "COALESCE(v.department_id, e.department_id)", "e.id", "x.patient_id", "v.kind",
                    by("What for", "CASE WHEN l.source_type = 'DISPENSED' THEN 'MEDICINES' WHEN x.imported_from IS NOT NULL THEN 'Imported from ' || x.imported_from ELSE COALESCE(s.kind, l.source_type, 'OTHER') END", RECORDED, "COALESCE(x.imported_from, '" + HERE + "')", "Service or item", "l.description", "Doctor", DOCTOR, "Department", DEPARTMENT, "Payer", "COALESCE(x.payer_name, 'Patients themselves')"),
                    "x.id AS ref, x.bill_no AS number, x.patient_name AS patient, x.patient_no, " + DOCTOR + " AS doctor, " + DEPARTMENT + " AS department, l.description AS detail, l.amount"),
            new Measure("received", "MONEY", "Received", "Payments taken from patients and HMOs", "MONEY", "UP", "patient_payments x JOIN patient_bills b ON b.tenant_id = x.tenant_id AND b.id = x.bill_id WHERE x.tenant_id = :tenantId AND x.status = 'POSTED'", "COALESCE(SUM(x.amount), 0)", "x.paid_on", "x.branch_id", null, null, "x.patient_id", null,
                    by("Method", "x.method", "Received by", "x.received_by_name", "Payer", "COALESCE(b.payer_name, 'Patients themselves')"), "x.bill_id AS ref, x.receipt_no AS number, b.patient_name AS patient, b.patient_no, NULL AS doctor, NULL AS department, x.method AS detail, x.amount"),
            new Measure("discounts", "MONEY", "Discounts given", "Taken off patients' bills", "MONEY", "DOWN", "patient_bills x WHERE x.tenant_id = :tenantId AND x.status <> 'CANCELLED' AND x.discount > 0", "COALESCE(SUM(x.discount), 0)", "x.billed_on", "x.branch_id", null, null, "x.patient_id", null,
                    by("Given by", "x.created_by_name", "Reason", "COALESCE(x.discount_reason, 'None given')"), "x.id AS ref, x.bill_no AS number, x.patient_name AS patient, x.patient_no, NULL AS doctor, NULL AS department, x.discount_reason AS detail, x.discount AS amount"),
            new Measure("income", "MONEY", "Income in the accounts", "All revenue posted, from every source. A bill counts on the day it is made, paid or not", "MONEY", "UP", LEDGER + " AND a.type = 'REVENUE'", "COALESCE(SUM(x.credit - x.debit), 0)", "j.entry_date", "x.branch_id", null, null, null, null,
                    by("Account", "a.name", "Branch", "b.name"), "j.id AS ref, j.entry_no AS number, NULL AS patient, NULL AS patient_no, NULL AS doctor, a.name AS department, j.memo AS detail, x.credit - x.debit AS amount"),
            new Measure("costs", "MONEY", "Costs in the accounts", "Everything spent or used up: medicines, salaries, running costs", "MONEY", "DOWN", LEDGER + " AND a.type IN ('COGS','EXPENSE')", "COALESCE(SUM(x.debit - x.credit), 0)", "j.entry_date", "x.branch_id", null, null, null, null,
                    by("Account", "a.name", "Branch", "b.name"), "j.id AS ref, j.entry_no AS number, NULL AS patient, NULL AS patient_no, NULL AS doctor, a.name AS department, j.memo AS detail, x.debit - x.credit AS amount"),
            new Measure("surplus", "MONEY", "Surplus", "Income less costs in the accounts. It includes bills not paid yet, and only the costs that have been entered", "MONEY", "UP", LEDGER + " AND a.type IN ('REVENUE','COGS','EXPENSE')", "COALESCE(SUM(x.credit - x.debit), 0)", "j.entry_date", "x.branch_id", null, null, null, null,
                    by("Account", "a.name", "Branch", "b.name"), "j.id AS ref, j.entry_no AS number, NULL AS patient, NULL AS patient_no, NULL AS doctor, a.name AS department, j.memo AS detail, x.credit - x.debit AS amount"),

            new Measure("tests", "CARE", "Laboratory results released", "Verified and released to the doctor, with those completed in the old system", "COUNT", "UP", RESULTS, "COUNT(*)", "x.day", "x.branch_id", "x.department_id", "x.clinician_id", "x.patient_id", "x.kind",
                    by("Test", "x.test_name", "Doctor", DOCTOR, "Department", DEPARTMENT, RECORDED, RECORDED_IN), "x.id AS ref, x.order_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, " + DEPARTMENT + " AS department, x.test_name AS detail, x.source AS imported_from, x.patient_id"),
            new Measure("turnaround", "CARE", "Laboratory turnaround", "Average hours from the request to the released result", "HOURS", "DOWN", "lab_items x JOIN clinical_orders o ON o.tenant_id = x.tenant_id AND o.id = x.order_id JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id LEFT JOIN encounters v ON v.tenant_id = x.tenant_id AND v.id = o.encounter_id"
                    + PEOPLE.formatted("COALESCE(v.department_id, o.department_id)", "o.clinician_id") + " WHERE x.tenant_id = :tenantId AND x.released_at IS NOT NULL", "ROUND(CAST(AVG(EXTRACT(EPOCH FROM x.released_at - o.ordered_at) / 3600) AS numeric), 1)", local("x.released_at"), "o.branch_id", "COALESCE(v.department_id, o.department_id)", "o.clinician_id", "x.patient_id", "v.kind",
                    by("Test", "x.test_name", "Priority", "o.priority"), "x.id AS ref, o.order_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, " + DEPARTMENT + " AS department, x.test_name AS detail"),
            new Measure("scans", "CARE", "Scans and X-rays done", "Imaging requests with a report", "COUNT", "UP", "clinical_orders x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id LEFT JOIN encounters v ON v.tenant_id = x.tenant_id AND v.id = x.encounter_id" + PEOPLE.formatted("COALESCE(v.department_id, x.department_id)", "x.clinician_id")
                    + " WHERE x.tenant_id = :tenantId AND x.kind = 'IMAGING' AND x.completed_at IS NOT NULL", "COUNT(*)", local("x.completed_at"), "x.branch_id", "COALESCE(v.department_id, x.department_id)", "x.clinician_id", "x.patient_id", "v.kind", by("Examination", "x.title", "Doctor", DOCTOR),
                    "x.id AS ref, x.order_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, " + DEPARTMENT + " AS department, x.title AS detail"),
            new Measure("operations", "CARE", "Operations", "Procedures started", "COUNT", null, "procedures x JOIN patients p ON p.tenant_id = x.tenant_id AND p.id = x.patient_id LEFT JOIN wards w ON w.tenant_id = x.tenant_id AND w.id = x.theatre_id" + PEOPLE.formatted("w.department_id", "x.surgeon_id")
                    + " WHERE x.tenant_id = :tenantId AND x.started_at IS NOT NULL AND x.status <> 'CANCELLED'", "COUNT(*)", local("x.started_at"), null, "w.department_id", "x.surgeon_id", "x.patient_id", null, by("Procedure", "x.name", "Surgeon", DOCTOR, "Theatre", "COALESCE(w.name, 'Not named')"),
                    "x.id AS ref, x.procedure_no AS number, p.full_name AS patient, p.patient_no, " + DOCTOR + " AS doctor, w.name AS department, x.name AS detail"),
            new Measure("dispensed", "CARE", "Patients given medicines", "Different patients served by the pharmacy", "COUNT", "UP", "dispensings x LEFT JOIN clinical_orders o ON o.tenant_id = x.tenant_id AND o.id = x.order_id LEFT JOIN encounters v ON v.tenant_id = x.tenant_id AND v.id = o.encounter_id" + PEOPLE.formatted("v.department_id", "o.clinician_id")
                    + " WHERE x.tenant_id = :tenantId AND x.kind = 'PATIENT'", "COUNT(DISTINCT x.patient_id)", "x.dispensed_on", "x.branch_id", "v.department_id", "o.clinician_id", "x.patient_id", "v.kind", by("Given by", "x.given_by_name", "Doctor", "COALESCE(e.full_name, x.prescriber, 'No doctor named')"),
                    "x.id AS ref, x.dispense_no AS number, x.patient_name AS patient, x.patient_no, COALESCE(e.full_name, x.prescriber) AS doctor, " + DEPARTMENT + " AS department, x.given_by_name AS detail, x.total_value AS amount"),

            new Measure("stockUsed", "STOCK", "Stock used", "Cost of what was given to patients and used by departments", "MONEY", null, STOCK_OUT + " AND x.movement_type IN ('PATIENT_USE','DEPARTMENT_USE','DISPENSE','DISPENSE_RETURN','DEPARTMENT_ISSUE')", "COALESCE(-SUM(x.value), 0)", "x.movement_date", "w.branch_id", "w.department_id", null, null, null,
                    by("Item", "i.name", "Store", "w.name", "Department", DEPARTMENT), "x.id AS ref, x.source_number AS number, NULL AS patient, NULL AS patient_no, NULL AS doctor, w.name AS department, i.name AS detail, -x.value AS amount"),
            new Measure("losses", "STOCK", "Stock missing or spoilt", "Shortages, damage, expiry, theft and wastage, at cost", "MONEY", "DOWN",
                    "(SELECT v.tenant_id, v.id, v.variance_no AS number, v.created_at, v.warehouse_id, v.product_id, -v.value AS loss, COALESCE(v.determination, 'NOT_EXPLAINED') AS cause FROM stock_variances v WHERE v.quantity < 0 AND COALESCE(v.determination, '') NOT IN ('COUNT_ERROR','RECORDING_ERROR','UNRECORDED_USE') UNION ALL SELECT l.tenant_id, l.id, a.adjustment_no, a.created_at, a.warehouse_id, l.product_id, l.value, CASE a.reason WHEN 'CORRECTION' THEN 'COUNTED_SHORT' ELSE a.reason END FROM stock_adjustment_lines l JOIN stock_adjustments a ON a.tenant_id = l.tenant_id AND a.id = l.adjustment_id WHERE l.quantity < 0 AND a.reason IN ('DAMAGE','EXPIRED','LOSS','THEFT','CORRECTION') AND NOT EXISTS (SELECT 1 FROM stock_variances v WHERE v.tenant_id = a.tenant_id AND v.adjustment_id = a.id) UNION ALL SELECT l.tenant_id, l.id, u.usage_no, u.created_at, u.warehouse_id, l.product_id, l.value, u.purpose FROM stock_usage_lines l JOIN stock_usages u ON u.tenant_id = l.tenant_id AND u.id = l.usage_id WHERE u.purpose IN ('WASTAGE','SPILLAGE','DAMAGED','EXPIRED')) x"
                    + " JOIN products i ON i.tenant_id = x.tenant_id AND i.id = x.product_id JOIN warehouses w ON w.tenant_id = x.tenant_id AND w.id = x.warehouse_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = w.department_id WHERE x.tenant_id = :tenantId", "COALESCE(SUM(ABS(x.loss)), 0)", local("x.created_at"), "w.branch_id", "w.department_id", null, null, null,
                    by("Cause", "x.cause", "Item", "i.name", "Store", "w.name"), "x.id AS ref, x.number, NULL AS patient, NULL AS patient_no, NULL AS doctor, w.name AS department, i.name || ', ' || lower(replace(x.cause, '_', ' ')) AS detail, ABS(x.loss) AS amount"),

            new Measure("late", "STAFF", "Late arrivals", "Shifts that started late", "COUNT", "DOWN", "attendance_records x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = e.department_id WHERE x.tenant_id = :tenantId AND x.minutes_late > 0", "COUNT(*)", "x.work_date", "e.branch_id", "e.department_id", "x.employee_id", null, null,
                    by("Person", "e.full_name", "Department", DEPARTMENT), "x.id AS ref, e.employee_no AS number, NULL AS patient, NULL AS patient_no, e.full_name AS doctor, " + DEPARTMENT + " AS department, x.minutes_late || ' minutes late' AS detail"),
            new Measure("hours", "STAFF", "Hours worked", "Clocked in and out", "HOURS", null, "attendance_records x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id LEFT JOIN departments d ON d.tenant_id = x.tenant_id AND d.id = e.department_id WHERE x.tenant_id = :tenantId AND x.clock_out_at IS NOT NULL", "COALESCE(ROUND(SUM(x.minutes_worked) / 60.0), 0)", "x.work_date", "e.branch_id", "e.department_id", "x.employee_id", null, null,
                    by("Department", DEPARTMENT, "Person", "e.full_name"), "x.id AS ref, e.employee_no AS number, NULL AS patient, NULL AS patient_no, e.full_name AS doctor, " + DEPARTMENT + " AS department, ROUND(x.minutes_worked / 60.0, 1) || ' hours' AS detail"));

    private final TenantDb db;
    private final Staff staff;
    private final OrgSettings settings;
    private final RestockService restocks;

    private Filter check(Filter f) {
        LocalDate to = f.to() == null ? staff.today() : f.to(), from = f.from() == null ? to.withDayOfMonth(1) : f.from();
        if (from.isAfter(to) || from.plusYears(5).isBefore(to)) throw ApiException.badRequest("DATES", "Choose a period of up to five years.");
        return new Filter(from, to, f.branchId(), f.departmentId(), f.doctorId(), f.patientId(), f.caseType() == null || f.caseType().isBlank() ? null : f.caseType());
    }

    private Map<String, Object> params(Filter f, LocalDate from, LocalDate to) {
        return BranchScope.params(map("from", from, "to", to, "zone", staff.zone().getId(), "home", settings.defaultBranchId(), "branch", f.branchId(), "department", f.departmentId(), "doctor", f.doctorId(), "patient", f.patientId(), "case", f.caseType()));
    }

    private static String where(Measure m, Filter f) {
        StringBuilder s = new StringBuilder(" FROM ").append(m.from()).append(" AND ").append(m.on()).append(" BETWEEN :from AND :to");
        if (m.branch() != null) {
            s.append(BranchScope.clause(m.branch()));
            if (f.branchId() != null) s.append(" AND ").append(m.branch()).append(" = :branch");
        }
        if (f.departmentId() != null && m.department() != null) s.append(" AND ").append(m.department()).append(" = :department");
        if (f.doctorId() != null && m.doctor() != null) s.append(" AND ").append(m.doctor()).append(" = :doctor");
        if (f.patientId() != null && m.patient() != null) s.append(" AND ").append(m.patient()).append(" = :patient");
        if (f.caseType() != null && m.caseType() != null) s.append(" AND ").append(m.caseType()).append(" = :case");
        return s.toString();
    }

    /** Filters in use that this measure has no record of. */
    private static List<String> ignored(Measure m, Filter f) {
        List<String> l = new ArrayList<>();
        if (f.branchId() != null && m.branch() == null) l.add("branch");
        if (f.departmentId() != null && m.department() == null) l.add("department");
        if (f.doctorId() != null && m.doctor() == null) l.add("doctor");
        if (f.patientId() != null && m.patient() == null) l.add("patient");
        if (f.caseType() != null && m.caseType() == null) l.add("case");
        return l;
    }

    private static String step(Filter f) {
        long days = ChronoUnit.DAYS.between(f.from(), f.to()) + 1;
        return days <= 45 ? "day" : days <= 200 ? "week" : "month";
    }

    private List<Row> series(Measure m, Filter f) {
        String step = step(f);
        return db.list("SELECT CAST(date_trunc('" + step + "', CAST(" + m.on() + " AS timestamp)) AS date) AS at, " + m.value() + " AS value" + where(m, f) + " GROUP BY 1 ORDER BY 1", params(f, f.from(), f.to()));
    }

    /** The period straight before, of the same length; whole months are compared with whole months. */
    private static LocalDate[] before(Filter f) {
        boolean months = f.from().getDayOfMonth() == 1 && f.to().equals(f.to().withDayOfMonth(f.to().lengthOfMonth()));
        if (months) {
            long n = ChronoUnit.MONTHS.between(f.from(), f.to().plusDays(1));
            return new LocalDate[] {f.from().minusMonths(n), f.from().minusDays(1)};
        }
        long n = ChronoUnit.DAYS.between(f.from(), f.to()) + 1;
        return new LocalDate[] {f.from().minusDays(n), f.from().minusDays(1)};
    }

    private Map<String, Object> card(Measure m, Filter f, LocalDate[] before) {
        BigDecimal now = one(m, f, f.from(), f.to()), then = one(m, f, before[0], before[1]);
        Object change = now == null || then == null || then.signum() == 0 ? null : now.subtract(then).multiply(BigDecimal.valueOf(100)).divide(then.abs(), 1, RoundingMode.HALF_UP);
        // The part that came from another system, and the part of what was billed that nobody has paid, so that neither is mistaken for more.
        String origin = m.by().get(RECORDED);
        BigDecimal brought = origin == null ? null : value(m, f, m.value(), " AND " + origin + " <> '" + HERE + "'"), unpaid = m.key().equals("billed") ? value(m, f, "COALESCE(ROUND(SUM(l.amount * (x.total - x.paid) / NULLIF(x.subtotal, 0)), 2), 0)", "") : null;
        return map("imported", brought, "unpaid", unpaid, "key", m.key(), "group", m.group(), "label", m.label(), "about", m.about(), "unit", m.unit(), "good", m.good(), "value", now, "before", then, "change", change, "ignores", ignored(m, f));
    }

    private BigDecimal value(Measure m, Filter f, String what, String more) {
        return db.one("SELECT " + what + " AS value" + where(m, f) + more, params(f, f.from(), f.to())).map(r -> r.dec("value")).orElse(null);
    }

    private BigDecimal one(Measure m, Filter f, LocalDate from, LocalDate to) {
        Row r = db.one("SELECT " + m.value() + " AS value" + where(m, f), params(f, from, to)).orElse(null);
        return r == null || r.get("value") == null ? null : r.dec("value");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(Filter raw) {
        Filter f = check(raw);
        LocalDate[] before = before(f);
        List<Map<String, Object>> cards = new ArrayList<>();
        for (Measure m : MEASURES) cards.add(card(m, f, before).entrySet().stream().collect(LinkedHashMap::new, (a, e) -> a.put(e.getKey(), e.getValue()), Map::putAll));
        for (Map<String, Object> c : cards) c.put("series", series(measure((String) c.get("key")), f));
        return map("from", f.from(), "to", f.to(), "beforeFrom", before[0], "beforeTo", before[1], "step", step(f), "cards", cards, "now", now(f));
    }

    private static Measure measure(String key) {
        return MEASURES.stream().filter(m -> m.key().equals(key)).findFirst().orElseThrow(() -> ApiException.notFound("Measure"));
    }

    /** What stands open at this moment, whatever the period chosen. */
    private Map<String, Object> now(Filter f) {
        LocalDate today = staff.today();
        Map<String, Object> p = params(f, today, today);
        p.put("now", Clock.now());
        p.put("soon", today.plusDays(90));
        String b = f.branchId() == null ? "" : " AND x.branch_id = :branch", mine = BranchScope.clause("x.branch_id") + b;
        // A ward is where its store is; one without a store is at the main branch.
        String ward = " FROM beds b JOIN wards w ON w.tenant_id = b.tenant_id AND w.id = b.ward_id LEFT JOIN warehouses s ON s.tenant_id = w.tenant_id AND s.id = w.warehouse_id WHERE b.tenant_id = :tenantId AND w.status = 'ACTIVE' AND w.kind <> 'THEATRE'" + mine.replace("x.branch_id", "COALESCE(s.branch_id, CAST(:home AS bigint))");
        return map(
                "waiting", db.count("SELECT COUNT(*) FROM encounters x WHERE x.tenant_id = :tenantId AND x.status NOT IN ('COMPLETED','CANCELLED','SCHEDULED')" + mine, p),
                "onWard", db.count("SELECT COUNT(*) FROM admissions x WHERE x.tenant_id = :tenantId AND x.status = 'ADMITTED'" + mine, p),
                "beds", db.count("SELECT COUNT(*)" + ward + " AND b.status = 'ACTIVE'", p),
                "bedsTaken", db.count("SELECT COUNT(*)" + ward + " AND EXISTS (SELECT 1 FROM admissions a WHERE a.tenant_id = b.tenant_id AND a.bed_id = b.id AND a.status = 'ADMITTED')", p),
                "owed", db.decimal("SELECT COALESCE(SUM(x.total - x.paid), 0) FROM patient_bills x WHERE x.tenant_id = :tenantId AND x.status IN ('OPEN','PART_PAID')" + mine, p),
                "owedImported", db.decimal("SELECT COALESCE(SUM(x.total - x.paid), 0) FROM patient_bills x WHERE x.tenant_id = :tenantId AND x.status IN ('OPEN','PART_PAID') AND x.imported_from IS NOT NULL" + mine, p),
                "owedByHmos", db.decimal("SELECT COALESCE(SUM(x.total - x.paid), 0) FROM patient_bills x WHERE x.tenant_id = :tenantId AND x.status IN ('OPEN','PART_PAID') AND x.payer <> 'PATIENT'" + mine, p),
                "claimsOverdue", db.count("SELECT COUNT(*) FROM hmo_claims x WHERE x.tenant_id = :tenantId AND x.status = 'SENT' AND x.due_on < :from", p),
                "toRestock", restocks.needed(null, f.branchId()).size(),
                "expired", db.count("SELECT COUNT(*) FROM (SELECT m.product_id, m.warehouse_id, m.batch_no FROM stock_movements m JOIN warehouses x ON x.tenant_id = m.tenant_id AND x.id = m.warehouse_id JOIN product_batches t ON t.tenant_id = m.tenant_id AND t.product_id = m.product_id AND t.batch_no = m.batch_no"
                        + " WHERE m.tenant_id = :tenantId AND t.expiry_date < :from" + mine + " GROUP BY m.product_id, m.warehouse_id, m.batch_no HAVING SUM(m.quantity) > 0) z", p),
                "approvals", db.count("SELECT COUNT(*) FROM approval_requests x WHERE x.tenant_id = :tenantId AND x.status = 'PENDING'" + b, p),
                "tasksLate", db.count("SELECT COUNT(*) FROM staff_tasks x WHERE x.tenant_id = :tenantId AND x.status IN ('TO_DO','DOING') AND x.due_on < :from", p),
                "serviceDue", db.count("SELECT COUNT(*) FROM assets x WHERE x.tenant_id = :tenantId AND x.status NOT IN ('DISPOSED','LOST') AND x.next_service_on <= :from" + mine, p),
                "testsWaiting", db.count("SELECT COUNT(*) FROM lab_items i JOIN clinical_orders x ON x.tenant_id = i.tenant_id AND x.id = i.order_id WHERE i.tenant_id = :tenantId AND i.status NOT IN ('RELEASED','CANCELLED')" + mine, p));
    }

    /** One measure in full: over time beside the period before, split every way it is recorded, and the records themselves. */
    @Transactional(readOnly = true)
    public Map<String, Object> detail(String key, Filter raw, String by, String only, int page, int size) {
        Measure m = measure(key);
        Filter f = check(raw);
        LocalDate[] before = before(f);
        Map<String, Object> p = params(f, f.from(), f.to()), out = new LinkedHashMap<>(card(m, f, before));
        out.put("from", f.from());
        out.put("to", f.to());
        out.put("beforeFrom", before[0]);
        out.put("beforeTo", before[1]);
        out.put("step", step(f));
        out.put("series", series(m, f));
        out.put("seriesBefore", series(m, new Filter(before[0], before[1], f.branchId(), f.departmentId(), f.doctorId(), f.patientId(), f.caseType())));
        List<Map<String, Object>> splits = new ArrayList<>();
        m.by().forEach((name, sql) -> splits.add(map("name", name, "rows", db.list("SELECT " + sql + " AS name, " + m.value() + " AS value, COUNT(*) AS records" + where(m, f) + " GROUP BY 1 ORDER BY 2 DESC NULLS LAST, 1 LIMIT 15", p))));
        out.put("splits", splits);
        String narrow = "";
        if (by != null && only != null) {
            String sql = m.by().get(by);
            if (sql == null) throw ApiException.badRequest("SPLIT", "That split is not available.");
            narrow = " AND " + sql + " = :only";
            p.put("only", only);
        }
        int n = Math.clamp(size, 1, 200);
        p.put("limit", n);
        p.put("offset", Math.clamp(page, 0, 100_000) * (long) n);
        out.put("total", db.count("SELECT COUNT(*)" + where(m, f) + narrow, p));
        out.put("rows", db.list("SELECT " + m.on() + " AS at, " + m.columns() + where(m, f) + narrow + " ORDER BY 1 DESC, 2 DESC LIMIT :limit OFFSET :offset", p));
        return out;
    }

    /** The lists behind the filters. */
    @Transactional(readOnly = true)
    public Map<String, Object> options() {
        return map("branches", db.list("SELECT x.id, x.name FROM branches x WHERE x.tenant_id = :tenantId" + BranchScope.clause("x.id") + " ORDER BY x.name", BranchScope.params(map())),
                "departments", db.list("SELECT id, name FROM departments WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name"),
                "doctors", db.list("SELECT e.id, e.full_name AS name FROM employees e WHERE e.tenant_id = :tenantId AND (EXISTS (SELECT 1 FROM encounters x WHERE x.tenant_id = e.tenant_id AND x.clinician_id = e.id) OR EXISTS (SELECT 1 FROM doctor_profiles x WHERE x.tenant_id = e.tenant_id AND x.employee_id = e.id)) ORDER BY e.full_name"),
                "cases", List.of("OUTPATIENT", "EMERGENCY", "INPATIENT_REVIEW", "SPECIALIST", "FOLLOW_UP", "PROCEDURE", "TELECONSULTATION"));
    }
}
