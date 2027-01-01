package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.BillingCycle;
import com.inventrypro.billing.Product;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.ApprovalService;
import com.inventrypro.hospital.AttendanceService;
import com.inventrypro.hospital.DispensingService;
import com.inventrypro.hospital.ExpenseRequestService;
import com.inventrypro.hospital.LeaveService;
import com.inventrypro.hospital.PatientService;
import com.inventrypro.hospital.RequisitionService;
import com.inventrypro.hospital.ShiftService;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.hospital.WorkflowService;
import com.inventrypro.org.PasswordPolicy;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.parties.PartyService;
import com.inventrypro.purchasing.PurchaseService;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * One sample hospital for demonstrations. Every person, patient and supplier in it is invented, its account is marked as a
 * demo everywhere, it is left out of the platform's figures, and no email ever leaves it. The work in it is done through the
 * same services staff use, each step by the right person, so what it shows is what the product really does.
 */
@Service
@RequiredArgsConstructor
public class DemoHospital {
    private static final String NAME = "Harmony Specialist Hospital (Demo)";
    private static final String DOMAIN = "@demo-hospital.example";

    private final NamedParameterJdbcTemplate jdbc;
    private final TenantDb db;
    private final ProvisioningService provisioning;
    private final TenantEraser eraser;
    private final TenantAdminService tenants;
    private final ActingFor acting;
    private final AuditService audit;
    private final StaffService staff;
    private final AttendanceService attendance;
    private final ShiftService shifts;
    private final LeaveService leave;
    private final StoreService stores;
    private final PatientService patients;
    private final DispensingService dispensing;
    private final PartyService parties;
    private final WorkflowService workflows;
    private final RequisitionService requisitions;
    private final ApprovalService approvals;
    private final PurchaseService purchases;
    private final ExpenseRequestService expenses;
    private final DemoClinic clinic;
    private final DemoOffice office;
    private final DemoSpecialty specialty;
    private final DemoRecruitment recruitment;

    private Row current() {
        return jdbc.query("SELECT id, name, created_at FROM tenants WHERE is_demo AND product = 'HOSPITAL' ORDER BY id LIMIT 1", Map.of(), SqlRows.MAPPER).stream().findFirst().orElse(null);
    }

    public Map<String, Object> view() {
        Row t = current();
        if (t == null) return map("exists", false);
        return map("exists", true, "clinical", TenantContext.callAs(t.lng("id"), () -> clinic.exists() && office.exists() && specialty.exists() && recruitment.exists()), "tenant", t, "accounts", jdbc.query("""
                SELECT u.full_name, u.email, (SELECT string_agg(r.name, ', ') FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id) AS roles
                  FROM users u WHERE u.tenant_id = :t ORDER BY u.is_owner DESC, u.id""", Map.of("t", t.lng("id")), SqlRows.MAPPER));
    }

    public void remove() {
        Row t = current();
        if (t == null) throw ApiException.notFound("Demo hospital");
        eraser.erase(t.lng("id"), t.str("name"), "Demo hospital removed");
    }

    public synchronized Map<String, Object> reset(String password, boolean inParts) {
        PasswordPolicy.check(password, "demo" + DOMAIN);
        Row old = current();
        if (old != null) eraser.erase(old.lng("id"), old.str("name"), "Demo hospital reset");
        Row plan = jdbc.query("SELECT id FROM subscription_plans WHERE product = 'HOSPITAL' AND status = 'ACTIVE' ORDER BY monthly_price DESC NULLS LAST, id LIMIT 1", Map.of(), SqlRows.MAPPER).stream().findFirst()
                .orElseThrow(() -> ApiException.rule("NO_PLAN", "Add an active Hospital OS plan first."));
        var p = provisioning.provision(new ProvisioningService.Registration(new ProvisioningService.Business(NAME, "OTHER", "HEALTHCARE", "info" + DOMAIN, "+234 800 000 0000", "1 Sample Road", "Lagos", "Lagos", "NG", "NGN",
                "DEMO-0000", null, false, null, null), new ProvisioningService.Administrator("Amara Demo-Okafor", "owner" + DOMAIN, "+234 800 000 0001", password), new ProvisioningService.FirstBranch("Main Hospital", "1 Sample Road", "Lagos", "Lagos"),
                plan.lng("id"), BillingCycle.MONTHLY, true), "PLATFORM", true, Product.HOSPITAL, x -> db.update("UPDATE tenants SET is_demo = TRUE WHERE id = :tenantId", map()));
        try {
            tenants.extend(p.tenantId(), true, LocalDate.now(java.time.ZoneOffset.UTC).plusDays(365), "Demo hospital");
            TenantContext.runAs(p.tenantId(), () -> new Seeder(p.tenantId(), p.ownerId(), password).run());
            if (!inParts) {
                clinic.fill(p.tenantId(), password);
                office.fill(p.tenantId(), password);
                specialty.fill(p.tenantId(), password);
                recruitment.fill(p.tenantId());
            }
        } catch (RuntimeException e) {
            // Half a demo is worse than none.
            eraser.erase(p.tenantId(), NAME, "Demo hospital could not be completed");
            throw e;
        }
        audit.platform("DEMO_HOSPITAL_RESET", p.tenantId(), "TENANT", p.tenantId(), old == null ? "Created the demo hospital" : "Reset the demo hospital", null);
        return view();
    }

