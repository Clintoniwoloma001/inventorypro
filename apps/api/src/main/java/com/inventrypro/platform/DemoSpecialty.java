package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.LatenessService;
import com.inventrypro.hospital.PatientService;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.hospital.management.PayrollService;
import com.inventrypro.hospital.specialty.Entries;
import com.inventrypro.hospital.specialty.FertilityService;
import com.inventrypro.hospital.specialty.MaternityService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.time.Duration;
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
 * Lateness penalties, maternity and fertility in the demo hospital. As in {@link DemoClinic}, every entry is made by the right person
 * through the service staff use. The patients are invented and the findings are samples, not guidance.
 */
@Service
@RequiredArgsConstructor
class DemoSpecialty {
    private static final String DOMAIN = "@demo-hospital.example";
    private static final ZoneId ZONE = ZoneId.of("Africa/Lagos");

    private final TenantDb db;
    private final ActingFor acting;
    private final TransactionTemplate tx;
    private final StaffService staff;
    private final PatientService patients;
    private final LatenessService lateness;
    private final PayrollService payroll;
    private final MaternityService maternity;
    private final FertilityService fertility;

    boolean exists() {
        return db.count("SELECT COUNT(*) FROM users WHERE tenant_id = :tenantId AND email = :e", map("e", "midwife" + DOMAIN)) > 0;
    }

