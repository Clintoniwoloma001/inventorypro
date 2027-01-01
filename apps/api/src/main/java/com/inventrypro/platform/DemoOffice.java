package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.hospital.StoreService;
import com.inventrypro.hospital.care.BloodBankService;
import com.inventrypro.hospital.care.HmoService;
import com.inventrypro.hospital.care.ImmunisationService;
import com.inventrypro.hospital.care.KitchenService;
import com.inventrypro.hospital.management.AssetService;
import com.inventrypro.hospital.management.PayrollService;
import com.inventrypro.hospital.management.WorkspaceService;
import com.inventrypro.hospital.money.PatientBillingService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The rest of the demo hospital: salaries and loans, assets, documents, tasks, blood, vaccines, meals and HMOs. As in {@link DemoClinic},
 * every entry is made by the right person through the service staff use. Names, prices and vaccine dates are samples, not advice.
 */
@Service
@RequiredArgsConstructor
class DemoOffice {
    private static final String DOMAIN = "@demo-hospital.example";
    private static final ZoneId ZONE = ZoneId.of("Africa/Lagos");

    private final TenantDb db;
    private final ActingFor acting;
    private final TransactionTemplate tx;
    private final StaffService staff;
    private final StoreService stores;
    private final PayrollService payroll;
    private final AssetService assets;
    private final WorkspaceService workspace;
    private final BloodBankService blood;
    private final ImmunisationService vaccines;
    private final KitchenService kitchen;
    private final HmoService hmos;
    private final PatientBillingService bills;

    boolean exists() {
        return db.count("SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId AND email = :e", map("e", "kitchen" + DOMAIN)) > 0;
    }