    /** Adds the clinical week to a demo hospital made before Hospital OS had one. Nothing already in it is changed or removed. */
    public synchronized Map<String, Object> addClinic(String password) {
        PasswordPolicy.check(password, "demo" + DOMAIN);
        Row t = current();
        if (t == null) throw ApiException.notFound("Demo hospital");
        long id = t.lng("id");
        boolean clinical = TenantContext.callAs(id, clinic::exists), run = clinical && TenantContext.callAs(id, office::exists);
        boolean special = run && TenantContext.callAs(id, specialty::exists);
        if (special && TenantContext.callAs(id, recruitment::exists)) throw ApiException.conflict("ALREADY_ADDED", "The demo hospital already has its clinical records. Reset the demo to start them again.");
        // One part for each request, so that neither is cut off on a slow line. The screen asks again until every part is there.
        if (special) recruitment.fill(id);
        else if (run) specialty.fill(id, password);
        else if (clinical) office.fill(id, password);
        else clinic.fill(id, password);
        audit.platform("DEMO_HOSPITAL_CLINIC", id, "TENANT", id, "Added clinical records to the demo hospital", null);
        return view();
    }

    private final class Seeder {
        final long tenant;
        final long owner;
        final String password;
        final Map<String, Long> user = new HashMap<>();
        final Map<String, Long> employee = new HashMap<>();
        final Map<String, Long> department = new HashMap<>();
        final Map<String, Long> role = new HashMap<>();
        final Map<String, Long> item = new HashMap<>();
        final Map<String, com.inventrypro.security.AuthPrincipal> people = new HashMap<>();
        long branch;
        long store;
        LocalDate today;

        Seeder(long tenant, long owner, String password) {
            this.tenant = tenant;
            this.owner = owner;
            this.password = password;
        }

        <T> T as(String who, Supplier<T> work) {
            return acting.user(people.computeIfAbsent(who, k -> acting.principal(tenant, "owner".equals(k) ? owner : user.get(k))), work);
        }

        void does(String who, Runnable work) {
            as(who, () -> {
                work.run();
                return null;
            });
        }

        void run() {
            db.list("SELECT id, code FROM roles WHERE tenant_id = :tenantId").forEach(r -> role.put(r.str("code"), r.lng("id")));
            branch = db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId", map()).lng("id");
            store = db.require("Store", "SELECT id FROM warehouses WHERE tenant_id = :tenantId", map()).lng("id");
            today = as("owner", () -> LocalDate.now(java.time.ZoneId.of("Africa/Lagos")));
            does("owner", this::people);
            // The people were just given their roles, so nobody's rights may come from before that.
            people.clear();
            time();
            does("owner", this::workflows);
            Clock.earlier(today.minusDays(15).atTime(9, 0).atZone(java.time.ZoneId.of("Africa/Lagos")).toInstant(), () -> does("store", this::stock));
            does("pharmacy", this::patients);
            buying();
            spending();
            db.update("UPDATE tenants SET onboarding_status = 'COMPLETED' WHERE id = :tenantId", map());
        }

