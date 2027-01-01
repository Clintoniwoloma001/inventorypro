package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.money.PatientBillingService;
import com.inventrypro.hospital.PatientService;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.hospital.accountability.AccountabilityService;
import com.inventrypro.hospital.booking.BookingService;
import com.inventrypro.hospital.booking.ScheduleService;
import com.inventrypro.hospital.clinical.ChartService;
import com.inventrypro.hospital.clinical.ChartService.DiagnosisForm;
import com.inventrypro.hospital.clinical.ChartService.Reading;
import com.inventrypro.hospital.clinical.HandoverService;
import com.inventrypro.hospital.clinical.LabService;
import com.inventrypro.hospital.clinical.MedicationService;
import com.inventrypro.hospital.clinical.MedicationService.LineForm;
import com.inventrypro.hospital.clinical.OrderService;
import com.inventrypro.hospital.clinical.UsageService;
import com.inventrypro.hospital.clinical.UsageService.UseLine;
import com.inventrypro.hospital.clinical.VisitService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The clinical side of the demo hospital: a week in which invented patients are seen, tested, admitted, operated on and sent
 * home, and every department counts its stock. Each step is done by the right person through the service staff use, at the time
 * it would have happened, so balances, charts and reports are the product's own and never typed in. It adds to the demo
 * hospital and removes nothing. What it records is a story, not medical advice.
 */
@Service
@RequiredArgsConstructor
class DemoClinic {
    private static final String DOMAIN = "@demo-hospital.example";
    private static final ZoneId ZONE = ZoneId.of("Africa/Lagos");

    private final TenantDb db;
    private final ActingFor acting;
    private final TransactionTemplate tx;
    private final StaffService staff;
    private final StoreService stores;
    private final PatientService patients;
    private final VisitService visits;
    private final ChartService chart;
    private final MedicationService medicines;
    private final LabService lab;
    private final OrderService orders;
    private final UsageService usage;
    private final HandoverService handovers;
    private final ScheduleService schedules;
    private final BookingService bookings;
    private final AccountabilityService accountability;
    private final PatientBillingService bills;

    boolean exists() {
        return db.count("SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId AND email = :e", map("e", "doctor" + DOMAIN)) > 0;
    }