    void fill(long tenant, String password) {
        TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> new Story(tenant, password).run()));
    }

    private final class Story {
        final long tenant;
        final String password;
        final LocalDate today = LocalDate.now(ZONE);
        final Map<String, AuthPrincipal> people = new HashMap<>();
        final Map<String, Long> employee = new HashMap<>(), department = new HashMap<>();
        long branch;
        int phone = 5600;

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

        void at(int daysAgo, String time, String who, Runnable work) {
            Clock.earlier(today.minusDays(daysAgo).atTime(LocalTime.parse(time)).atZone(ZONE).toInstant(), () -> does(who, work));
        }

        void minutesAgo(int minutes, String who, Runnable work) {
            Clock.earlier(Clock.now().minus(Duration.ofMinutes(minutes)), () -> does(who, work));
        }

        void run() {
            db.list("SELECT id, code FROM departments WHERE tenant_id = :tenantId").forEach(r -> department.put(r.str("code"), r.lng("id")));
            Row owner = db.require("Owner", "SELECT id FROM users WHERE tenant_id = :tenantId AND is_owner ORDER BY id LIMIT 1", map());
            people.put("owner", acting.principal(tenant, owner.lng("id")));
            branch = db.require("Main store", "SELECT branch_id FROM warehouses WHERE tenant_id = :tenantId AND is_default ORDER BY id LIMIT 1", map()).lng("branchId");
            does("owner", () -> {
                person("midwife", "Ladi Demo-Bassey", "Senior Midwife", "NURSING", "MIDWIFE");
                person("fertility", "Ebele Demo-Nnamdi", "Fertility Doctor", "SURG", "DOCTOR");
                person("embryologist", "Chika Demo-Okeke", "Embryologist", "LAB", "EMBRYOLOGIST");
            });
            db.list("SELECT u.id AS user_id, e.id, split_part(u.email, '@', 1) AS who FROM users u JOIN employees e ON e.tenant_id = u.tenant_id AND e.user_id = u.id WHERE u.tenant_id = :tenantId AND u.email LIKE :d AND NOT u.is_owner AND u.status = 'ACTIVE' AND e.status = 'ACTIVE'", map("d", "%" + DOMAIN)).forEach(r -> {
                employee.put(r.str("who"), r.lng("id"));
                people.put(r.str("who"), acting.principal(tenant, r.lng("userId")));
            });
            late();
            pregnancies();
            gynaecology();
            couples();
        }

        void person(String key, String name, String job, String dep, String roleCode) {
            long role = db.require("Role", "SELECT id FROM roles WHERE tenant_id = :tenantId AND code = :c", map("c", roleCode)).lng("id");
            long id = staff.create(new StaffService.EmployeeForm(name, null, job, department.get(dep), null, branch, null, "FULL_TIME", today.minusDays(400), "+234 800 000 " + (4800 + employee.size()), key + DOMAIN, null, null, null, null, null, null, null), new StaffService.AccountForm(Set.of(role), password));
            employee.put(key, id);
            db.update("UPDATE users SET must_change_password = FALSE WHERE tenant_id = :tenantId AND id = (SELECT user_id FROM employees WHERE tenant_id = :tenantId AND id = :id)", map("id", id));
        }

        // -------------------------------------------------------------- lateness

        /** Cash after three times late for everybody, a day of leave for one nurse, and this month's payroll made again so that it shows. */
        void late() {
            LocalDate since = today.withDayOfMonth(1).minusMonths(1);
            for (String who : List.of("technician", "nurse")) oftenLate(employee.get(who));
            long annual = db.require("Leave", "SELECT id FROM leave_types WHERE tenant_id = :tenantId AND code = 'ANNUAL'", map()).lng("id");
            at((int) (today.toEpochDay() - since.toEpochDay()), "08:00", "owner", () -> {
                lateness.set(new LatenessService.RuleForm("Late coming", "EVERYBODY", null, "CASH", 3, 5, BigDecimal.valueOf(1000), 1, null, null, since));
                lateness.set(new LatenessService.RuleForm("Agreed with ward staff", "CHOSEN", List.of(employee.get("nurse")), "LEAVE", 3, 5, null, 1, 1, List.of(annual), since));
            });
            does("owner", () -> db.list("SELECT DISTINCT employee_id, CAST(date_trunc('month', work_date) AS date) AS month FROM attendance_records WHERE tenant_id = :tenantId AND minutes_late > 0 AND work_date >= :since ORDER BY employee_id, month", map("since", since)).forEach(r -> lateness.count(r.lng("employeeId"), r.date("month"))));
            db.one("SELECT id FROM payroll_runs WHERE tenant_id = :tenantId AND status = 'DRAFT' AND month = :m ORDER BY id DESC LIMIT 1", map("m", today.withDayOfMonth(1))).ifPresent(r -> does("hr", () -> {
                payroll.cancel(r.lng("id"), "Prepared again with the lateness penalties");
                payroll.prepare(new PayrollService.RunForm(today, branch, List.of()));
            }));
        }

        /** Makes up to six of a person's past days late, all in the month that has most of them, so the allowance is passed. */
        void oftenLate(long id) {
            db.update("""
                    UPDATE attendance_records r SET minutes_late = 14, clock_in_at = r.clock_in_at + make_interval(mins => 14 - r.minutes_late), minutes_worked = GREATEST(0, r.minutes_worked - (14 - r.minutes_late)), updated_at = :now
                     WHERE r.tenant_id = :tenantId AND r.status = 'COMPLETE' AND r.minutes_late < 14 AND r.id IN (
                       SELECT x.id FROM attendance_records x WHERE x.tenant_id = :tenantId AND x.employee_id = :e AND x.status = 'COMPLETE' AND x.work_date < :today
                          AND date_trunc('month', x.work_date) = (SELECT date_trunc('month', y.work_date) FROM attendance_records y WHERE y.tenant_id = :tenantId AND y.employee_id = :e AND y.status = 'COMPLETE' AND y.work_date < :today GROUP BY 1 ORDER BY COUNT(*) DESC, 1 DESC LIMIT 1)
                        ORDER BY x.work_date DESC LIMIT 6)""", map("e", id, "today", today, "now", Clock.now()));
        }

        // -------------------------------------------------------------- maternity

        long register(String by, String name, String sex, String born) {
            return as(by, () -> patients.save(null, new PatientService.PatientForm(null, name, sex, LocalDate.parse(born), "+234 800 000 " + phone++, "Sample address", "Demo Relative", "+234 800 000 " + phone++, null, null, true, null, "Lagos", "Nigeria", "Demo Relative", "+234 800 000 " + phone++, "Family", "Family", null, null, null, "SMS")).lng("id"));
        }

        Entries.EntryForm entry(String kind, LocalDate next, String witness, Object... data) {
            return new Entries.EntryForm(kind, null, map(data), next, witness == null ? null : employee.get(witness));
        }

        /** Booked by the doctor and looked after by the midwife. */
        long pregnant(String name, String born, int weeks, int days, int bookedDaysAgo, Integer times, Integer births, String risk) {
            long[] id = new long[1];
            at(bookedDaysAgo, "09:30", "fertility", () -> {
                long mother = register("fertility", name, "FEMALE", born);
                id[0] = maternity.book(new MaternityService.PregnancyForm(mother, null, employee.get("midwife"), today.minusDays(weeks * 7L + days), null, null, times, births, null, risk == null ? "NORMAL" : "HIGH", risk, null, null)).id();
            });
            return id[0];
        }

        void visit(long pregnancy, int daysAgo, LocalDate next, int upper, int lower, double weight, int womb, int heart, String urine, String plan) {
            at(daysAgo, "10:15", "midwife", () -> maternity.add(pregnancy, entry("ANTENATAL", next, null, "systolic", upper, "diastolic", lower, "weight", weight, "fundal", womb, "fetalHeart", heart, "presentation", "Head", "movements", "Felt", "protein", urine, "glucose", "Negative", "swelling", "None", "plan", plan)));
        }

        void pregnancies() {
            long steady = pregnant("Demo Mother Adaora", "1994-06-11", 30, 3, 105, 2, 1, null);
            at(103, "11:00", "fertility", () -> maternity.add(steady, entry("OBSTETRIC_SCAN", null, null, "babies", 1, "weeks", 15, "days", 5, "fetalHeart", 152, "placenta", "Upper, at the back", "liquor", "Normal", "report", "One live baby. Size agrees with the dates.")));
            visit(steady, 84, today.minusDays(56), 112, 70, 66.5, 18, 148, "Negative", "Continue routine visits.");
            visit(steady, 56, today.minusDays(28), 114, 72, 68.2, 22, 146, "Negative", "Continue routine visits.");
            visit(steady, 28, today.minusDays(7), 116, 72, 70.1, 26, 144, "Negative", "Come back in three weeks.");
            visit(steady, 7, today.plusDays(7), 118, 74, 71.6, 29, 142, "Negative", "Birth plan discussed. Come back in two weeks.");

            long watched = pregnant("Demo Mother Bimpe", "1987-02-27", 24, 1, 70, 4, 3, "Raised blood pressure in the last pregnancy");
            visit(watched, 42, today.minusDays(21), 128, 82, 81.0, 18, 150, "Negative", "See the doctor at each visit.");
            visit(watched, 21, today.minusDays(2), 138, 88, 82.4, 21, 148, "Trace", "Doctor told. Return sooner if headache or swelling.");

            long labour = pregnant("Demo Mother Chioma", "1997-09-03", 39, 4, 150, 1, 0, null);
            visit(labour, 30, today.minusDays(9), 116, 74, 69.0, 34, 140, "Negative", "Signs of labour explained.");
            visit(labour, 9, null, 118, 76, 70.4, 37, 138, "Negative", "Come in when labour starts.");
            minutesAgo(600, "midwife", () -> maternity.add(labour, entry("LABOUR_START", null, null, "onset", "By itself", "membranes", "Whole", "presentation", "Head")));
            int[][] checks = {{590, 4, 4, 2, 136}, {450, 5, 3, 3, 140}, {300, 6, 3, 3, 138}, {180, 8, 2, 4, 134}, {45, 9, 1, 4, 132}};
            for (int[] c : checks) minutesAgo(c[0], "midwife", () -> maternity.add(labour, entry("LABOUR_CHECK", null, null, "dilation", c[1], "descent", c[2], "contractions", c[3], "lasting", 35, "fetalHeart", c[4], "liquor", c[1] > 5 ? "Clear" : "Membranes whole", "moulding", "None", "systolic", 120, "diastolic", 76, "pulse", 84, "temperature", 36.8)));

            long delivered = pregnant("Demo Mother Dupe", "1991-12-19", 39, 6, 160, 3, 2, null);
            visit(delivered, 20, today.minusDays(6), 114, 70, 74.5, 36, 142, "Negative", "All well.");
            at(3, "04:10", "midwife", () -> maternity.add(delivered, entry("LABOUR_START", null, null, "onset", "By itself", "membranes", "Broken")));
            at(3, "08:40", "midwife", () -> maternity.add(delivered, entry("LABOUR_CHECK", null, null, "dilation", 8, "descent", 1, "contractions", 4, "fetalHeart", 139, "liquor", "Clear")));
            at(3, "11:20", "midwife", () -> {
                maternity.birth(delivered, new MaternityService.BirthForm(map("mode", "Normal birth", "placenta", "Complete", "bloodLoss", 250, "perineum", "Whole", "attendants", "Senior midwife and ward nurse"),
                        List.of(new MaternityService.Baby(Clock.now().minus(Duration.ofMinutes(25)), "FEMALE", "LIVE", 3150, new BigDecimal("49"), new BigDecimal("34"), 8, 9, 10, "Cried at once."))));
                maternity.register(db.require("Baby", "SELECT id FROM newborns WHERE tenant_id = :tenantId AND pregnancy_id = :g ORDER BY id LIMIT 1", map("g", delivered)).lng("id"), "Demo Baby Dupe");
            });
            at(2, "09:00", "midwife", () -> {
                maternity.add(delivered, entry("POSTNATAL_MOTHER", today.plusDays(4), null, "systolic", 116, "diastolic", 72, "pulse", 80, "temperature", 36.7, "womb", "Firm", "bleeding", "Normal", "breasts", "Comfortable", "feeding", "Breastfeeding well"));
                maternity.add(delivered, entry("POSTNATAL_BABY", null, null, "baby", 1, "weight", 3080, "temperature", 36.9, "breathing", 44, "feeding", "Breast", "cord", "Clean", "skin", "Normal", "passedUrine", true, "passedStool", true));
            });
        }

        void gynaecology() {
            long[] id = new long[1];
            at(75, "12:00", "fertility", () -> {
                id[0] = register("fertility", "Demo Patient Efua", "FEMALE", "1985-05-30");
                maternity.gynae(id[0], entry("GYNAE_HISTORY", null, null, "firstPeriod", 13, "cycle", 28, "bleeding", 5, "regular", "Regular", "pain", "Mild", "flow", "Heavy", "pregnancies", 3, "births", 3, "contraception", "None"));
                maternity.gynae(id[0], entry("CONTRACEPTION", today.plusDays(15), null, "action", "Started", "method", "Injection, every three months", "batch", "INJ-DEMO-3", "note", "Choices explained."));
            });
            at(40, "13:20", "fertility", () -> {
                maternity.gynae(id[0], entry("GYNAE_SCAN", null, null, "route", "Through the vagina", "womb", "Bulky, one fibroid of 3 cm", "endometrium", 7, "rightOvary", "Normal", "leftOvary", "Normal", "report", "One small fibroid in the wall of the womb."));
                maternity.gynae(id[0], entry("CERVICAL_SCREEN", today.minusDays(5), null, "test", "Smear", "result", "Waiting for the laboratory", "plan", "Come back for the result."));
            });
        }

        // -------------------------------------------------------------- fertility

        long couple(int daysAgo, String wife, String born, String husband, String hisBirth, String kind, int months, String causes) {
            long[] id = new long[1];
            at(daysAgo, "09:00", "fertility", () -> {
                long her = register("fertility", wife, "FEMALE", born), him = register("fertility", husband, "MALE", hisBirth);
                id[0] = fertility.create(new FertilityService.FileForm(her, him, null, employee.get("fertility"), kind, months, causes, null)).id();
            });
            return id[0];
        }

        void semen(long file, int daysAgo, double volume, int count, int moving) {
            at(daysAgo, "10:30", "embryologist", () -> fertility.test(file, entry("SEMEN", null, null, "abstinence", "3", "volume", volume, "count", count, "motility", moving, "progressive", moving - 12, "normal", 4), true));
        }

        long cycle(long file, int daysAgo, String kind, String plan) {
            long[] id = new long[1];
            at(daysAgo, "09:20", "fertility", () -> {
                id[0] = fertility.start(file, new FertilityService.CycleForm(kind, "OWN", "PARTNER", null, plan, today.minusDays(daysAgo)));
                fertility.consent(id[0], new FertilityService.ConsentForm(today.minusDays(daysAgo), "Both signed. The paper is in the file."));
            });
            return id[0];
        }

        void scan(long cycle, int daysAgo, LocalDate next, String right, String left, double lining) {
            at(daysAgo, "08:15", "fertility", () -> fertility.add(cycle, entry("FOLLICLE_SCAN", next, null, "right", right, "left", left, "endometrium", lining)));
        }

        /** From the trigger to the embryos, as far as the laboratory list. */
        List<Long> laboratory(long cycle, int collected, int eggs, int treated, int fertilised, String method) {
            at(collected + 2, "21:00", "fertility", () -> fertility.add(cycle, entry("TRIGGER", today.minusDays(collected), null, "medicine", "As written on the treatment sheet")));
            at(collected, "08:30", "fertility", () -> fertility.add(cycle, entry("EGG_COLLECTION", null, "embryologist", "follicles", eggs + 2, "eggs", eggs, "anaesthesia", "Sedation")));
            at(collected - 1, "09:10", "embryologist", () -> {
                fertility.add(cycle, entry("FERTILISATION", null, "nurse", "method", method, "mature", treated, "treated", treated, "fertilised", fertilised));
                fertility.embryos(cycle, new FertilityService.EmbryosForm(fertilised, today.minusDays(collected)));
            });
            return db.list("SELECT id FROM embryos WHERE tenant_id = :tenantId AND cycle_id = :c ORDER BY id", map("c", cycle)).stream().map(r -> r.lng("id")).toList();
        }

        void embryo(long id, int daysAgo, String action, String stage, String grade, String note, String position, LocalDate until) {
            at(daysAgo, "11:45", "embryologist", () -> fertility.embryo(id, new FertilityService.EmbryoForm(action, null, stage, grade, note, "CHECKED".equals(action) ? null : employee.get("nurse"), position == null ? null : new FertilityService.Place("A", "2", position), until)));
        }

        void couples() {
            long done = couple(200, "Demo Wife Funmi", "1990-03-08", "Demo Husband Gbenga", "1986-10-21", "PRIMARY", 48, "Blocked tubes");
            semen(done, 190, 3.1, 42, 55);
            long first = cycle(done, 118, "IVF", "First cycle. Transfer one embryo and freeze the rest.");
            scan(first, 110, today.minusDays(106), "12, 11, 10, 9", "13, 11, 9", 6.8);
            scan(first, 104, null, "19, 18, 17, 15", "20, 17, 16", 9.6);
            List<Long> e = laboratory(first, 100, 9, 8, 5, "IVF");
            embryo(e.get(0), 95, "CHECKED", "Blastocyst", "4AA", null, null, null);
            at(95, "13:00", "fertility", () -> fertility.transfer(first, new FertilityService.TransferForm(entry("TRANSFER", today.minusDays(84), "embryologist", "endometrium", 10.2, "ease", "Easy"), List.of(e.get(0)))));
            embryo(e.get(1), 94, "FROZEN", "Blastocyst", "4AB", null, "11", today.plusDays(26));
            embryo(e.get(2), 94, "FROZEN", "Blastocyst", "3BB", null, "12", today.plusDays(26));
            for (int i = 3; i < 5; i++) embryo(e.get(i), 94, "DISCARDED", null, null, "Stopped growing", null, null);
            at(84, "10:00", "fertility", () -> {
                fertility.add(first, entry("PREGNANCY_TEST", null, null, "result", "Positive", "hcg", 412));
                fertility.finish(first, new FertilityService.CloseForm("PREGNANT", null));
            });
            at(70, "09:40", "fertility", () -> maternity.book(new MaternityService.PregnancyForm(db.require("File", "SELECT patient_id FROM fertility_files WHERE tenant_id = :tenantId AND id = :id", map("id", done)).lng("patientId"), first, employee.get("midwife"), null, null, null, 1, 0, null, "NORMAL", null, null, "Demo Husband Gbenga")));

            long now = couple(60, "Demo Wife Hauwa", "1988-08-14", "Demo Husband Ikenna", "1984-01-05", "SECONDARY", 30, "Low sperm count");
            semen(now, 55, 2.2, 6, 24);
            long icsi = cycle(now, 18, "ICSI", "Transfer on the fifth day if the lining is good.");
            scan(icsi, 12, today.minusDays(8), "11, 10, 9", "12, 10", 6.2);
            scan(icsi, 8, today.minusDays(6), "16, 15, 13", "17, 14", 8.4);
            scan(icsi, 6, null, "19, 18, 16", "20, 17", 9.8);
            List<Long> g = laboratory(icsi, 4, 7, 6, 4, "ICSI");
            embryo(g.get(0), 1, "CHECKED", "8 cells", "1", null, null, null);
            embryo(g.get(1), 1, "CHECKED", "8 cells", "2", null, null, null);
            embryo(g.get(2), 1, "CHECKED", "6 cells", "2", null, null, null);
            embryo(g.get(3), 1, "DISCARDED", null, null, "Stopped growing", null, null);
            at(5, "15:00", "embryologist", () -> fertility.freeze(now, new FertilityService.FreezeForm("SPERM", true, "IK-1", 3, new FertilityService.Place("B", "1", "04"), today.plusDays(360), employee.get("nurse"))));

            long early = couple(25, "Demo Wife Jumoke", "1995-11-02", "Demo Husband Kola", "1991-04-17", "PRIMARY", 20, "Irregular periods");
            semen(early, 20, 2.8, 38, 48);
            long iui = cycle(early, 9, "IUI", "Insemination when the leading follicle is ready.");
            scan(iui, 2, today.plusDays(1), "14, 9", "10", 7.1);
        }
    }
}