        void person(String key, String name, String job, String dep, String roleCode) {
            var form = new StaffService.EmployeeForm(name, null, job, department.get(dep), null, branch, null, "FULL_TIME", today.minusDays(200L + 37L * employee.size()), "+234 800 000 " + (1000 + employee.size()),
                    roleCode == null ? null : key + DOMAIN, null, null, null, null, null, null, null);
            long id = staff.create(form, roleCode == null ? null : new StaffService.AccountForm(Set.of(role.get(roleCode)), password));
            employee.put(key, id);
            if (roleCode != null) user.put(key, db.require("User", "SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", id)).lng("userId"));
        }

        void people() {
            String[][] deps = {{"ADMIN", "Administration"}, {"HR", "Human Resources"}, {"NURSING", "Nursing"}, {"EMERG", "Emergency"}, {"PHARM", "Pharmacy"}, {"LAB", "Laboratory"}, {"SURG", "Surgery"},
                    {"STORES", "Stores"}, {"PROC", "Procurement"}, {"ACCTS", "Accounts"}, {"FACIL", "Facilities"}};
            for (String[] d : deps) department.put(d[0], staff.saveDepartment(null, new StaffService.DepartmentForm(d[0], d[1], null, "ACTIVE")));
            person("admin", "Tunde Demo-Bakare", "Hospital Administrator", "ADMIN", "HOSPITAL_ADMINISTRATOR");
            person("hr", "Ngozi Demo-Eze", "HR Manager", "HR", "HR_OFFICER");
            person("nursing", "Halima Demo-Yusuf", "Chief Nursing Officer", "NURSING", "DEPARTMENT_HEAD");
            person("emergency", "Emeka Demo-Obi", "Head of Emergency", "EMERG", "DEPARTMENT_HEAD");
            person("pharmacy", "Folake Demo-Ade", "Chief Pharmacist", "PHARM", "PHARMACIST");
            person("lab", "Ibrahim Demo-Sani", "Laboratory Head", "LAB", "DEPARTMENT_HEAD");
            person("store", "Grace Demo-Udoh", "Storekeeper", "STORES", "HOSPITAL_STOREKEEPER");
            person("procurement", "Peter Demo-Ojo", "Procurement Officer", "PROC", "PROCUREMENT_OFFICER");
            person("accounts", "Zainab Demo-Bello", "Accounts Officer", "ACCTS", "ACCOUNTS_OFFICER");
            person("auditor", "Chidi Demo-Nwosu", "Internal Auditor", "ADMIN", "HOSPITAL_AUDITOR");
            person("nurse", "Blessing Demo-Etim", "Staff Nurse", "NURSING", "HOSPITAL_EMPLOYEE");
            person("technician", "Samuel Demo-Ige", "Laboratory Technician", "LAB", "HOSPITAL_EMPLOYEE");
            String[][] rest = {{"Aisha Demo-Musa", "Staff Nurse", "NURSING"}, {"Joy Demo-Essien", "Staff Nurse", "NURSING"}, {"Rita Demo-Okon", "Staff Nurse", "NURSING"}, {"Mary Demo-John", "Midwife", "NURSING"},
                    {"David Demo-Afolabi", "Medical Officer", "EMERG"}, {"Kemi Demo-Lawal", "Medical Officer", "EMERG"}, {"Uche Demo-Nnadi", "Emergency Nurse", "EMERG"}, {"Bola Demo-Salami", "Pharmacy Technician", "PHARM"},
                    {"Hassan Demo-Garba", "Pharmacy Technician", "PHARM"}, {"Ruth Demo-Akpan", "Laboratory Scientist", "LAB"}, {"Femi Demo-Alabi", "Theatre Nurse", "SURG"}, {"Ada Demo-Umeh", "Surgeon", "SURG"},
                    {"Musa Demo-Danladi", "Store Assistant", "STORES"}, {"Tope Demo-Ajayi", "Cashier", "ACCTS"}, {"John Demo-Effiong", "Cleaner", "FACIL"}, {"Yusuf Demo-Lawan", "Security Officer", "FACIL"}};
            for (int i = 0; i < rest.length; i++) person("staff" + i, rest[i][0], rest[i][1], rest[i][2], null);
            String[][] heads = {{"ADMIN", "Administration", "admin"}, {"HR", "Human Resources", "hr"}, {"NURSING", "Nursing", "nursing"}, {"EMERG", "Emergency", "emergency"}, {"PHARM", "Pharmacy", "pharmacy"}, {"LAB", "Laboratory", "lab"},
                    {"SURG", "Surgery", "emergency"}, {"STORES", "Stores", "store"}, {"PROC", "Procurement", "procurement"}, {"ACCTS", "Accounts", "accounts"}, {"FACIL", "Facilities", "admin"}};
            for (String[] h : heads) staff.saveDepartment(department.get(h[0]), new StaffService.DepartmentForm(h[0], h[1], employee.get(h[2]), "ACTIVE"));
            db.update("UPDATE users SET must_change_password = FALSE WHERE tenant_id = :tenantId", map());
            attendance.saveLocation(null, new AttendanceService.LocationForm(branch, "Main gate", "Main building", 6.4541, 3.3947, 200, "ACTIVE"));
        }