    /** All of it or none of it. */
    void fill(long tenant, String password) {
        TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> new Story(tenant, password).run()));
    }

    private static BigDecimal n(Number v) {
        return new BigDecimal(v.toString());
    }

    private final class Story {
        final long tenant;
        final String password;
        final LocalDate today = LocalDate.now(ZONE);
        final Map<String, AuthPrincipal> people = new HashMap<>();
        final Map<String, Long> user = new HashMap<>(), employee = new HashMap<>(), department = new HashMap<>(), role = new HashMap<>(), item = new HashMap<>(), store = new HashMap<>(), ward = new HashMap<>(), patient = new HashMap<>(), test = new HashMap<>(), doctor = new HashMap<>(), type = new HashMap<>();
        long branch;
        long main;
        List<String> checks;

        Story(long tenant, String password) {
            this.tenant = tenant;
            this.password = password;
        }

        // ---------------------------------------------------------------- who and when

        <T> T as(String who, Supplier<T> work) {
            AuthPrincipal p = people.get(who);
            if (p == null) throw new IllegalStateException("Nobody called " + who);
            return acting.user(p, work);
        }

        void does(String who, Runnable work) {
            as(who, () -> {
                work.run();
                return null;
            });
        }

        void at(int daysAgo, String time, Runnable work) {
            Clock.earlier(today.minusDays(daysAgo).atTime(LocalTime.parse(time)).atZone(ZONE).toInstant(), work);
        }

        void ago(int minutes, Runnable work) {
            Clock.earlier(Instant.now().minus(minutes, ChronoUnit.MINUTES), work);
        }

        void run() {
            db.list("SELECT id, code FROM roles WHERE tenant_id = :tenantId").forEach(r -> role.put(r.str("code"), r.lng("id")));
            db.list("SELECT id, code FROM departments WHERE tenant_id = :tenantId").forEach(r -> department.put(r.str("code"), r.lng("id")));
            Row owner = db.require("Owner", "SELECT id, default_branch_id FROM users WHERE tenant_id = :tenantId AND is_owner ORDER BY id LIMIT 1", map());
            people.put("owner", acting.principal(tenant, owner.lng("id")));
            Row w = db.require("Main store", "SELECT id, branch_id FROM warehouses WHERE tenant_id = :tenantId AND is_default ORDER BY id LIMIT 1", map());
            main = w.lng("id");
            branch = w.lng("branchId");
            does("owner", this::staff);
            db.list("SELECT u.id AS user_id, e.id, split_part(u.email, '@', 1) AS who FROM users u JOIN employees e ON e.tenant_id = u.tenant_id AND e.user_id = u.id WHERE u.tenant_id = :tenantId AND u.email LIKE :d AND NOT u.is_owner AND u.status = 'ACTIVE' AND e.status = 'ACTIVE'", map("d", "%" + DOMAIN)).forEach(r -> {
                employee.put(r.str("who"), r.lng("id"));
                user.put(r.str("who"), r.lng("userId"));
                people.put(r.str("who"), acting.principal(tenant, r.lng("userId")));
            });
            for (String needed : List.of("store", "pharmacy", "nursing", "lab", "emergency", "admin")) if (!people.containsKey(needed)) throw ApiException.rule("DEMO_CHANGED", "The demo hospital's own accounts have been changed. Reset the demo instead.");
            does("owner", this::places);
            attendance(today.minusDays(7), today.minusDays(1));
            does("owner", this::clinics);
            checks = List.of(db.require("Hospital settings", "SELECT administration_checks FROM hospital_profiles WHERE tenant_id = :tenantId", map()).str("administrationChecks").split(","));
            db.list("SELECT id, code FROM lab_tests WHERE tenant_id = :tenantId").forEach(r -> test.put(r.str("code"), r.lng("id")));
            at(7, "07:30", () -> does("store", this::supplies));
            at(7, "08:30", () -> does("frontdesk", this::register));
            at(7, "09:00", this::usual);
            week();
            appointments();
            attendance(today, today);
            now();
            money();
        }

        // ---------------------------------------------------------------- people and places

        void person(String key, String name, String job, String dep, String roleCode) {
            var form = new StaffService.EmployeeForm(name, null, job, department.get(dep), null, branch, null, "FULL_TIME", today.minusDays(400L + 23L * employee.size()), "+234 800 000 " + (4000 + employee.size()), key + DOMAIN, null, null, null, null, null, null, null);
            employee.put(key, staff.create(form, new StaffService.AccountForm(Set.of(role.get(roleCode)), password)));
        }

        void staff() {
            for (String[] d : new String[][] {{"OPD", "Outpatient Clinic"}, {"IMAG", "Imaging"}}) department.computeIfAbsent(d[0], k -> staff.saveDepartment(null, new StaffService.DepartmentForm(k, d[1], null, "ACTIVE")));
            person("doctor", "Dr Kunle Demo-Adeyemi", "Consultant Physician", "OPD", "DOCTOR");
            person("paediatrician", "Dr Amina Demo-Bala", "Consultant Paediatrician", "OPD", "DOCTOR");
            person("surgeon", "Dr Victor Demo-Eke", "Consultant Surgeon", "SURG", "DOCTOR");
            person("frontdesk", "Precious Demo-Uko", "Front Desk Officer", "ADMIN", "FRONT_DESK");
            person("wardnurse", "Comfort Demo-Bassey", "Ward Nurse", "NURSING", "NURSE");
            person("nightnurse", "Patience Demo-Amadi", "Night Nurse", "NURSING", "NURSE");
            person("theatrenurse", "Stella Demo-Okafor", "Theatre Nurse", "SURG", "NURSE");
            person("ernurse", "Gloria Demo-Nnamdi", "Emergency Nurse", "EMERG", "NURSE");
            person("dispenser", "Tobi Demo-Salako", "Pharmacist", "PHARM", "PHARMACIST");
            person("scientist", "Esther Demo-Akpan", "Laboratory Scientist", "LAB", "LAB_SCIENTIST");
            person("labsupervisor", "Bashir Demo-Kano", "Laboratory Supervisor", "LAB", "LAB_SUPERVISOR");
            person("imaging", "Dele Demo-Ogun", "Radiographer", "IMAG", "IMAGING_OFFICER");
            db.update("UPDATE users SET must_change_password = FALSE WHERE tenant_id = :tenantId AND id IN (SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id IN (:ids))", map("ids", List.copyOf(employee.values())));
            // The chief pharmacist answers for the pharmacy's reports as its head.
            db.update("INSERT INTO user_roles (tenant_id, user_id, role_id) SELECT tenant_id, id, :r FROM users WHERE tenant_id = :tenantId AND email = :e ON CONFLICT DO NOTHING", map("r", role.get("DEPARTMENT_HEAD"), "e", "pharmacy" + DOMAIN));
        }

        void places() {
            for (String[] s : new String[][] {{"pharmacy", "Pharmacy store", "PHARM"}, {"medical", "Medical Ward store", "NURSING"}, {"surgical", "Surgical Ward store", "NURSING"}, {"emergency", "Emergency store", "EMERG"}, {"theatre", "Theatre store", "SURG"}, {"lab", "Laboratory store", "LAB"}})
                store.put(s[0], stores.saveStore(null, new StoreService.StoreForm(s[1], department.get(s[2]), branch, "ACTIVE")));
            ward.put("medical", visits.ward(null, new VisitService.WardForm("Medical Ward", "WARD", department.get("NURSING"), store.get("medical"), "ACTIVE", List.of("M1", "M2", "M3", "M4", "M5", "M6"))));
            ward.put("surgical", visits.ward(null, new VisitService.WardForm("Surgical Ward", "WARD", department.get("NURSING"), store.get("surgical"), "ACTIVE", List.of("S1", "S2", "S3", "S4"))));
            ward.put("emergency", visits.ward(null, new VisitService.WardForm("Emergency Unit", "EMERGENCY", department.get("EMERG"), store.get("emergency"), "ACTIVE", List.of("E1", "E2", "E3"))));
            ward.put("theatre", visits.ward(null, new VisitService.WardForm("Main Theatre", "THEATRE", department.get("SURG"), store.get("theatre"), "ACTIVE", List.of())));
            LocalDate since = today.minusDays(8);
            visits.assign(ward.get("medical"), employee.get("wardnurse"), since, null);
            visits.assign(ward.get("surgical"), employee.get("wardnurse"), since, null);
            visits.assign(ward.get("surgical"), employee.get("nightnurse"), since, null);
            visits.assign(ward.get("medical"), employee.get("nightnurse"), since, null);
            visits.assign(ward.get("emergency"), employee.get("ernurse"), since, null);
            visits.assign(ward.get("theatre"), employee.get("theatrenurse"), since, null);
            owes("pharmacy", department.get("PHARM"), "Pharmacist", null);
            owes("medical", null, null, "wardnurse");
            owes("surgical", null, null, "nightnurse");
            owes("theatre", null, null, "theatrenurse");
            owes("emergency", null, null, "ernurse");
            owes("lab", null, null, "scientist");
        }

        void owes(String s, Long dep, String job, String who) {
            accountability.rule(null, new AccountabilityService.RuleForm(store.get(s), dep, null, job, null, who == null ? null : employee.get(who), "ACTIVE"));
        }

        /** Shifts and clock-ins of the clinical staff: finished for past days, still open today. */
        void attendance(LocalDate from, LocalDate to) {
            List<Long> ids = List.of("doctor", "paediatrician", "surgeon", "frontdesk", "wardnurse", "nightnurse", "theatrenurse", "ernurse", "dispenser", "scientist", "labsupervisor", "imaging").stream().map(employee::get).toList();
            Map<String, Object> p = map("from", from, "to", to, "today", today, "now", Clock.now(), "ids", ids, "loc", db.one("SELECT id FROM attendance_locations WHERE tenant_id = :tenantId ORDER BY id LIMIT 1", map()).map(r -> r.lng("id")).orElse(null));
            db.update("""
                    INSERT INTO shift_assignments (tenant_id, employee_id, shift_id, department_id, work_date, starts_at, ends_at, created_at, updated_at)
                    SELECT e.tenant_id, e.id, s.id, e.department_id, CAST(d AS date), (CAST(d AS date) + s.start_time) AT TIME ZONE 'Africa/Lagos' AT TIME ZONE 'UTC', (CAST(d AS date) + s.end_time) AT TIME ZONE 'Africa/Lagos' AT TIME ZONE 'UTC', :now, :now
                      FROM employees e JOIN shifts s ON s.tenant_id = e.tenant_id AND s.id = (SELECT MIN(x.id) FROM shifts x WHERE x.tenant_id = e.tenant_id AND x.kind = 'MORNING') CROSS JOIN generate_series(CAST(:from AS date), CAST(:to AS date), INTERVAL '1 day') d
                     WHERE e.tenant_id = :tenantId AND e.id IN (:ids)""", p);
            db.update("""
                    INSERT INTO attendance_records (tenant_id, employee_id, assignment_id, work_date, clock_in_at, clock_in_location_id, clock_out_at, clock_out_location_id, minutes_late, minutes_early, minutes_worked, status, created_at, updated_at)
                    SELECT a.tenant_id, a.employee_id, a.id, a.work_date, a.came, CAST(:loc AS bigint), CASE WHEN a.work_date < :today THEN a.went END, CASE WHEN a.work_date < :today THEN CAST(:loc AS bigint) END, 0, 0, CASE WHEN a.work_date < :today THEN CAST(EXTRACT(epoch FROM a.went - a.came) / 60 AS int) END,
                           CASE WHEN a.work_date < :today THEN 'COMPLETE' ELSE 'OPEN' END, a.came, :now
                      FROM (SELECT s.*, LEAST(s.starts_at - INTERVAL '9 minutes', CAST(:now AS timestamp) - INTERVAL '2 minutes') AS came, s.ends_at + INTERVAL '6 minutes' AS went FROM shift_assignments s WHERE s.tenant_id = :tenantId AND s.employee_id IN (:ids) AND s.work_date BETWEEN :from AND :to) a""", p);
        }

        void clinics() {
            db.list("SELECT id, name FROM specialties WHERE tenant_id = :tenantId").forEach(r -> type.put("s:" + r.str("name"), r.lng("id")));
            db.list("SELECT id, name FROM appointment_types WHERE tenant_id = :tenantId").forEach(r -> type.put(r.str("name"), r.lng("id")));
            schedule("doctor", "General Medicine", "Consultant Physician", 20, 14, 1, 2, 3, 4, 5, 6, 7);
            schedule("paediatrician", "Paediatrics", "Consultant Paediatrician", 30, 10, 1, 2, 3, 4, 5, 6, 7);
            schedule("surgeon", "Surgery", "Consultant Surgeon", 30, 8, 1, 3, 5);
            bookings.link(null, new BookingService.LinkForm("Hospital website", null, null, "Book a visit to Harmony Specialist Hospital", "This is a demo. Please use made-up names and numbers.", null, "ACTIVE"));
            bookings.link(null, new BookingService.LinkForm("Children's clinic", type.get("s:Paediatrics"), null, "Book a visit to the children's clinic", "This is a demo. Please use made-up names and numbers.", null, "ACTIVE"));
        }

        void schedule(String who, String specialty, String title, int minutes, int limit, int... days) {
            List<ScheduleService.SessionForm> week = new ArrayList<>();
            for (int d : days) week.add(new ScheduleService.SessionForm(d, LocalTime.of(9, 0), LocalTime.of(16, 0), LocalTime.of(13, 0), LocalTime.of(14, 0), null));
            String name = db.require("Doctor", "SELECT full_name FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", employee.get(who))).str("fullName");
            doctor.put(who, schedules.save(null, new ScheduleService.DoctorForm(employee.get(who), type.get("s:" + specialty), name, title, null, true, minutes, limit, false, week)));
        }

        // ---------------------------------------------------------------- stock

        /** Fresh stock for the clinical week, received in the main store and sent on to each department. */
        void supplies() {
            stock("Paracetamol 500mg", "PHARMACEUTICALS", "TAB", 15, 1600, true, 500);
            stock("Amoxicillin 500mg", "PHARMACEUTICALS", "CAP", 60, 700, true, 400);
            stock("Metformin 500mg", "PHARMACEUTICALS", "TAB", 35, 900, true, 420);
            stock("Amlodipine 5mg", "PHARMACEUTICALS", "TAB", 40, 600, true, 365);
            stock("Artemether/Lumefantrine 20/120mg", "PHARMACEUTICALS", "TAB", 110, 400, true, 300);
            stock("Ceftriaxone 1g injection", "PHARMACEUTICALS", "VIAL", 900, 120, true, 300);
            stock("Omeprazole 20mg", "PHARMACEUTICALS", "CAP", 45, 400, true, 350);
            stock("Ibuprofen 400mg", "PHARMACEUTICALS", "TAB", 25, 500, true, 45);
            stock("Normal saline 500ml", "PHARMACEUTICALS", "BAG", 650, 90, true, 500);
            stock("Malaria RDT kit", "LAB_REAGENTS", "TEST", 450, 90, true, 200);
            stock("Blood sample tube", "LAB_REAGENTS", "TUBE", 70, 150, false, 0);
            stock("Gauze swab", "MEDICAL_CONSUMABLES", "PACK", 180, 600, false, 0);
            stock("IV cannula 20G", "MEDICAL_CONSUMABLES", "PACK", 350, 120, false, 0);
            stock("Cotton wool roll", "MEDICAL_CONSUMABLES", "PACK", 900, 60, false, 0);
            stock("Adhesive plaster", "MEDICAL_CONSUMABLES", "PACK", 400, 60, false, 0);
            stock("Examination gloves", "PPE", "PAIR", 60, 1000, false, 0);
            stock("Sterile surgical gloves", "SURGICAL", "PAIR", 450, 100, false, 0);
            stock("Surgical blade", "SURGICAL", "PACK", 250, 50, false, 0);
            stock("Suture kit", "SURGICAL", "PACK", 7500, 20, false, 0);
            send("pharmacy", "Paracetamol 500mg", 1400, "Amoxicillin 500mg", 650, "Metformin 500mg", 850, "Amlodipine 5mg", 550, "Artemether/Lumefantrine 20/120mg", 380, "Ceftriaxone 1g injection", 100, "Omeprazole 20mg", 380, "Ibuprofen 400mg", 450, "Normal saline 500ml", 60);
            send("medical", "Gauze swab", 120, "Examination gloves", 250, "IV cannula 20G", 30, "Cotton wool roll", 15, "Adhesive plaster", 20, "Paracetamol 500mg", 60);
            send("surgical", "Gauze swab", 120, "Examination gloves", 200, "IV cannula 20G", 25, "Adhesive plaster", 15, "Cotton wool roll", 10);
            send("emergency", "Gauze swab", 80, "Examination gloves", 150, "IV cannula 20G", 25, "Normal saline 500ml", 15);
            send("theatre", "Gauze swab", 180, "Sterile surgical gloves", 80, "Surgical blade", 40, "Suture kit", 15, "IV cannula 20G", 15);
            send("lab", "Malaria RDT kit", 80, "Blood sample tube", 130, "Examination gloves", 150, "Cotton wool roll", 10);
        }

        void stock(String name, String supply, String unit, long cost, int quantity, boolean batch, int expiresIn) {
            Row p = db.one("SELECT id, track_batch FROM products WHERE tenant_id = :tenantId AND lower(name) = lower(:n) AND status = 'ACTIVE' ORDER BY id LIMIT 1", map("n", name)).orElse(null);
            if (p == null) {
                long cat = db.require("Category", "SELECT id FROM product_categories WHERE tenant_id = :tenantId AND supply_type = :c ORDER BY id LIMIT 1", map("c", supply)).lng("id"), un = db.require("Unit", "SELECT id FROM units WHERE tenant_id = :tenantId AND code = :c", map("c", unit)).lng("id");
                p = stores.saveItem(null, new StoreService.ItemForm(null, null, name, null, cat, null, un, n(cost), n(quantity / 5), n(quantity), null, batch));
            }
            item.put(name, p.lng("id"));
            boolean b = p.bool("trackBatch");
            stores.opening(new StoreService.OpeningForm(main, List.of(new StoreService.Line(p.lng("id"), n(quantity), n(cost), b ? batch(name) : null, b ? today.plusDays(Math.max(expiresIn, 30)) : null)), "Stock for the clinical demo"));
        }

        String batch(String name) {
            return "CL" + (2000 + Math.abs(name.hashCode() % 7000));
        }

        void send(String to, Object... what) {
            List<StoreService.Line> lines = new ArrayList<>();
            for (int i = 0; i < what.length; i += 2) {
                long id = item.get((String) what[i]);
                boolean b = db.require("Item", "SELECT track_batch FROM products WHERE tenant_id = :tenantId AND id = :id", map("id", id)).bool("trackBatch");
                lines.add(new StoreService.Line(id, n((Integer) what[i + 1]), null, b ? batch((String) what[i]) : null, null));
            }
            stores.transfer(new StoreService.TransferForm(main, store.get(to), lines, "Weekly supply"));
        }

        /** What a test or operation normally takes, so that more or less than usual stands out. */
        void usual() {
            does("admin", () -> usage.profile(new UsageService.ProfileForm(test.get("MRDT"), null, List.of(new UsageService.ProfileLine(item.get("Malaria RDT kit"), n(1)), new UsageService.ProfileLine(item.get("Examination gloves"), n(1))))));
            does("admin", () -> usage.profile(new UsageService.ProfileForm(test.get("FBC"), null, List.of(new UsageService.ProfileLine(item.get("Blood sample tube"), n(1)), new UsageService.ProfileLine(item.get("Examination gloves"), n(1))))));
            does("admin", () -> usage.profile(new UsageService.ProfileForm(null, "Appendicectomy", List.of(new UsageService.ProfileLine(item.get("Gauze swab"), n(10)), new UsageService.ProfileLine(item.get("Sterile surgical gloves"), n(4)), new UsageService.ProfileLine(item.get("Surgical blade"), n(1)), new UsageService.ProfileLine(item.get("Suture kit"), n(1))))));
            String[][] details = {{"Paracetamol 500mg", "Paracetamol", "500 mg", "TABLET", "Analgesic"}, {"Amoxicillin 500mg", "Amoxicillin", "500 mg", "CAPSULE", "Penicillin antibiotic"}, {"Metformin 500mg", "Metformin", "500 mg", "TABLET", "Antidiabetic"}, {"Amlodipine 5mg", "Amlodipine", "5 mg", "TABLET", "Antihypertensive"},
                    {"Artemether/Lumefantrine 20/120mg", "Artemether and lumefantrine", "20/120 mg", "TABLET", "Antimalarial"}, {"Ceftriaxone 1g injection", "Ceftriaxone", "1 g", "INJECTION", "Cephalosporin antibiotic"}, {"Omeprazole 20mg", "Omeprazole", "20 mg", "CAPSULE", "Acid reducer"}, {"Ibuprofen 400mg", "Ibuprofen", "400 mg", "TABLET", "Anti-inflammatory"}};
            for (String[] d : details) does("pharmacy", () -> medicines.details(item.get(d[0]), new MedicationService.DetailsForm(d[1], null, d[1], d[2], d[3], "INJECTION".equals(d[3]) ? "Intravenous" : "Oral", null, null, null, d[4], "FORMULARY", null, null, null)));
        }

        // ---------------------------------------------------------------- patients

        void register() {
            String[][] all = {{"Ifeoma", "FEMALE", "1979-06-18", "O+"}, {"Jide", "MALE", "1994-02-11", "A+"}, {"Kemi", "FEMALE", "1986-10-05", "B+"}, {"Ladi", "MALE", "1958-08-23", "O-"}, {"Musa", "MALE", "1999-12-01", "O+"}, {"Nkechi", "FEMALE", "1992-03-27", null}, {"Obinna", "MALE", "1975-07-09", null},
                    {"Peace", "FEMALE", "2003-01-16", null}, {"Rasheed", "MALE", "1988-11-30", null}, {"Sade", "FEMALE", "1969-05-04", "AB+"}, {"Tamuno", "MALE", "1981-09-12", null}, {"Uju", "FEMALE", "1964-04-20", "A-"}, {"Yemi", "MALE", "1972-12-08", "O+"}, {"Zara", "FEMALE", "2022-08-14", null}};
            int i = 0;
            for (String[] p : all) {
                long id = patients.save(null, new PatientService.PatientForm(null, "Demo Patient " + p[0], p[1], LocalDate.parse(p[2]), "+234 800 000 " + (5100 + i++), "Sample address", "Demo Relative of " + p[0], "+234 800 000 " + (5200 + i), null, null, true,
                        null, "Lagos", "Nigeria", "Demo Relative of " + p[0], "+234 800 000 " + (5200 + i), "Family", "Family", p[3], null, null, "SMS")).lng("id");
                patient.put(p[0], id);
                chart.consent(id, new ChartService.ConsentForm("DATA_PROCESSING", true, "Demo Patient " + p[0], "Self", null));
            }
        }

        long arrive(String who, String arrival, String from, String triage, String complaint, String dep, String clinician, Long appointment, String sendTo) {
            return as("frontdesk", () -> visits.create(new VisitService.VisitForm(patient.get(who), null, arrival, from, from == null ? null : "For a specialist opinion", triage, complaint, department.get(dep), clinician == null ? null : employee.get(clinician), appointment, sendTo))).lng("id");
        }

        void vitals(String nurse, String who, Long visit, double temp, int sys, int dia, int pulse, int spo2, double weight) {
            does(nurse, () -> chart.vitals(new ChartService.VitalsForm(patient.get(who), visit, List.of(new Reading("TEMP", n(temp)), new Reading("SYSTOLIC", n(sys)), new Reading("DIASTOLIC", n(dia)), new Reading("PULSE", n(pulse)), new Reading("SPO2", n(spo2)), new Reading("WEIGHT", n(weight))), null, null)));
        }

        static final Map<String, String> TITLES = Map.ofEntries(Map.entry("I10", "Essential (primary) hypertension"), Map.entry("E11.9", "Type 2 diabetes mellitus without complications"), Map.entry("B50.9", "Plasmodium falciparum malaria, unspecified"), Map.entry("J18.9", "Pneumonia, unspecified"), Map.entry("K35.8", "Acute appendicitis, other and unspecified"),
                Map.entry("R50.9", "Fever, unspecified"), Map.entry("J06.9", "Acute upper respiratory infection, unspecified"), Map.entry("K29.7", "Gastritis, unspecified"), Map.entry("K40.9", "Unilateral or unspecified inguinal hernia, without obstruction or gangrene"), Map.entry("M54.5", "Low back pain"), Map.entry("J45.9", "Asthma, unspecified"));

        List<DiagnosisForm> dx(String... codes) {
            List<DiagnosisForm> out = new ArrayList<>();
            for (String c : codes) out.add(new DiagnosisForm("ICD10", c, TITLES.get(c), out.isEmpty() ? "PRIMARY" : "SECONDARY", "CONFIRMED", null, null));
            return out;
        }

        LineForm med(String name, double dose, String unit, double per, String route, String often, int days, Integer quantity, String how) {
            return new LineForm(item.get(name), null, null, n(dose), unit, n(per), route, often, null, null, days, quantity == null ? null : n(quantity), 0, null, how, null, null, null);
        }

        static Map<String, String> note(String complaint, String history, String findings, String assessment, String plan) {
            Map<String, String> m = new java.util.LinkedHashMap<>();
            m.put("complaint", complaint);
            m.put("history", history);
            m.put("examination", findings);
            m.put("assessment", assessment);
            m.put("plan", plan);
            return m;
        }

        Map<String, Object> finish(String who, long visit, Map<String, String> note, List<DiagnosisForm> dx, List<LineForm> meds, LabService.LabOrderForm tests, List<OrderService.OrderForm> orders, VisitService.AdmitForm admit, LocalDate back, boolean wait) {
            return as(who, () -> visits.finish(visit, new VisitService.FinishForm(note, null, dx, tests, orders, meds, store.get("pharmacy"), admit == null ? "ROUTINE" : "URGENT", admit == null ? "OUTPATIENT" : "ADMIT", admit, null, back == null ? null : "Review", back, wait)));
        }

        long bed(String w, String label) {
            return db.require("Bed", "SELECT id FROM beds WHERE tenant_id = :tenantId AND ward_id = :w AND label = :l", map("w", ward.get(w), "l", label)).lng("id");
        }

        static long ref(Map<String, Object> out, String key) {
            return ((DocRef) out.get(key)).id();
        }

        List<Row> lines(long order) {
            return db.list("SELECT id, quantity, medicine_name FROM medication_lines WHERE tenant_id = :tenantId AND order_id = :o ORDER BY id", map("o", order));
        }

        long dispense(long order, String nurse, Integer... quantities) {
            List<Row> l = lines(order);
            List<MedicationService.DispenseLine> out = new ArrayList<>();
            for (int i = 0; i < l.size(); i++) {
                BigDecimal q = i < quantities.length && quantities[i] != null ? n(quantities[i]) : l.get(i).dec("quantity");
                if (q.signum() > 0) out.add(new MedicationService.DispenseLine(l.get(i).lng("id"), q, null, null));
            }
            return as("dispenser", () -> medicines.dispense(order, new MedicationService.DispenseForm(store.get("pharmacy"), true, null, null, nurse == null ? null : employee.get(nurse), null, out))).id();
        }

        /** Gives every dose due about now to one patient, from what the pharmacy dispensed for them. */
        void round(String nurse, long admission) {
            Instant now = Clock.now();
            for (Row d : db.list("SELECT d.id, d.line_id FROM medication_doses d JOIN medication_lines l ON l.tenant_id = d.tenant_id AND l.id = d.line_id JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE d.tenant_id = :tenantId AND o.admission_id = :a AND d.status = 'DUE' AND d.due_at BETWEEN :f AND :t AND l.status IN ('DISPENSED','PARTIAL') ORDER BY d.due_at, d.id",
                    map("a", admission, "f", now.minus(3, ChronoUnit.HOURS), "t", now.plus(30, ChronoUnit.MINUTES)))) give(nurse, d, "GIVEN", null, null);
        }

        void give(String nurse, Row dose, String outcome, BigDecimal quantity, String reason) {
            does(nurse, () -> medicines.give(dose.lng("lineId"), new MedicationService.GiveForm(dose.lng("id"), outcome, null, quantity, null, null, null, List.of("GIVEN", "PARTIAL").contains(outcome) ? "WRISTBAND" : null, checks, null, reason, null, null, false, null)));
        }

        Row due(long admission, String drug) {
            Instant now = Clock.now();
            return db.require("Dose", "SELECT d.id, d.line_id FROM medication_doses d JOIN medication_lines l ON l.tenant_id = d.tenant_id AND l.id = d.line_id JOIN clinical_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id WHERE d.tenant_id = :tenantId AND o.admission_id = :a AND d.status = 'DUE' AND l.product_id = :p AND d.due_at BETWEEN :f AND :t ORDER BY d.due_at LIMIT 1",
                    map("a", admission, "p", item.get(drug), "f", now.minus(3, ChronoUnit.HOURS), "t", now.plus(30, ChronoUnit.MINUTES)));
        }

        void use(String who, String s, String purpose, String forWhom, Long procedure, String notes, Object... what) {
            List<UseLine> l = new ArrayList<>();
            for (int i = 0; i < what.length; i += 2) l.add(new UseLine(item.get((String) what[i]), n((Integer) what[i + 1]), null, null));
            does(who, () -> usage.use(new UsageService.UseForm(store.get(s), purpose, forWhom == null ? null : patient.get(forWhom), procedure, null, notes, l)));
        }

        LabService.LabOrderForm tests(String priority, String why, String... codes) {
            List<LabService.Pick> p = new ArrayList<>();
            for (String c : codes) p.add(new LabService.Pick(test.get(c), null));
            return new LabService.LabOrderForm(p, priority, why, null);
        }

        List<Long> items(long order) {
            return db.list("SELECT id FROM lab_items WHERE tenant_id = :tenantId AND order_id = :o ORDER BY id", map("o", order)).stream().map(r -> r.lng("id")).toList();
        }

        long collect(String who, List<Long> items) {
            return as(who, () -> lab.collect(items, "Blood")).lng("id");
        }

        void result(long id, Map<String, String> values, boolean abnormal, String comment, Object... used) {
            List<UseLine> l = new ArrayList<>();
            for (int i = 0; i < used.length; i += 2) l.add(new UseLine(item.get((String) used[i]), n((Integer) used[i + 1]), null, n(1)));
            does("scientist", () -> lab.enter(id, new LabService.ResultForm(values, abnormal, comment, null, null, store.get("lab"), l)));
        }

        // ---------------------------------------------------------------- the week

        private final Map<String, Long> stay = new HashMap<>();

        void week() {
            // Ordinary clinics, morning after morning.
            clinic(6, "09:10", "Uju", "Dizziness and tiredness", dx("I10", "E11.9"), List.of(med("Amlodipine 5mg", 5, "mg", 1, "Oral", "OD", 30, null, "In the morning"), med("Metformin 500mg", 500, "mg", 1, "Oral", "BD", 30, null, "With food")), 36.6, 168, 98, 84, 71, 30);
            clinic(6, "10:20", "Tamuno", "Burning stomach pain after meals", dx("K29.7"), List.of(med("Omeprazole 20mg", 20, "mg", 1, "Oral", "OD", 14, null, "Before breakfast")), 36.7, 124, 80, 76, 78, 14);
            at(5, "07:45", () -> control("RDT-L1"));
            clinic(5, "09:30", "Sade", "Low back pain for a week", dx("M54.5"), List.of(med("Ibuprofen 400mg", 400, "mg", 1, "Oral", "TDS", 5, null, "After food")), 36.5, 132, 84, 72, 82, 0);
            clinic(5, "10:40", "Zara", "Cough and running nose", dx("J06.9"), List.of(med("Paracetamol 500mg", 250, "mg", 0.5, "Oral", "TDS", 3, 5, "Crushed in water")), 37.6, 92, 58, 112, 14, 0);
            admitYemi();
            at(4, "07:45", () -> control("RDT-L1"));
            malaria(4, "09:15", "Obinna");
            clinic(4, "11:00", "Nkechi", "Sore throat", dx("J06.9"), List.of(med("Paracetamol 500mg", 1000, "mg", 2, "Oral", "TDS", 3, null, null)), 37.9, 118, 76, 88, 64, 0);
            at(4, "20:10", () -> round("nightnurse", stay.get("Yemi")));
            ward(3);
            malaria(3, "09:20", "Peace");
            admitIfeoma();
            at(3, "13:30", () -> does("frontdesk", () -> patients.get(patient.get("Ladi"))));
            at(3, "20:10", () -> {
                round("nightnurse", stay.get("Yemi"));
                round("nightnurse", stay.get("Ifeoma"));
            });
            at(3, "20:45", () -> day(3, Map.of()));
            ward(2);
            at(2, "08:10", () -> {
                round("wardnurse", stay.get("Ifeoma"));
                round("wardnurse", stay.get("Yemi"));
            });
            admitJide();
            dischargeYemi();
            at(2, "15:00", () -> {
                long id = as("wardnurse", () -> chart.escalate(new ChartService.EscalateForm(patient.get("Ifeoma"), "URGENT", "Breathing faster than this morning and oxygen level is 91 percent.")));
                does("doctor", () -> chart.answer(id, "Seen at the bedside. Oxygen started and position changed. Check again in one hour."));
            });
            at(2, "16:10", () -> vitals("wardnurse", "Ifeoma", null, 38.1, 112, 70, 102, 95, 69));
            at(2, "20:10", () -> {
                Row dose = due(stay.get("Ifeoma"), "Paracetamol 500mg");
                give("nightnurse", dose, "PARTIAL", n(1), "Patient felt sick after the first tablet");
                round("nightnurse", stay.get("Ifeoma"));
                round("nightnurse", stay.get("Jide"));
            });
            // Four packs of gauze went to the Surgical Ward that evening and nobody wrote it down.
            at(2, "20:45", () -> day(2, Map.of("medical/Gauze swab", -4)));
            investigateGauze();
            ward(1);
            at(1, "08:10", () -> {
                Row dose = due(stay.get("Ifeoma"), "Paracetamol 500mg");
                give("wardnurse", dose, "REFUSED", null, "Patient said the pain had gone");
                round("wardnurse", stay.get("Ifeoma"));
                round("wardnurse", stay.get("Jide"));
            });
            operateOnJide();
            admitLadi();
            admitKemi();
            clinic(1, "11:20", "Uju", "Tablets lost while travelling", dx("I10"), List.of(), 36.6, 150, 92, 80, 71, 30);
            earlyRefill();
            at(1, "20:10", () -> {
                for (String p : List.of("Ifeoma", "Jide", "Ladi")) round("nightnurse", stay.get(p));
            });
            at(1, "20:45", () -> day(1, Map.of("pharmacy/Amoxicillin 500mg", -5, "theatre/Sterile surgical gloves", -2, "lab/Malaria RDT kit", -1)));
            ask();
            at(1, "21:10", this::handover);
        }

        void control(String lot) {
            does("scientist", () -> lab.control(new LabService.ControlForm(test.get("MRDT"), lot, "Positive", "Positive", "Positive", true, null, store.get("lab"), List.of(new UseLine(item.get("Malaria RDT kit"), n(1), null, null)))));
        }

        void clinic(int day, String time, String who, String complaint, List<DiagnosisForm> dx, List<LineForm> meds, double temp, int sys, int dia, int pulse, double weight, int back) {
            String by = "Zara".equals(who) ? "paediatrician" : "doctor";
            LocalTime t = LocalTime.parse(time);
            at(day, time, () -> {
                long v = arrive(who, "WALK_IN", null, null, complaint, "OPD", by, null, "VITALS");
                vitals("wardnurse", who, v, temp, sys, dia, pulse, 98, weight);
                does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get(by), "GREEN"));
                stay.put("visit", v);
            });
            at(day, t.plusMinutes(25).toString(), () -> {
                long v = stay.get("visit");
                does(by, () -> visits.start(v));
                Map<String, Object> out = finish(by, v, note(complaint, "Gradual onset. No other complaint.", "Comfortable. Chest clear. Abdomen soft.", "As recorded in the diagnosis", "Medicines explained to the patient"), dx, meds, null, null, null, back == 0 ? null : today.minusDays(day).plusDays(back), false);
                if (!meds.isEmpty()) dispense(ref(out, "prescription"), null);
            });
        }

        /** Fever, a rapid test that takes two kits because one fails, a released result, and treatment. */
        void malaria(int day, String time, String who) {
            LocalTime t = LocalTime.parse(time);
            at(day, time, () -> {
                long v = arrive(who, "WALK_IN", null, null, "Fever and headache for three days", "OPD", "doctor", null, "VITALS");
                vitals("wardnurse", who, v, 38.7, 116, 74, 98, 98, 68);
                does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get("doctor"), "YELLOW"));
                does("doctor", () -> visits.start(v));
                Map<String, Object> out = finish("doctor", v, note("Fever and headache", "Three days, worse at night, with chills.", "Warm to touch. Neck soft.", "Fever, to be confirmed by test", "Malaria test and blood count now"), dx("R50.9"), null, tests("URGENT", "Fever for three days", "MRDT", "FBC"), null, null, null, true);
                stay.put("visit", v);
                stay.put("order", ref(out, "tests"));
            });
            at(day, t.plusMinutes(20).toString(), () -> {
                List<Long> i = items(stay.get("order"));
                long s = collect("wardnurse", i);
                does("scientist", () -> lab.receive(s, true, null));
                i.forEach(x -> does("scientist", () -> lab.start(x)));
                does("scientist", () -> lab.repeat(i.get(0), true, "Control line did not show", store.get("lab"), List.of(new UseLine(item.get("Malaria RDT kit"), n(1), null, null))));
                result(i.get(0), Map.of("result", "Positive"), true, null, "Malaria RDT kit", 1, "Examination gloves", 1);
                result(i.get(1), Map.of("pcv", "36", "hb", "12.0", "wbc", "9.4", "plt", "180"), false, null, "Blood sample tube", 1, "Examination gloves", 1);
            });
            at(day, t.plusMinutes(70).toString(), () -> {
                items(stay.get("order")).forEach(x -> does("labsupervisor", () -> lab.verify(x, null)));
                long v = stay.get("visit");
                does("doctor", () -> visits.start(v));
                Map<String, Object> out = finish("doctor", v, note("Results seen", "Malaria test positive.", "Stable.", "Malaria", "Treat and come back if not better in three days"), dx("B50.9"), List.of(med("Artemether/Lumefantrine 20/120mg", 80, "mg", 4, "Oral", "BD", 3, null, "With food"), med("Paracetamol 500mg", 1000, "mg", 2, "Oral", "TDS", 3, null, "For fever")), null, null, null, null, false);
                dispense(ref(out, "prescription"), null);
            });
        }

        void admitYemi() {
            at(5, "12:00", () -> {
                long v = arrive("Yemi", "WALK_IN", null, "ORANGE", "Cough, chest pain and weakness", "OPD", "doctor", null, "VITALS");
                vitals("wardnurse", "Yemi", v, 38.9, 108, 66, 110, 93, 74);
                does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get("doctor"), null));
                does("doctor", () -> visits.start(v));
                Map<String, Object> out = finish("doctor", v, note("Cough and chest pain", "Five days, with fever.", "Crackles at the right base.", "Chest infection", "Admit for injections"), dx("J18.9"), List.of(med("Ceftriaxone 1g injection", 1, "g", 1, "Intravenous", "BD", 5, null, null), med("Paracetamol 500mg", 1000, "mg", 2, "Oral", "BD", 5, null, null)), null, null, new VisitService.AdmitForm(ward.get("medical"), bed("medical", "M2"), "Chest infection"), null, false);
                stay.put("Yemi", ref(out, "admission"));
                stay.put("rxYemi", ref(out, "prescription"));
                dispense(ref(out, "prescription"), "wardnurse", 10, 20);
            });
            at(5, "20:10", () -> round("nightnurse", stay.get("Yemi")));
            at(4, "08:10", () -> round("wardnurse", stay.get("Yemi")));
            at(4, "08:30", () -> use("wardnurse", "medical", "PATIENT_CARE", "Yemi", null, "Drip line changed", "IV cannula 20G", 1, "Gauze swab", 2, "Examination gloves", 2));
        }

        /** The wards' ordinary use of an ordinary day, by purpose, so that gauze can be followed. */
        void ward(int day) {
            at(day, "08:05", () -> {
                control("RDT-L2");
                use("wardnurse", "medical", "DEPARTMENT", null, null, "Trolley restocked", "Gauze swab", 3, "Examination gloves", 14, "Cotton wool roll", 1);
                use("nightnurse", "surgical", "DEPARTMENT", null, null, "Dressing trolley", "Gauze swab", 5 + day, "Examination gloves", 10, "Adhesive plaster", 1);
                use("ernurse", "emergency", "DEPARTMENT", null, null, "Emergency trolley", "Gauze swab", 4, "Examination gloves", 12);
            });
            if (day == 3) at(3, "08:08", () -> round("wardnurse", stay.get("Yemi")));
            if (day == 2) at(2, "08:08", () -> use("ernurse", "emergency", "WASTAGE", null, null, "Two packs of gauze fell on a wet floor", "Gauze swab", 2));
        }

        void admitIfeoma() {
            at(3, "10:50", () -> {
                long v = arrive("Ifeoma", "EMERGENCY", null, "RED", "Brought in short of breath", "EMERG", null, null, "VITALS");
                vitals("ernurse", "Ifeoma", v, 39.2, 98, 60, 124, 88, 69);
                use("ernurse", "emergency", "PATIENT_CARE", "Ifeoma", null, "First care on arrival", "IV cannula 20G", 1, "Normal saline 500ml", 1, "Gauze swab", 3, "Examination gloves", 4);
                does("ernurse", () -> visits.send(v, "DOCTOR", null, "RED"));
                does("doctor", () -> visits.start(v));
                Map<String, Object> out = finish("doctor", v, note("Short of breath", "Two days of fever and cough, worse since last night.", "Fast breathing. Reduced air entry on the left.", "Severe chest infection", "Admit, injections, oxygen, chest X-ray"), dx("J18.9", "J45.9"),
                        List.of(med("Ceftriaxone 1g injection", 1, "g", 1, "Intravenous", "BD", 5, null, null), med("Paracetamol 500mg", 1000, "mg", 2, "Oral", "BD", 5, null, "For fever")), tests("STAT", "Severe chest infection", "FBC"), List.of(new OrderService.OrderForm("IMAGING", "Chest X-ray", "URGENT", department.get("IMAG"), "Severe chest infection", null)),
                        new VisitService.AdmitForm(ward.get("medical"), bed("medical", "M1"), "Severe chest infection"), null, false);
                stay.put("Ifeoma", ref(out, "admission"));
                // All the injections, but only twelve of the twenty tablets: the rest stays owed to her.
                dispense(ref(out, "prescription"), "wardnurse", 10, 12);
                List<Long> i = items(ref(out, "tests"));
                long s = collect("ernurse", i);
                does("scientist", () -> lab.receive(s, true, null));
                result(i.get(0), Map.of("pcv", "31", "hb", "10.3", "wbc", "17.8", "plt", "240"), true, "White cells high", "Blood sample tube", 1, "Examination gloves", 1);
                does("labsupervisor", () -> lab.verify(i.get(0), "Repeat in three days"));
                @SuppressWarnings("unchecked") List<DocRef> placed = (List<DocRef>) out.get("orders");
                does("imaging", () -> orders.report(placed.getFirst().id(), "Shadowing in the lower part of the left lung.", "In keeping with infection", null));
                does("wardnurse", () -> chart.plan(null, new ChartService.PlanForm(patient.get("Ifeoma"), null, "NURSING", "Short of breath", "Breathing comfortably without oxygen", "Sit up, oxygen as ordered, observations every four hours", null, today, "ACTIVE")));
            });
        }

        void admitJide() {
            at(2, "09:40", () -> {
                long v = arrive("Jide", "REFERRED", "Sunrise Family Clinic (sample)", "ORANGE", "Severe pain on the lower right side", "SURG", "surgeon", null, "VITALS");
                vitals("wardnurse", "Jide", v, 38.2, 122, 78, 104, 98, 77);
                does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get("surgeon"), null));
                does("surgeon", () -> visits.start(v));
                Map<String, Object> out = finish("surgeon", v, note("Abdominal pain", "One day, started around the navel.", "Tender in the right lower abdomen.", "Appendicitis", "Admit for operation tomorrow"), dx("K35.8"), List.of(med("Ceftriaxone 1g injection", 1, "g", 1, "Intravenous", "BD", 4, null, null), med("Paracetamol 500mg", 1000, "mg", 2, "Oral", "BD", 4, null, null)), null, null,
                        new VisitService.AdmitForm(ward.get("surgical"), bed("surgical", "S1"), "Appendicitis, for operation"), null, false);
                stay.put("Jide", ref(out, "admission"));
                dispense(ref(out, "prescription"), "wardnurse", 8, 16);
                does("surgeon", () -> chart.consent(patient.get("Jide"), new ChartService.ConsentForm("PROCEDURE", true, "Demo Patient Jide", "Self", "Appendicectomy explained")));
                stay.put("opJide", as("surgeon", () -> visits.schedule(new VisitService.ProcedureForm(patient.get("Jide"), null, ward.get("theatre"), "Appendicectomy", employee.get("surgeon"), "Dr Demo Anaesthetist", "Stella Demo-Okafor", "General", today.minusDays(1).atTime(9, 0).atZone(ZONE).toInstant()))).id());
            });
        }

        /** Home after three days. The unused injections go back: one broken, the sealed rest inspected and put on the shelf. */
        void dischargeYemi() {
            at(2, "11:30", () -> {
                long rx = stay.get("rxYemi");
                long ceftriaxone = lines(rx).getFirst().lng("id");
                List<Long> broken = as("wardnurse", () -> medicines.lose(new MedicationService.LossForm(ceftriaxone, null, "DAMAGED", n(1), true, "Vial dropped while being prepared")));
                if (broken.isEmpty()) throw new IllegalStateException("No loss recorded");
                List<Long> back = as("wardnurse", () -> medicines.lose(new MedicationService.LossForm(ceftriaxone, null, "RETURN", n(2), false, "Patient is going home")));
                does("doctor", () -> visits.discharge(stay.get("Yemi"), new VisitService.DischargeForm("HOME", Map.of("reason", "Chest infection", "course", "Injections for three days, then well", "condition", "Well, no fever for a day", "advice", "Rest, fluids, come back if the fever returns"), null, today.plusDays(12), "Review after chest infection")));
                back.forEach(x -> does("pharmacy", () -> medicines.inspect(x, true, "Sealed and in date")));
            });
        }

        void investigateGauze() {
            at(1, "07:40", () -> {
                long v = variance("medical", "Gauze swab");
                long x = as("nursing", () -> accountability.ask(v, new AccountabilityService.AskForm(employee.get("wardnurse"), null, null, null, "Four packs of gauze were missing at the evening count. What do you know about them?", 24)));
                does("wardnurse", () -> accountability.explain(x, new AccountabilityService.ExplainForm("The Surgical Ward ran out of gauze at about six in the evening and borrowed four packs from our cupboard.", "Gauze was lent without a transfer being recorded", "About 18:00", "Patience Demo-Amadi", null, "The Surgical Ward dressing book lists four packs received from us.", "Record the transfer", "No loan without a transfer in the system",
                        "Patience Demo-Amadi", "I was giving medicines in bay two between 17:45 and 18:30, and the medicines chart shows it. The cupboard key was with the nurse in charge.")));
                does("nursing", () -> accountability.review(x, "ACCEPTED", "The Surgical Ward's book agrees."));
                does("nursing", () -> accountability.determine(v, new AccountabilityService.DetermineForm("UNRECORDED_USE", "Lent to the Surgical Ward without a transfer. Confirmed by both nurses.", "Ward loans go through a stock transfer", true)));
            });
        }

        void operateOnJide() {
            at(1, "09:05", () -> does("surgeon", () -> visits.step(stay.get("opJide"), new VisitService.ProcedureStep("START", null, null, null, null))));
            at(1, "10:05", () -> {
                // Two packs of gauze more than an appendicectomy usually takes.
                does("theatrenurse", () -> usage.use(new UsageService.UseForm(store.get("theatre"), "PROCEDURE", null, stay.get("opJide"), null, "Counted before closing", List.of(new UseLine(item.get("Gauze swab"), n(12), null, n(10)), new UseLine(item.get("Sterile surgical gloves"), n(4), null, n(4)), new UseLine(item.get("Surgical blade"), n(1), null, n(1)), new UseLine(item.get("Suture kit"), n(1), null, n(1))))));
                does("surgeon", () -> visits.step(stay.get("opJide"), new VisitService.ProcedureStep("RECOVERY", null, null, null, null)));
            });
            at(1, "11:00", () -> {
                does("surgeon", () -> visits.step(stay.get("opJide"), new VisitService.ProcedureStep("COMPLETE", "Inflamed appendix removed. No perforation.", "Fluids tonight, light food tomorrow. Check the wound daily.", null, null)));
                vitals("wardnurse", "Jide", null, 37.2, 118, 74, 86, 98, 77);
            });
        }

        void admitLadi() {
            at(1, "12:10", () -> {
                long v = arrive("Ladi", "REFERRED", "Hope Community Hospital (sample)", "YELLOW", "Blood pressure not controlled", "OPD", "doctor", null, "VITALS");
                vitals("wardnurse", "Ladi", v, 36.8, 192, 112, 90, 97, 88);
                does("wardnurse", () -> chart.allergy(patient.get("Ladi"), new ChartService.AllergyForm("Penicillin", "Swelling of the face", "SEVERE")));
                does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get("doctor"), null));
                does("doctor", () -> {
                    visits.start(v);
                    chart.history(patient.get("Ladi"), new ChartService.HistoryForm("MEDICAL", "High blood pressure", "2009"));
                });
                Map<String, Object> out = finish("doctor", v, note("High blood pressure", "Known for years. Stopped his tablets last month.", "No weakness. Heart sounds normal.", "High blood pressure, not controlled", "Admit, restart tablets, watch closely"), dx("I10"), List.of(med("Amlodipine 5mg", 5, "mg", 1, "Oral", "BD", 7, null, null)), null, null,
                        new VisitService.AdmitForm(ward.get("medical"), bed("medical", "M3"), "High blood pressure, not controlled"), null, false);
                stay.put("Ladi", ref(out, "admission"));
                dispense(ref(out, "prescription"), "wardnurse", 7);
            });
            at(1, "16:30", () -> does("paediatrician", () -> chart.breakGlass(patient.get("Ladi"), "Collapsed in the corridor while his own doctor was in theatre")));
        }

        void admitKemi() {
            at(1, "14:00", () -> {
                stay.put("Kemi", as("surgeon", () -> visits.admit(new VisitService.AdmissionForm(patient.get("Kemi"), null, ward.get("surgical"), bed("surgical", "S2"), employee.get("surgeon"), "DIRECT", null, "For planned hernia repair"))).id());
                does("surgeon", () -> chart.diagnose(patient.get("Kemi"), null, dx("K40.9").getFirst()));
                stay.put("opKemi", as("surgeon", () -> visits.schedule(new VisitService.ProcedureForm(patient.get("Kemi"), null, ward.get("theatre"), "Hernia repair", employee.get("surgeon"), "Dr Demo Anaesthetist", "Stella Demo-Okafor", "Spinal", today.atTime(9, 0).atZone(ZONE).toInstant()))).id());
            });
        }

        /** The same medicine again before the last supply should have run out: allowed, with a reason that can never be removed. */
        void earlyRefill() {
            at(1, "11:55", () -> {
                long order = as("doctor", () -> medicines.prescribe(new MedicationService.PrescriptionForm(patient.get("Uju"), null, store.get("pharmacy"), "ROUTINE", "High blood pressure", List.of(med("Amlodipine 5mg", 5, "mg", 1, "Oral", "OD", 30, null, "In the morning"))))).id();
                long line = lines(order).getFirst().lng("id");
                does("dispenser", () -> medicines.dispense(order, new MedicationService.DispenseForm(store.get("pharmacy"), true, null, null, null, null, List.of(new MedicationService.DispenseLine(line, n(30), null, "Tablets lost on a journey. Doctor saw the patient today and agreed.")))));
            });
        }

        long variance(String s, String name) {
            return db.require("Difference", "SELECT id FROM stock_variances WHERE tenant_id = :tenantId AND warehouse_id = :w AND product_id = :p AND status <> 'RESOLVED' ORDER BY id DESC LIMIT 1", map("w", store.get(s), "p", item.get(name))).lng("id");
        }

        /** Every department counts its shelves. {@code found}: what the count differed by, if anything. */
        void day(int daysAgo, Map<String, Integer> found) {
            String[][] who = {{"pharmacy", "dispenser", "pharmacy"}, {"medical", "wardnurse", "nursing"}, {"surgical", "nightnurse", "nursing"}, {"theatre", "theatrenurse", "emergency"}, {"lab", "scientist", "lab"}, {"emergency", "ernurse", "emergency"}};
            for (String[] s : who) {
                // Yesterday the emergency nurse was called away before counting.
                if (daysAgo == 1 && "emergency".equals(s[0])) {
                    emergencyExit();
                    continue;
                }
                long report = as(s[1], () -> {
                    Row r = accountability.open(store.get(s[0]), today.minusDays(daysAgo), null);
                    accountability.confirmOpening(r.lng("id"), null);
                    List<AccountabilityService.CountLine> count = new ArrayList<>();
                    for (Object o : (List<?>) r.get("lines")) {
                        Row l = (Row) o;
                        int differs = found.getOrDefault(s[0] + "/" + l.str("productName"), 0);
                        count.add(new AccountabilityService.CountLine(l.lng("productId"), l.str("batchNo"), l.dec("expected").add(l.dec("carried")).add(n(differs)), differs == 0 ? null : "Counted twice. " + Math.abs(differs) + " not on the shelf."));
                    }
                    accountability.submit(r.lng("id"), new AccountabilityService.SubmitForm(r.lng("asOf"), count, null, null));
                    return r.lng("id");
                });
                if (daysAgo > 1 || "surgical".equals(s[0])) does(s[2], () -> accountability.approve(report, "Checked"));
            }
        }

        void emergencyExit() {
            long a = db.require("Attendance", "SELECT id FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND work_date = :d", map("e", employee.get("ernurse"), "d", today.minusDays(1))).lng("id");
            Map<String, Object> p = map("a", a);
            Row was = db.require("Attendance", "SELECT clock_out_at, clock_out_location_id, minutes_worked FROM attendance_records WHERE tenant_id = :tenantId AND id = :a", p);
            db.update("UPDATE attendance_records SET status = 'OPEN', clock_out_at = NULL, clock_out_location_id = NULL, minutes_worked = NULL WHERE tenant_id = :tenantId AND id = :a", p);
            does("ernurse", () -> accountability.emergency("Called home urgently: a child was taken ill"));
            db.update("UPDATE attendance_records SET status = 'COMPLETE', clock_out_at = :o, clock_out_location_id = :l, minutes_worked = :m WHERE tenant_id = :tenantId AND id = :a", map("a", a, "o", was.instant("clockOutAt"), "l", was.lng("clockOutLocationId"), "m", was.integer("minutesWorked")));
        }

        /** One explanation waiting to be reviewed, one still to be written, and one difference nobody has looked at. */
        void ask() {
            at(1, "21:00", () -> {
                long x = as("pharmacy", () -> accountability.ask(variance("pharmacy", "Amoxicillin 500mg"), new AccountabilityService.AskForm(employee.get("dispenser"), null, null, null, "Five capsules of amoxicillin were missing at the count. Please say what you know.", 24)));
                does("dispenser", () -> accountability.explain(x, new AccountabilityService.ExplainForm("I did not dispense any amoxicillin yesterday. The strip on the shelf was already open when I began my shift.", "Found at the evening count", "After 08:00", "Pharmacy staff on duty", null, "No dispensing of amoxicillin is recorded in the system for the day.", "Count opened strips at each change of shift", "Keep opened strips in a marked tray",
                        "Folake Demo-Ade", "The system shows that I handled no amoxicillin that day, and I was at the collection window with the Chief Pharmacist from 14:00 to 16:00.")));
                does("lab", () -> accountability.ask(variance("lab", "Malaria RDT kit"), new AccountabilityService.AskForm(employee.get("scientist"), null, null, null, "One malaria kit was missing at the count. Was a test repeated without being recorded?", 48)));
            });
        }

        void handover() {
            DocRef h = as("wardnurse", () -> handovers.submit(new HandoverService.HandoverForm(ward.get("medical"), employee.get("nightnurse"), "Ifeoma is better and needs less oxygen. Ladi's blood pressure is coming down.", "Eight paracetamol tablets for Ifeoma are still owed by the pharmacy", "Blood pressure for Ladi every two hours", "Gauze is running low")));
            does("nightnurse", () -> handovers.acknowledge(h.id(), "Taken over. Both patients seen."));
        }

        // ---------------------------------------------------------------- appointments

        Instant slot(String who, LocalDate day, int index) {
            return schedules.days(doctor.get(who), day, day, false).getFirst().free().get(index).startsAt();
        }

        long book(String who, String whom, LocalDate day, int index, String why) {
            return as("frontdesk", () -> bookings.book(new BookingService.StaffForm(patient.get(whom), null, null, null, doctor.get(who), type.get("New consultation"), slot(who, day, index), why, false, null))).lng("id");
        }

        void online(String slug, String who, LocalDate day, int index, String name, String phone, String why) {
            acting.visitor(tenant, () -> bookings.publicBook(slug, new BookingService.PublicForm(doctor.get(who), type.get("New consultation"), slot(who, day, index), name, phone, null, null, null, false, null, why, null)));
        }

        void appointments() {
            String slug = db.require("Link", "SELECT slug FROM booking_links WHERE tenant_id = :tenantId AND name = 'Hospital website' ORDER BY id DESC LIMIT 1", map()).str("slug");
            at(4, "15:00", () -> {
                stay.put("apptObinna", book("paediatrician", "Zara", today, 2, "Cough has come back"));
                long missed = book("doctor", "Rasheed", today.minusDays(3), 3, "Headache");
                book("doctor", "Musa", today.plusDays(1), 4, "Knee pain");
                stay.put("missed", missed);
            });
            at(3, "16:30", () -> does("frontdesk", () -> bookings.close(stay.get("missed"), "NO_SHOW", "Did not come")));
            at(1, "17:00", () -> {
                online(slug, "doctor", today, 7, "Demo Visitor Bukola", "+234 800 000 6001", "Tiredness");
                online(slug, "doctor", today.plusDays(1), 0, "Demo Visitor Chuka", "+234 800 000 6002", "Chest tightness when climbing stairs");
                online(slug, "paediatrician", today.plusDays(1), 1, "Demo Visitor Dayo", "+234 800 000 6003", "Child has a rash");
                online(slug, "paediatrician", today.plusDays(2), 0, "Demo Visitor Ejiro", "+234 800 000 6004", "Vaccination question");
                online(slug, "paediatrician", today.plusDays(2), 3, "Demo Visitor Funke", "+234 800 000 6005", "Ear pain");
                // A full day: the next person is offered other times, or a place on the waiting list.
                does("admin", () -> bookings.exception(new BookingService.ExceptionForm(doctor.get("paediatrician"), "LIMIT", today.plusDays(3), today.plusDays(3), null, null, 2, "Half staff on that day", false)));
                online(slug, "paediatrician", today.plusDays(3), 0, "Demo Visitor Gbenga", "+234 800 000 6006", "Fever");
                online(slug, "paediatrician", today.plusDays(3), 0, "Demo Visitor Halima", "+234 800 000 6007", "Poor appetite");
                acting.visitor(tenant, () -> {
                    bookings.wait(slug, new BookingService.WaitForm(doctor.get("paediatrician"), type.get("New consultation"), today.plusDays(3), "Demo Visitor Imade", "+234 800 000 6008", null));
                    return null;
                });
                // The doctor is called away. Both families are asked to choose again; nobody is moved for them.
                does("admin", () -> bookings.exception(new BookingService.ExceptionForm(doctor.get("paediatrician"), "BLOCKED", today.plusDays(2), today.plusDays(2), null, null, null, "Called to a regional meeting", true)));
            });
        }

        // ---------------------------------------------------------------- the hospital as it stands now

        /** Prices, then bills for the last week's care: most paid, one part paid, one sent to an HMO, and today's still to be billed. */
        void money() {
            db.update("UPDATE products SET selling_price = CEIL(purchase_price * 1.3 / 10) * 10 WHERE tenant_id = :tenantId AND selling_price = purchase_price", map());
            does("admin", () -> {
                price("CONSULTATION", "Consultation with a doctor", 5000);
                price("CONSULTATION", "Consultation with a specialist", 15000);
                price("BED", "Ward bed, one day", 12000);
                price("NURSING", "Dressing of a wound", 3500);
                price("PROCEDURE", "Appendicectomy", 180000);
                price("PROCEDURE", "Hernia repair", 160000);
                db.list("SELECT DISTINCT o.title FROM clinical_orders o WHERE o.tenant_id = :tenantId AND o.kind = 'IMAGING'").forEach(r -> price("IMAGING", r.str("title"), 12000));
                db.list("SELECT id, name FROM lab_tests WHERE tenant_id = :tenantId ORDER BY name").forEach(r -> bills.savePrice(null, new PatientBillingService.PriceForm("LAB_TEST", r.str("name"), n(2500 + r.str("name").length() * 100L), r.lng("id"), null)));
            });
            long consultation = db.require("Price", "SELECT id FROM service_prices WHERE tenant_id = :tenantId AND name = 'Consultation with a doctor'", map()).lng("id");
            Instant day = today.atStartOfDay(ZONE).toInstant();
            Map<Long, List<Row>> owed = new java.util.LinkedHashMap<>();
            for (Row u : bills.unbilled(null, null, null)) if (u.instant("at").isBefore(day) && u.get("price") != null) owed.computeIfAbsent(u.lng("patientId"), k -> new ArrayList<>()).add(u);
            int i = 0;
            for (Map.Entry<Long, List<Row>> p : owed.entrySet()) {
                int which = i++;
                at(1, String.format("%02d:%02d", 16 + which / 12, which % 12 * 5), () -> does("frontdesk", () -> {
                    List<PatientBillingService.BillLine> lines = new ArrayList<>(List.of(new PatientBillingService.BillLine(null, consultation, null, null, null, n(1), null)));
                    for (Row u : p.getValue()) lines.add(new PatientBillingService.BillLine(u.lng("productId"), u.lng("serviceId"), u.str("sourceType"), u.lng("sourceId"), null, u.dec("quantity"), null));
                    boolean hmo = which % 5 == 2;
                    DocRef b = bills.bill(new PatientBillingService.BillForm(p.getKey(), lines, null, null, hmo ? "HMO" : "PATIENT", hmo ? "Demo Health HMO" : null, hmo ? "DEMO-AUTH-01" : null, hmo ? today.plusDays(30) : null, null, null));
                    BigDecimal total = bills.get(b.id()).dec("total");
                    if (hmo) return;
                    BigDecimal now = which % 5 == 3 ? total.divide(n(2), 0, java.math.RoundingMode.DOWN) : total;
                    bills.pay(b.id(), new PatientBillingService.PayForm(now, which % 2 == 0 ? "CASH" : "BANK_TRANSFER", null, null, which % 2 == 0 ? null : "DEMO-TRF-" + (100 + which)));
                }));
            }
        }

        void price(String kind, String name, long amount) {
            bills.savePrice(null, new PatientBillingService.PriceForm(kind, name, n(amount), null, null));
        }

        void now() {
            ago(170, () -> {
                // Waiting for a result: collected, in the laboratory.
                long v = seen("Peace", "Fever again after treatment", 38.3, 62);
                Map<String, Object> out = finish("doctor", v, note("Fever", "Came back two days after treatment.", "Warm. No rash.", "To be confirmed by test", "Blood count and malaria film"), dx("R50.9"), null, tests("URGENT", "Fever after treatment", "MP", "FBC"), null, null, null, true);
                List<Long> i = items(ref(out, "tests"));
                collect("wardnurse", i);
            });
            ago(150, () -> {
                // Entered by the scientist, waiting for the supervisor.
                long v = seen("Rasheed", "Weakness and pale eyes", 36.9, 70);
                Map<String, Object> out = finish("doctor", v, note("Weakness", "One month.", "Pale.", "Possible anaemia", "Blood count"), null, null, tests("ROUTINE", "Weakness", "FBC"), null, null, null, true);
                List<Long> i = items(ref(out, "tests"));
                long s = collect("wardnurse", i);
                does("scientist", () -> lab.receive(s, true, null));
                result(i.getFirst(), Map.of("pcv", "24", "hb", "8.0", "wbc", "6.1", "plt", "310"), true, "Repeat sample advised", "Blood sample tube", 1, "Examination gloves", 1);
            });
            ago(130, () -> {
                // Results released: back in the doctor's queue by themselves.
                long v = seen("Sade", "Passing urine often", 36.7, 82);
                Map<String, Object> out = finish("doctor", v, note("Passing urine often", "Two weeks, with thirst.", "Well.", "Possible high blood sugar", "Blood sugar"), null, null, tests("ROUTINE", "Thirst and passing urine often", "RBS"), null, null, null, true);
                List<Long> i = items(ref(out, "tests"));
                long s = collect("wardnurse", i);
                does("scientist", () -> lab.receive(s, true, null));
                result(i.getFirst(), Map.of("glucose", "13.4"), true, null, "Blood sample tube", 1, "Examination gloves", 1);
                does("labsupervisor", () -> lab.verify(i.getFirst(), null));
            });
            ago(110, () -> {
                // Prescribed and sent to the pharmacy, not dispensed yet; and a chest X-ray nobody has done.
                long v = seen("Tamuno", "Stomach pain is back", 36.6, 78);
                finish("doctor", v, note("Stomach pain", "Came back after finishing the capsules.", "Mild tenderness.", "Gastritis", "Repeat treatment, scan"), dx("K29.7"), List.of(med("Omeprazole 20mg", 20, "mg", 1, "Oral", "BD", 14, null, "Before food"),
                        new LineForm(null, "Antacid suspension", "SYRUP", n(10), "ml", n(1), "Oral", "TDS", null, null, 7, n(1), 0, null, "After meals", null, null, null)), null, List.of(new OrderService.OrderForm("IMAGING", "Abdominal ultrasound", "ROUTINE", department.get("IMAG"), "Stomach pain for a month", null)), null, today.plusDays(14), false);
            });
            ago(95, () -> {
                // On the ward: a new medicine prescribed this morning, still at the pharmacy.
                does("doctor", () -> chart.sign(new ChartService.NoteForm(patient.get("Ifeoma"), null, null, null, "PROGRESS", "Ward round", Map.of("subjective", "Slept well. Less breathless.", "objective", "Oxygen level 96 percent on air.", "assessment", "Improving", "plan", "Continue injections, start stomach protection"))));
                does("doctor", () -> medicines.prescribe(new MedicationService.PrescriptionForm(patient.get("Ifeoma"), null, store.get("pharmacy"), "ROUTINE", "Stomach protection", List.of(med("Omeprazole 20mg", 20, "mg", 1, "Oral", "OD", 5, null, null)))));
                vitals("wardnurse", "Ifeoma", null, 37.1, 118, 74, 88, 96, 69);
                round("wardnurse", stay.get("Jide"));
                use("wardnurse", "surgical", "PATIENT_CARE", "Jide", null, "Wound dressing", "Gauze swab", 2, "Examination gloves", 2, "Adhesive plaster", 1);
            });
            ago(50, () -> {
                does("surgeon", () -> visits.step(stay.get("opKemi"), new VisitService.ProcedureStep("START", null, null, null, null)));
                does("theatrenurse", () -> usage.use(new UsageService.UseForm(store.get("theatre"), "PROCEDURE", null, stay.get("opKemi"), null, "Opened for the operation", List.of(new UseLine(item.get("Gauze swab"), n(8), null, null), new UseLine(item.get("Sterile surgical gloves"), n(4), null, null), new UseLine(item.get("Surgical blade"), n(1), null, null)))));
            });
            ago(30, () -> {
                long v = arrive("Musa", "EMERGENCY", null, "ORANGE", "Fell from a motorcycle, arm is swollen", "EMERG", null, null, "VITALS");
                vitals("ernurse", "Musa", v, 36.9, 128, 82, 108, 98, 72);
                use("ernurse", "emergency", "PATIENT_CARE", "Musa", null, "Wound cleaned", "Gauze swab", 4, "Examination gloves", 2);
                does("ernurse", () -> visits.send(v, "DOCTOR", null, "ORANGE"));
            });
            ago(22, () -> {
                long v = arrive("Zara", null, null, null, null, "OPD", null, stay.get("apptObinna"), "VITALS");
                vitals("wardnurse", "Zara", v, 37.9, 90, 58, 116, 97, 14);
                does("wardnurse", () -> visits.send(v, "DOCTOR", null, "YELLOW"));
            });
            ago(12, () -> arrive("Nkechi", "WALK_IN", null, null, "Sore throat is not better", "OPD", "doctor", null, "VITALS"));
            ago(6, () -> arrive("Obinna", "REFERRED", "Unity Medical Centre (sample)", null, "Swollen ankle for two weeks", "OPD", null, null, "VITALS"));
        }

        long seen(String who, String complaint, double temp, double weight) {
            long v = arrive(who, "WALK_IN", null, null, complaint, "OPD", "doctor", null, "VITALS");
            vitals("wardnurse", who, v, temp, 120, 78, 86, 98, weight);
            does("wardnurse", () -> visits.send(v, "DOCTOR", employee.get("doctor"), "GREEN"));
            does("doctor", () -> visits.start(v));
            return v;
        }
    }
}