    void fill(long tenant, String password) {
        TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> new Story(tenant, password).run()));
    }

    private static BigDecimal n(long v) {
        return BigDecimal.valueOf(v);
    }

    private final class Story {
        final long tenant;
        final String password;
        final LocalDate today = LocalDate.now(ZONE);
        final Map<String, AuthPrincipal> people = new HashMap<>();
        final Map<String, Long> employee = new HashMap<>(), department = new HashMap<>(), patient = new HashMap<>();
        long branch;

        Story(long tenant, String password) {
            this.tenant = tenant;
            this.password = password;
        }

        <T> T as(String who, Supplier<T> work) {
            return acting.user(people.get(who), work);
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

        void run() {
            db.list("SELECT id, code FROM departments WHERE tenant_id = :tenantId").forEach(r -> department.put(r.str("code"), r.lng("id")));
            Row owner = db.require("Owner", "SELECT id, default_branch_id FROM users WHERE tenant_id = :tenantId AND is_owner ORDER BY id LIMIT 1", map());
            people.put("owner", acting.principal(tenant, owner.lng("id")));
            branch = db.require("Main store", "SELECT branch_id FROM warehouses WHERE tenant_id = :tenantId AND is_default ORDER BY id LIMIT 1", map()).lng("branchId");
            does("owner", () -> {
                person("kitchen", "Mercy Demo-Udo", "Catering Officer", "FACIL", "KITCHEN_STAFF");
                person("bloodbank", "Yusuf Demo-Garba", "Blood Bank Officer", "LAB", "BLOOD_BANK_OFFICER");
                person("hmo", "Ruth Demo-Oni", "HMO Officer", "ACCTS", "HMO_OFFICER");
            });
            db.list("SELECT u.id AS user_id, e.id, split_part(u.email, '@', 1) AS who FROM users u JOIN employees e ON e.tenant_id = u.tenant_id AND e.user_id = u.id WHERE u.tenant_id = :tenantId AND u.email LIKE :d AND NOT u.is_owner AND u.status = 'ACTIVE' AND e.status = 'ACTIVE'", map("d", "%" + DOMAIN)).forEach(r -> {
                employee.put(r.str("who"), r.lng("id"));
                people.put(r.str("who"), acting.principal(tenant, r.lng("userId")));
            });
            db.list("SELECT id, full_name FROM patients WHERE tenant_id = :tenantId AND full_name LIKE 'Demo Patient %' AND status = 'ACTIVE' ORDER BY id").forEach(r -> patient.putIfAbsent(r.str("fullName").substring(13), r.lng("id")));
            expiring();
            pay();
            things();
            papers();
            tasks();
            cover();
            transfusion();
            injections();
            meals();
        }

        void person(String key, String name, String job, String dep, String roleCode) {
            long role = db.require("Role", "SELECT id FROM roles WHERE tenant_id = :tenantId AND code = :c", map("c", roleCode)).lng("id");
            var form = new StaffService.EmployeeForm(name, null, job, department.get(dep), null, branch, null, "FULL_TIME", today.minusDays(300), "+234 800 000 " + (4900 + employee.size()), key + DOMAIN, null, null, null, null, null, null, null);
            long id = staff.create(form, new StaffService.AccountForm(Set.of(role), password));
            employee.put(key, id);
            db.update("UPDATE users SET must_change_password = FALSE WHERE tenant_id = :tenantId AND id = (SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id = :id)", map("id", id));
        }

        /** Last month is paid, this month is waiting for the owner, one loan is being repaid and one is asked for. */
        void pay() {
            does("owner", () -> payroll.settings(new PayrollService.SettingsForm(n(8), n(10), n(20), n(500_000), List.of(new PayrollService.Band(n(800_000), n(0)), new PayrollService.Band(n(3_000_000), n(15)), new PayrollService.Band(null, n(20))), true)));
            LocalDate last = today.withDayOfMonth(1).minusDays(1);
            int back = (int) (today.toEpochDay() - last.toEpochDay());
            Map<String, Long> basic = Map.of("doctor", 180_000L, "pharmacy", 110_000L, "lab", 100_000L, "nurse", 90_000L, "wardnurse", 90_000L, "technician", 70_000L, "frontdesk", 60_000L, "kitchen", 50_000L);
            does("owner", () -> basic.forEach((who, pay) -> {
                long id = employee.get(who);
                String name = db.require("Employee", "SELECT full_name FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", id)).str("fullName");
                payroll.profile(id, new PayrollService.ProfileForm(n(pay), List.of(new PayrollService.Part("Housing", n(pay / 5), true, true), new PayrollService.Part("Transport", n(pay / 10), true, true)), List.of(), n(0), true, true, "Sample Bank", String.format("%010d", 9_000_000_000L + id % 1_000_000), name, "ACTIVE"));
            }));
            at(back + 20, "10:00", () -> {
                DocRef loan = as("nurse", () -> payroll.ask(new PayrollService.LoanForm(null, n(60_000), 6, "School fees")));
                does("owner", () -> {
                    payroll.decide(loan.id(), new PayrollService.DecideForm(true, null, null, null));
                    payroll.payOut(loan.id(), new PayrollService.MoveForm(null, today.minusDays(back + 20L), null));
                });
            });
            at(back, "11:00", () -> {
                DocRef run = as("hr", () -> payroll.prepare(new PayrollService.RunForm(last, branch, List.of(new PayrollService.Change(employee.get("wardnurse"), "Extra night shifts", n(12_000))))));
                does("owner", () -> {
                    payroll.approve(run.id());
                    payroll.paid(run.id(), new PayrollService.PayForm(null, last));
                });
            });
            does("hr", () -> payroll.prepare(new PayrollService.RunForm(today, branch, List.of())));
            does("technician", () -> payroll.ask(new PayrollService.LoanForm(null, n(40_000), 4, "House rent")));
        }

        /** An expired batch and one about to expire, so the warnings have something to show. */
        void expiring() {
            long main = db.require("Main store", "SELECT id FROM warehouses WHERE tenant_id = :tenantId AND is_default ORDER BY id LIMIT 1", map()).lng("id");
            does("owner", () -> stores.opening(new StoreService.OpeningForm(main, List.of(batch("Metformin 500mg", 180, 35, "DM-OLD-1", -12), batch("Artemether/Lumefantrine 20/120mg", 60, 110, "DM-OLD-2", 9)), "Older batches for the demo")));
        }

        StoreService.Line batch(String item, int quantity, int cost, String no, int days) {
            return new StoreService.Line(db.require("Item", "SELECT id FROM products WHERE tenant_id = :tenantId AND name = :n ORDER BY id LIMIT 1", map("n", item)).lng("id"), n(quantity), n(cost), no, today.plusDays(days));
        }

        void things() {
            does("accounts", () -> {
                asset("Ultrasound machine", "MEDICAL", "IMAG", "Scan room", "imaging", "US-DEMO-001", 8_500_000, 84, 420, 180, today.plusDays(9));
                asset("Haematology analyser", "LABORATORY", "LAB", "Main laboratory", "lab", "HA-DEMO-014", 6_200_000, 84, 300, 90, today.minusDays(4));
                asset("Generator, 60 kVA", "POWER", "FACIL", "Power house", null, "GEN-DEMO-60", 9_800_000, 120, 700, 90, today.plusDays(40));
                asset("Ambulance", "VEHICLE", "EMERG", "Car park", "emergency", "AMB-DEMO-1", 14_000_000, 96, 500, 120, today.plusDays(25));
                asset("Operating table", "MEDICAL", "SURG", "Theatre", "theatrenurse", "OT-DEMO-02", 3_400_000, 120, 650, 365, today.plusDays(100));
                asset("Front desk computer", "COMPUTER", "ADMIN", "Reception", "frontdesk", "PC-DEMO-07", 450_000, 48, 200, null, null);
                Row sick = db.require("Asset", "SELECT id FROM assets WHERE tenant_id = :tenantId AND serial_no = 'AMB-DEMO-1'", map());
                assets.status(sick.lng("id"), new AssetService.StatusForm("REPAIR", "Brakes are being changed"));
            });
        }

        void asset(String name, String kind, String dep, String room, String who, String serial, long cost, int months, int age, Integer every, LocalDate service) {
            long used = cost / months * (age / 30);
            assets.add(new AssetService.AssetForm(name, kind, branch, department.get(dep), room, who == null ? null : employee.get(who), serial, null, "Sample Equipment Limited", today.minusDays(age), n(cost), null, months, n(used), every, service, today.plusDays(200), null, "OWNED", null));
        }

        void papers() {
            does("admin", () -> {
                long hands = paper("Hand washing policy", "Policies", "EVERYBODY", null, true, "Wash hands before and after every patient.", "Use alcohol rub where there is no running water.");
                paper("Fire and evacuation plan", "Policies", "EVERYBODY", null, true, "Assembly point: the front car park.", "Ward nurses move patients; security opens both gates.");
                paper("Cash handling procedure", "Accounts", "DEPARTMENT", department.get("ACCTS"), false, "Count the till with a second person at each change of shift.");
                paper("Management meeting notes", "Management", "MANAGERS", null, false, "Sample notes for the demo hospital.");
                workspace.version(hands, "Added the alcohol rub points", "hand-washing-policy.pdf", pdf("Hand washing policy", "Wash hands before and after every patient.", "Alcohol rub points are at each ward door."));
            });
            long hands = db.require("Document", "SELECT id FROM library_documents WHERE tenant_id = :tenantId AND title = 'Hand washing policy'", map()).lng("id");
            for (String who : List.of("doctor", "wardnurse", "lab", "pharmacy")) does(who, () -> workspace.read(hands));
        }

        long paper(String title, String folder, String audience, Long dep, boolean must, String... lines) {
            return workspace.add(new WorkspaceService.DocumentForm(title, folder, "Sample document", audience, dep, must, today.plusDays(180)), title.toLowerCase().replace(' ', '-') + ".pdf", pdf(title, lines));
        }

        /** One page of plain text. */
        byte[] pdf(String title, String... lines) {
            StringBuilder page = new StringBuilder("BT /F1 20 Tf 60 760 Td (" + title + ") Tj /F1 12 Tf 0 -36 Td ");
            for (String l : lines) page.append('(').append(l).append(") Tj 0 -20 Td ");
            page.append("ET");
            String[] parts = {"<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
                    "<< /Length " + page.length() + " >>\nstream\n" + page + "\nendstream", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"};
            StringBuilder out = new StringBuilder("%PDF-1.4\n"), index = new StringBuilder("0000000000 65535 f \n");
            for (int i = 0; i < parts.length; i++) {
                index.append(String.format("%010d 00000 n \n", out.length()));
                out.append(i + 1).append(" 0 obj\n").append(parts[i]).append("\nendobj\n");
            }
            int start = out.length();
            out.append("xref\n0 ").append(parts.length + 1).append('\n').append(index).append("trailer\n<< /Size ").append(parts.length + 1).append(" /Root 1 0 R >>\nstartxref\n").append(start).append("\n%%EOF\n");
            return out.toString().getBytes(StandardCharsets.ISO_8859_1);
        }

        void tasks() {
            at(6, "09:20", () -> does("owner", () -> {
                workspace.give(new WorkspaceService.TaskForm("Renew the laboratory licence", "The present one ends next month.", "HIGH", employee.get("admin"), null, today.minusDays(1)));
                workspace.give(new WorkspaceService.TaskForm("Call the gauze supplier about late deliveries", null, "NORMAL", employee.get("procurement"), null, today.plusDays(2)));
            }));
            at(3, "08:10", () -> does("admin", () -> {
                workspace.give(new WorkspaceService.TaskForm("Check every fire extinguisher", "Write the date on each one.", "NORMAL", null, department.get("FACIL"), today.plusDays(6)));
                long done = workspace.give(new WorkspaceService.TaskForm("Update the doctors' duty list", null, "URGENT", employee.get("frontdesk"), null, today.minusDays(2)));
                does("frontdesk", () -> workspace.status(done, "DONE", "Put up at reception"));
            }));
        }

        /** Two HMOs with agreed prices, patients covered, a claim paid in part and one waiting past its date. */
        void cover() {
            List<Row> prices = db.list("SELECT id, name, kind, price FROM service_prices WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY id");
            long visit = prices.stream().filter(p -> p.str("name").equals("Consultation with a doctor")).findFirst().orElseThrow().lng("id"), bed = prices.stream().filter(p -> p.str("kind").equals("BED")).findFirst().orElseThrow().lng("id");
            long a = as("hmo", () -> hmos.save(null, new HmoService.HmoForm("Demo Health HMO", "DH-204", "+234 800 000 7001", null, 30, "ACTIVE"))), b = as("hmo", () -> hmos.save(null, new HmoService.HmoForm("Sample Care HMO", "SC-88", "+234 800 000 7002", null, 14, "ACTIVE")));
            does("hmo", () -> {
                for (long h : List.of(a, b)) hmos.tariffs(h, new HmoService.TariffForm(prices.stream().map(p -> new HmoService.TariffLine(p.lng("id"), null, p.dec("price").multiply(new BigDecimal(h == a ? "0.85" : "0.9")).setScale(0, java.math.RoundingMode.HALF_UP), true, p.str("kind").equals("PROCEDURE"))).toList()));
                for (String who : List.of("Ifeoma", "Sade", "Tamuno", "Uju")) hmos.cover(patient.get(who), new HmoService.CoverForm(a, "DEMO-" + who.toUpperCase(), "Standard", today.plusDays(150), "ACTIVE"));
                for (String who : List.of("Musa", "Rasheed")) hmos.cover(patient.get(who), new HmoService.CoverForm(b, "DEMO-" + who.toUpperCase(), "Family", today.plusDays(60), "ACTIVE"));
            });
            at(45, "13:00", () -> {
                DocRef one = bill("Uju", a, visit, 1), two = bill("Sade", a, bed, 2);
                DocRef claim = as("hmo", () -> hmos.make(new HmoService.ClaimForm(a, today.minusDays(50), today.minusDays(45))));
                does("hmo", () -> hmos.sent(claim.id(), today.minusDays(45)));
                Clock.earlier(today.minusDays(20).atTime(10, 0).atZone(ZONE).toInstant(), () -> does("hmo", () -> hmos.settle(claim.id(), new HmoService.SettleForm(List.of(new HmoService.Answer(one.id(), bills.get(one.id()).dec("total"), null, false),
                        new HmoService.Answer(two.id(), bills.get(two.id()).dec("total").subtract(n(5_000)), "One day is above the plan's limit", true)), null, "DEMO-HMO-TRF-1"))));
            });
            at(25, "12:00", () -> {
                bill("Musa", b, visit, 1);
                bill("Rasheed", b, visit, 1);
                DocRef late = as("hmo", () -> hmos.make(new HmoService.ClaimForm(b, today.minusDays(25), today.minusDays(25))));
                does("hmo", () -> hmos.sent(late.id(), today.minusDays(25)));
            });
        }

        DocRef bill(String who, long hmo, long service, int times) {
            return as("frontdesk", () -> bills.bill(new PatientBillingService.BillForm(patient.get(who), List.of(new PatientBillingService.BillLine(null, service, null, null, null, n(times), null)), null, null, "HMO", null, null, null, null, null, hmo)));
        }

        void transfusion() {
            long[] units = new long[6];
            String[][] bags = {{"DEMO-BB-1001", "A+", "RED_CELLS"}, {"DEMO-BB-1002", "O+", "RED_CELLS"}, {"DEMO-BB-1003", "O-", "RED_CELLS"}, {"DEMO-BB-1004", "B+", "WHOLE"}, {"DEMO-BB-1005", "A+", "PLASMA"}, {"DEMO-BB-1006", "O+", "WHOLE"}};
            at(5, "09:00", () -> does("bloodbank", () -> {
                for (int i = 0; i < bags.length; i++) units[i] = blood.receive(new BloodBankService.UnitForm(bags[i][0], bags[i][1], bags[i][2], 450, "BLOOD_SERVICE", "Sample Blood Service", null, today.minusDays(12), today.plusDays(i == 3 ? 4 : 20 + i)));
                List<BloodBankService.Test> clear = java.util.stream.Stream.of("HIV", "Hepatitis B", "Hepatitis C", "Syphilis").map(t -> new BloodBankService.Test(t, "Negative", true)).toList();
                for (int i = 0; i < 5; i++) blood.screen(units[i], new BloodBankService.ScreenForm(clear, true));
            }));
            at(2, "10:30", () -> {
                DocRef asked = as("surgeon", () -> blood.ask(new BloodBankService.RequestForm(patient.get("Jide"), "A+", "RED_CELLS", 1, "URGENT", "Low blood count after the operation", null)));
                long issue = as("bloodbank", () -> blood.match(asked.id(), new BloodBankService.MatchForm(units[0], true, null)));
                does("bloodbank", () -> blood.handOver(issue, "Comfort Demo-Bassey"));
                does("wardnurse", () -> blood.start(issue, new BloodBankService.GiveForm(employee.get("nightnurse"))));
                Clock.earlier(today.minusDays(2).atTime(13, 40).atZone(ZONE).toInstant(), () -> does("wardnurse", () -> blood.end(issue, new BloodBankService.EndForm(null))));
            });
            does("doctor", () -> blood.ask(new BloodBankService.RequestForm(patient.get("Ladi"), "O-", "RED_CELLS", 2, "ROUTINE", "To be ready before the operation", null)));
        }

        void injections() {
            does("admin", () -> {
                Object[][] doses = {{"BCG", "At birth", 0}, {"Pentavalent", "First dose", 42}, {"Pentavalent", "Second dose", 70}, {"Pentavalent", "Third dose", 98}, {"Measles", "First dose", 270}, {"Measles", "Second dose", 456}};
                for (Object[] d : doses) vaccines.saveDose(null, new ImmunisationService.DoseForm((String) d[0], (String) d[1], (Integer) d[2], 28, null, "Sample schedule. Replace it with the one you follow", "ACTIVE"));
            });
            long zara = patient.get("Zara");
            LocalDate born = db.require("Patient", "SELECT date_of_birth FROM patients WHERE tenant_id = :tenantId AND id = :id", map("id", zara)).date("dateOfBirth");
            does("wardnurse", () -> db.list("SELECT id, vaccine, due_days FROM vaccine_schedule WHERE tenant_id = :tenantId ORDER BY due_days").forEach(s -> {
                if (s.integer("dueDays") < 400) vaccines.give(new ImmunisationService.GivenForm(zara, s.lng("id"), null, null, born.plusDays(s.integer("dueDays") + 2L), true, "Sample Health Centre", null, null, null, null, null, null));
            }));
        }

        void meals() {
            long[] dish = new long[5];
            does("kitchen", () -> {
                String[][] menu = {{"Pap and bean cake", "BREAKFAST", "Ordinary, soft", "Maize, beans, palm oil"}, {"Rice, stew and fish", "LUNCH", "Ordinary", "Rice, tomato, fish"}, {"Unripe plantain and vegetables", "LUNCH", "Diabetic, low salt", "Plantain, spinach"}, {"Yam porridge", "DINNER", "Ordinary, soft", "Yam, palm oil, crayfish"}, {"Fruit cup", "SNACK", "All diets", "Pawpaw, banana"}};
                for (int i = 0; i < menu.length; i++) dish[i] = kitchen.dish(null, new KitchenService.DishForm(menu[i][0], menu[i][1], menu[i][2], menu[i][3], "ACTIVE"));
            });
            List<Row> in = db.list("SELECT a.id, a.patient_id, p.full_name FROM admissions a JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id WHERE a.tenant_id = :tenantId AND a.status = 'ADMITTED' ORDER BY a.id");
            if (in.isEmpty()) return;
            does("wardnurse", () -> {
                for (Row a : in) {
                    boolean fasting = a.str("fullName").endsWith("Kemi");
                    kitchen.diet(new KitchenService.DietForm(a.lng("patientId"), fasting ? "Nothing until after the operation" : a.str("fullName").endsWith("Ifeoma") ? "Low salt" : "Ordinary", fasting ? "Ask the ward before serving" : null, fasting));
                }
            });
            List<Long> eat = in.stream().filter(a -> !a.str("fullName").endsWith("Kemi")).map(a -> a.lng("id")).toList();
            if (eat.isEmpty()) return;
            does("kitchen", () -> {
                kitchen.plan(new KitchenService.MealForm(eat, today, "BREAKFAST", dish[0], null));
                kitchen.served(new KitchenService.ServedForm(db.list("SELECT id FROM patient_meals WHERE tenant_id = :tenantId AND meal = 'BREAKFAST' AND meal_on = :d", map("d", today)).stream().map(r -> r.lng("id")).toList(), "SERVED", null));
                kitchen.plan(new KitchenService.MealForm(eat, today, "LUNCH", dish[1], null));
            });
        }
    }
}