        /** Two weeks of past shifts and attendance, then next week's roster and some leave. */
        void time() {
            Map<String, Object> p = map("from", today.minusDays(14), "to", today, "now", Clock.now(), "loc", db.require("Location", "SELECT id FROM attendance_locations WHERE tenant_id = :tenantId", map()).lng("id"));
            db.update("""
                    INSERT INTO shift_assignments (tenant_id, employee_id, shift_id, department_id, work_date, starts_at, ends_at, created_at, updated_at)
                    SELECT e.tenant_id, e.id, s.id, e.department_id, CAST(d AS date), (CAST(d AS date) + s.start_time) AT TIME ZONE 'Africa/Lagos' AT TIME ZONE 'UTC', (CAST(d AS date) + s.end_time) AT TIME ZONE 'Africa/Lagos' AT TIME ZONE 'UTC', :now, :now
                      FROM employees e JOIN shifts s ON s.tenant_id = e.tenant_id AND s.kind = 'MORNING' CROSS JOIN generate_series(CAST(:from AS date), CAST(:to AS date), INTERVAL '1 day') d
                     WHERE e.tenant_id = :tenantId AND EXTRACT(isodow FROM d) < 6""", p);
            db.update("""
                    INSERT INTO attendance_records (tenant_id, employee_id, assignment_id, work_date, clock_in_at, clock_in_location_id, clock_out_at, clock_out_location_id, minutes_late, minutes_early, minutes_worked, status, created_at, updated_at)
                    SELECT x.tenant_id, x.employee_id, x.id, x.work_date, x.came, :loc, CASE WHEN x.went < :now THEN x.went END, CASE WHEN x.went < :now THEN CAST(:loc AS bigint) END, x.late, 0,
                           CASE WHEN x.went < :now THEN CAST(EXTRACT(epoch FROM x.went - x.came) / 60 AS int) END, CASE WHEN x.went < :now THEN 'COMPLETE' ELSE 'OPEN' END, x.came, :now
                      FROM (SELECT a.*, CASE WHEN h < 20 THEN 11 + h * 2 ELSE 0 END AS late, a.starts_at + make_interval(mins => CASE WHEN h < 20 THEN 11 + h * 2 ELSE -(h % 25) END) AS came, a.ends_at + make_interval(mins => h % 20) AS went
                              FROM (SELECT s.*, abs(hashtext(s.employee_id || '/' || s.work_date)) % 100 AS h FROM shift_assignments s WHERE s.tenant_id = :tenantId) a WHERE h >= 5) x WHERE x.came < :now""", p);
            db.update("""
                    INSERT INTO attendance_events (tenant_id, employee_id, record_id, event_type, accepted, latitude, longitude, accuracy_m, distance_m, location_id, created_at)
                    SELECT r.tenant_id, r.employee_id, r.id, 'CLOCK_IN', TRUE, 6.4541, 3.3947, 12, 0, :loc, r.clock_in_at FROM attendance_records r WHERE r.tenant_id = :tenantId""", p);
            Map<String, Long> shift = new HashMap<>();
            db.list("SELECT id, kind FROM shifts WHERE tenant_id = :tenantId").forEach(s -> shift.put(s.str("kind"), s.lng("id")));
            List<LocalDate> week = new ArrayList<>(), days = new ArrayList<>();
            for (int i = 1; i <= 7; i++) {
                LocalDate d = today.plusDays(i);
                week.add(d);
                if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) days.add(d);
            }
            Map<String, Long> types = new HashMap<>();
            db.list("SELECT id, code FROM leave_types WHERE tenant_id = :tenantId").forEach(t -> types.put(t.str("code"), t.lng("id")));
            DocRef casual = as("technician", () -> leave.request(new LeaveService.RequestForm(null, types.get("CASUAL"), today.plusDays(3), today.plusDays(4), "Family event")));
            does("hr", () -> leave.decide(casual.id(), true, "Enjoy"));
            does("nurse", () -> leave.request(new LeaveService.RequestForm(null, types.get("ANNUAL"), today.plusDays(20), today.plusDays(26), "Annual holiday")));
            Set<Long> rotating = new HashSet<>(List.of(employee.get("nurse"), employee.get("staff0"), employee.get("staff1"), employee.get("staff2"), employee.get("staff3")));
            does("hr", () -> {
                int n = 0;
                for (Long e : rotating) shifts.assign(new ShiftService.AssignForm(List.of(e), List.of(shift.get(List.of("MORNING", "AFTERNOON", "NIGHT").get(n++ % 3))), week, null, true));
                shifts.assign(new ShiftService.AssignForm(employee.values().stream().filter(e -> !rotating.contains(e)).toList(), List.of(shift.get("MORNING")), days, null, true));
            });
        }

        void workflows() {
            for (String type : List.of("REQUISITION", "EXPENSE")) workflows.activate(workflows.starter(type));
        }

        void addItem(String key, String category, String unit, long cost, int quantity, int reorder, boolean batch, int expiresIn) {
            long cat = db.require("Category", "SELECT id FROM product_categories WHERE tenant_id = :tenantId AND supply_type = :c ORDER BY id LIMIT 1", map("c", category)).lng("id");
            long un = db.require("Unit", "SELECT id FROM units WHERE tenant_id = :tenantId AND code = :c", map("c", unit)).lng("id");
            Row p = stores.saveItem(null, new StoreService.ItemForm(null, null, key, null, cat, null, un, BigDecimal.valueOf(cost), BigDecimal.valueOf(reorder), BigDecimal.valueOf(reorder * 2L), null, batch));
            item.put(key, p.lng("id"));
            if (quantity == 0) return;
            stores.opening(new StoreService.OpeningForm(store, List.of(new StoreService.Line(p.lng("id"), BigDecimal.valueOf(quantity), BigDecimal.valueOf(cost), batch ? "DM" + (1000 + item.size()) : null, batch ? today.plusDays(expiresIn) : null)), "Demo opening stock"));
        }

        void stock() {
            addItem("Paracetamol 500mg", "PHARMACEUTICALS", "TAB", 15, 6000, 1000, true, 540);
            addItem("Amoxicillin 500mg", "PHARMACEUTICALS", "CAP", 60, 2400, 500, true, 60);
            addItem("Metformin 500mg", "PHARMACEUTICALS", "TAB", 35, 3000, 600, true, 420);
            addItem("Amlodipine 5mg", "PHARMACEUTICALS", "TAB", 40, 1800, 400, true, 365);
            addItem("Artemether/Lumefantrine 20/120mg", "PHARMACEUTICALS", "TAB", 110, 300, 400, true, 200);
            addItem("Ceftriaxone 1g injection", "PHARMACEUTICALS", "VIAL", 900, 240, 60, true, 300);
            addItem("Insulin 10ml", "PHARMACEUTICALS", "VIAL", 5200, 0, 20, true, 0);
            addItem("Malaria RDT kit", "LAB_REAGENTS", "TEST", 450, 400, 100, true, 25);
            addItem("Glucose test strips", "LAB_REAGENTS", "TEST", 220, 500, 150, true, 180);
            addItem("5ml syringe", "MEDICAL_CONSUMABLES", "PACK", 1800, 90, 20, false, 0);
            addItem("IV giving set", "MEDICAL_CONSUMABLES", "PACK", 2500, 60, 25, false, 0);
            addItem("Examination gloves", "PPE", "PAIR", 60, 3500, 800, false, 0);
            addItem("Surgical face mask", "PPE", "PACK", 1500, 40, 30, false, 0);
            addItem("Liquid disinfectant 5L", "CLEANING", "BTL", 4200, 18, 10, false, 0);
            addItem("Suture kit", "SURGICAL", "PACK", 7500, 35, 10, false, 0);
            addItem("Digital thermometer", "EQUIPMENT", "PACK", 6500, 12, 4, false, 0);
            dispensing.toDepartment(new DispensingService.DepartmentForm(department.get("NURSING"), store, List.of(new DispensingService.IssueLine(item.get("Examination gloves"), new BigDecimal(200), null),
                    new DispensingService.IssueLine(item.get("5ml syringe"), new BigDecimal(5), null)), employee.get("nurse"), "Weekly ward supply"));
            stores.adjust(new StoreService.AdjustForm(store, "DAMAGE", false, List.of(new StoreService.Line(item.get("Liquid disinfectant 5L"), BigDecimal.ONE, null, null, null)), "Container cracked in storage"));
        }

        void patients() {
            String[][] names = {{"Demo Patient Adaeze", "FEMALE", "1978-03-14", "Penicillin"}, {"Demo Patient Babatunde", "MALE", "1962-11-02", null}, {"Demo Patient Chiamaka", "FEMALE", "1990-07-21", null}, {"Demo Patient Danjuma", "MALE", "1985-01-30", null},
                    {"Demo Patient Efe", "MALE", "2001-05-09", null}, {"Demo Patient Fatima", "FEMALE", "1955-12-25", "Sulfa drugs"}, {"Demo Patient Gideon", "MALE", "1971-09-17", null}, {"Demo Patient Hauwa", "FEMALE", "1996-04-03", null}};
            List<Long> ids = new ArrayList<>();
            for (int i = 0; i < names.length; i++) {
                ids.add(patients.save(null, new PatientService.PatientForm(null, names[i][0], names[i][1], LocalDate.parse(names[i][2]), "+234 800 000 " + (2000 + i), "Sample address", null, null, names[i][3], null, false)).lng("id"));
            }
            give(ids.get(0), "Metformin 500mg", 60, 30, "One tablet twice daily", "Patient", "Self", null);
            give(ids.get(1), "Amlodipine 5mg", 30, 30, "One tablet every morning", "Demo Relative Sade", "Daughter", null);
            give(ids.get(2), "Artemether/Lumefantrine 20/120mg", 24, 3, "Four tablets twice daily", "Patient", "Self", null);
            give(ids.get(3), "Paracetamol 500mg", 20, 5, "Two tablets when in pain", "Patient", "Self", null);
            give(ids.get(5), "Amlodipine 5mg", 30, 30, "One tablet every morning", "Patient", "Self", null);
            give(ids.get(1), "Amlodipine 5mg", 10, 10, "One tablet every morning", "Demo Relative Sade", "Daughter", "Travelling for two weeks; tablets left at home");
        }

        void give(long patient, String drug, int quantity, int days, String directions, String receiver, String relation, String early) {
            dispensing.toPatient(new DispensingService.PatientForm(patient, store, List.of(new DispensingService.DrugLine(item.get(drug), BigDecimal.valueOf(quantity), null, days, null, directions, early)), "Dr Demo Afolabi",
                    receiver, relation, null, null));
        }

        long requisition(String who, String dep, String title, String category, String drug, int quantity, long price) {
            return as(who, () -> requisitions.save(null, new RequisitionService.Form(title, category, department.get(dep), store, today.plusDays(14), "Stock is close to its reorder level",
                    List.of(new RequisitionService.Line(item.get(drug), BigDecimal.valueOf(quantity), BigDecimal.valueOf(price), null))))).id();
        }

        long quote(long requisition, long supplier, long price, int days) {
            return as("procurement", () -> {
                long line = db.require("Line", "SELECT id FROM purchase_requisition_lines WHERE tenant_id = :tenantId AND requisition_id = :r", map("r", requisition)).lng("id");
                return requisitions.quote(requisition, new RequisitionService.QuoteForm(supplier, "DEMO-Q", today, today.plusDays(30), days, "30 days", null, List.of(new RequisitionService.QuoteLine(line, BigDecimal.valueOf(price)))));
            });
        }

        void approve(String type, long document, String... who) {
            long id = db.require("Approval", "SELECT id FROM approval_requests WHERE tenant_id = :tenantId AND document_type = :t AND document_id = :d", map("t", type, "d", document)).lng("id");
            for (String w : who) does(w, () -> approvals.act(id, "APPROVE", "Approved"));
        }

        void buying() {
            List<Long> supplier = new ArrayList<>();
            for (String s : List.of("Demo Medical Supplies Ltd", "Sample Pharma Distributors", "Example Laboratory Services", "Placeholder Equipment Co")) {
                supplier.add(as("procurement", () -> parties.saveSupplier(null, new PartyService.SupplierForm(s, "Sales desk", null, "+234 800 000 3000", "Sample address", "Lagos", "Lagos", null, false, 30, null, null, null, "ACTIVE", "Invented for the demo"))).lng("id"));
            }
            // Finished: approved, ordered, part delivered and invoiced.
            long done = requisition("nurse", "NURSING", "Examination gloves for the wards", "MEDICAL_SUPPLIES", "Examination gloves", 2000, 62);
            long cheap = quote(done, supplier.get(0), 58, 5);
            quote(done, supplier.get(1), 64, 3);
            does("procurement", () -> requisitions.choose(done, cheap, null));
            does("nurse", () -> requisitions.submit(done));
            approve("REQUISITION", done, "nursing", "procurement", "admin");
            Row po = db.require("Order", "SELECT o.id, l.id AS line FROM purchase_orders o JOIN purchase_order_lines l ON l.tenant_id = o.tenant_id AND l.order_id = o.id WHERE o.tenant_id = :tenantId AND o.requisition_id = :r", map("r", done));
            does("store", () -> purchases.receive(po.lng("id"), new PurchaseService.ReceiveRequest(null, "DEMO-DN-1", "First delivery", List.of(new PurchaseService.ReceiveLine(po.lng("line"), new BigDecimal(1500), null, null)))));
            does("accounts", () -> purchases.bill(po.lng("id"), new PurchaseService.BillRequest("DEMO-INV-1", null, null, null, List.of(new PurchaseService.BillLine(po.lng("line"), new BigDecimal(1500), null)))));
            // Waiting for the administrator.
            long waiting = requisition("technician", "LAB", "Malaria test kits", "MEDICAL_SUPPLIES", "Malaria RDT kit", 500, 460);
            quote(waiting, supplier.get(2), 455, 7);
            does("technician", () -> requisitions.submit(waiting));
            approve("REQUISITION", waiting, "lab", "procurement");
            // Waiting for the department head.
            long first = requisition("nurse", "NURSING", "Insulin for the diabetic clinic", "PHARMACEUTICALS", "Insulin 10ml", 40, 5300);
            does("nurse", () -> requisitions.submit(first));
            // Returned, and one refused by the administrator.
            long returned = requisition("nurse", "NURSING", "Thermometers", "EQUIPMENT", "Digital thermometer", 30, 6500);
            does("nurse", () -> requisitions.submit(returned));
            does("nursing", () -> approvals.act(approval("REQUISITION", returned), "RETURN", "Twelve are in the store already. Please reduce the quantity."));
            long refused = requisition("technician", "LAB", "Suture kits", "ROUTINE", "Suture kit", 20, 7500);
            does("technician", () -> requisitions.submit(refused));
            approve("REQUISITION", refused, "lab", "procurement");
            does("admin", () -> approvals.act(approval("REQUISITION", refused), "REJECT", "Not needed by the laboratory."));
        }

        long approval(String type, long document) {
            return db.require("Approval", "SELECT id FROM approval_requests WHERE tenant_id = :tenantId AND document_type = :t AND document_id = :d", map("t", type, "d", document)).lng("id");
        }

        void spending() {
            List<Row> accounts = as("nurse", expenses::accounts);
            long first = accounts.getFirst().lng("id"), second = accounts.get(1).lng("id");
            long paid = as("nurse", () -> expenses.submit(null, new ExpenseRequestService.Form("PETTY_CASH", null, first, "Taxi for urgent blood sample", "Demo Taxi", new BigDecimal(6500), today))).id();
            approve("EXPENSE", paid, "nursing", "accounts");
            does("owner", () -> {
                long cash = db.require("Cash", "SELECT id FROM money_accounts WHERE tenant_id = :tenantId AND kind = 'CASH'", map()).lng("id");
                expenses.pay(paid, new ExpenseRequestService.PayForm(cash, null, null));
            });
            long ready = as("technician", () -> expenses.submit(null, new ExpenseRequestService.Form("EXPENSE", null, second, "Calibration of laboratory scale", "Demo Calibration Services", new BigDecimal(48000), today.plusDays(5)))).id();
            approve("EXPENSE", ready, "lab", "accounts");
            does("nurse", () -> expenses.submit(null, new ExpenseRequestService.Form("EXPENSE", null, second, "Repair of ward trolley", null, new BigDecimal(27000), null)));
        }
    }
}
