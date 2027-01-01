package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Lateness penalties through to the payslip and the accounts, and maternity, gynaecology and fertility care. */
class SpecialtyTest extends HospitalTest {
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private void refused(Res r, String code) {
        assertThat(r.code()).as(String.valueOf(r.body())).isEqualTo(code);
    }

    private void same(BigDecimal a, String b) {
        assertThat(a).isEqualByComparingTo(b);
    }

    private BigDecimal balance(Hospital h, String key) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_lines l JOIN accounts a ON a.tenant_id = l.tenant_id AND a.id = l.account_id WHERE l.tenant_id = :t AND a.system_key = :k", Map.of("t", h.id, "k", key), BigDecimal.class);
    }

    private long late(Hospital h, String who, int n, int minutes) {
        return jdbc.queryForObject("INSERT INTO attendance_records (tenant_id, employee_id, work_date, clock_in_at, clock_out_at, minutes_late, minutes_early, minutes_worked, status, created_at, updated_at) VALUES (:t, :e, :d, (now() AT TIME ZONE 'UTC') - make_interval(mins => :ago), (now() AT TIME ZONE 'UTC') - make_interval(mins => :ago - 1), :m, 0, 1, 'COMPLETE', now(), now()) RETURNING id",
                Map.of("t", h.id, "e", h.employee.get(who), "d", TODAY, "ago", 200 - n * 5, "m", minutes), Long.class);
    }

    private JsonNode penalties(Hospital h) throws Exception {
        return ok(h.get("owner", "/attendance/lateness/penalties?from=" + TODAY.withDayOfMonth(1) + "&to=" + TODAY));
    }

    private Map<String, Object> rule(Object... more) {
        Map<String, Object> f = m("name", "Late coming", "appliesTo", "EVERYBODY", "method", "CASH", "freeTimes", 3, "amount", 1000, "startsOn", TODAY.withDayOfMonth(1).toString());
        f.putAll(m(more));
        return f;
    }

    @Test
    void lateness_is_taken_from_pay_and_given_back() throws Exception {
        Hospital h = hospital();
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        h.hire("hr", "OFFICE", "HR_OFFICER");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("porter", "WARD", "HOSPITAL_EMPLOYEE");
        long nurse = h.employee.get("nurse");
        long[] came = new long[6];
        for (int i = 0; i < 6; i++) came[i] = late(h, "nurse", i, 10 + i);
        for (int i = 0; i < 5; i++) late(h, "porter", i, 20);

        // Only the owner and the administrator decide. HR keeps attendance but may only read this.
        refused(h.post("hr", "/attendance/lateness/rules", rule()), "OWNER_OR_ADMINISTRATOR");
        assertStatus(h.post("nurse", "/attendance/lateness/rules", rule()), 403);
        refused(h.post("admin", "/attendance/lateness/rules", rule("startsOn", TODAY.withDayOfMonth(1).minusDays(1).toString())), "TOO_EARLY");
        refused(h.post("admin", "/attendance/lateness/rules", rule("appliesTo", "CHOSEN", "employeeIds", List.of(h.employee.get("admin")), "method", "NONE", "amount", null)), "OWN_RECORD");
        ok(h.post("admin", "/attendance/lateness/rules", rule()));
        ok(h.post("owner", "/attendance/lateness/rules", rule("name", "Porter agreed hours", "appliesTo", "CHOSEN", "employeeIds", List.of(h.employee.get("porter")), "method", "NONE", "amount", null)));
        assertThat(ok(h.get("hr", "/attendance/lateness/rules")).path("mayDecide").asBoolean()).isFalse();
        JsonNode p = penalties(h);
        assertThat(p.path("rows").findValuesAsText("status").stream().filter("ACTIVE"::equals).count()).as("the fourth, fifth and sixth, the porter being excused").isEqualTo(3);
        same(p.path("cash").decimalValue(), "3000");
        assertThat(ok(h.get("nurse", "/attendance/lateness/mine")).path("timesLate").asInt()).isEqualTo(6);

        ok(h.put("owner", "/payroll/people/" + nurse, m("basic", 50000, "allowances", List.of(), "deductions", List.of(m("name", "Cooperative", "amount", 5000)), "pension", false, "taxed", false, "status", "ACTIVE")));
        ok(h.put("owner", "/payroll/settings", m("pensionEmployeePercent", 8, "pensionEmployerPercent", 10, "rentReliefPercent", 20, "rentReliefCap", 500000, "taxBands", ok(h.get("owner", "/payroll/settings")).path("taxBands"), "confirmed", true)));
        Map<String, Object> month = m("month", TODAY.withDayOfMonth(1).toString(), "branchId", h.branch);
        long run = h.made(h.post("hr", "/payroll/runs", month));
        JsonNode l = ok(h.get("hr", "/payroll/runs/" + run)).path("lines").path(0);
        same(l.path("net").decimalValue(), "42000");
        same(l.path("lateness").decimalValue(), "3000");
        assertThat(l.path("deductions").path(1).path("name").asText()).startsWith("Lateness, 3 times in ");

        // Waived after it was prepared: the payroll must be made again, and then takes two.
        long first = 0;
        for (JsonNode x : p.path("rows")) if (first == 0 && "ACTIVE".equals(x.path("status").asText())) first = x.path("id").asLong();
        refused(h.post("hr", "/attendance/lateness/penalties/" + first + "/waive", m("reason", "Bus strike")), "OWNER_OR_ADMINISTRATOR");
        ok(h.post("admin", "/attendance/lateness/penalties/" + first + "/waive", m("reason", "Bus strike")));
        refused(h.post("admin", "/attendance/lateness/penalties/" + first + "/waive", m("reason", "Bus strike")), "ALREADY_ENDED");
        refused(h.post("owner", "/payroll/runs/" + run + "/approve", null), "LATENESS_CHANGED");
        ok(h.post("hr", "/payroll/runs/" + run + "/cancel", m("reason", "One was waived")));
        run = h.made(h.post("hr", "/payroll/runs", month));
        ok(h.post("owner", "/payroll/runs/" + run + "/approve", null));
        // 50,000 earned, 2,000 kept by the hospital: 48,000 of salaries, 5,000 owed to the cooperative, 43,000 to the nurse.
        same(balance(h, "SALARIES"), "48000");
        same(balance(h, "PAYROLL_DEDUCTIONS"), "-5000");
        same(balance(h, "SALARIES_PAYABLE"), "-43000");
        ok(h.post("hr", "/payroll/runs/" + run + "/paid", m("paidOn", TODAY.toString())));
        long slip = ok(h.get("nurse", "/my-pay")).path("slips").path(0).path("id").asLong();
        assertThat(h.get("nurse", "/payslips/" + slip + ".pdf").raw().getResponse().getContentAsByteArray()).startsWith("%PDF-".getBytes());

        // The first lateness is corrected, so one fewer is over the three allowed. It was paid for, and comes back next month.
        long c = h.made(h.post("nurse", "/attendance/corrections", m("recordId", came[0], "clockIn", Instant.now().minusSeconds(12000).toString(), "clockOut", Instant.now().minusSeconds(11000).toString(), "reason", "The gate phone was wrong")));
        ok(h.post("hr", "/attendance/corrections/" + c + "/decision", m("approve", true)));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lateness_penalties WHERE tenant_id = :t AND status = 'CORRECTED' AND run_id = :r", Map.of("t", h.id, "r", run), Long.class)).isEqualTo(1);
        jdbc.update("UPDATE payroll_runs SET month = month - INTERVAL '1 month' WHERE id = :r", Map.of("r", run));
        long next = h.made(h.post("hr", "/payroll/runs", month));
        l = ok(h.get("hr", "/payroll/runs/" + next)).path("lines").path(0);
        assertThat(l.path("allowances").path(0).path("name").asText()).startsWith("Lateness deduction returned, 1 time in ");
        same(l.path("net").decimalValue(), "46000");
        // Cancelled, it has given nothing back, so the next one does.
        ok(h.post("hr", "/payroll/runs/" + next + "/cancel", m("reason", "Try again")));
        next = h.made(h.post("hr", "/payroll/runs", month));
        same(ok(h.get("hr", "/payroll/runs/" + next)).path("lines").path(0).path("net").decimalValue(), "46000");
        assertThatThrownBy(() -> jdbc.update("UPDATE lateness_rules SET amount = 1 WHERE tenant_id = :t AND method = 'CASH'", Map.of("t", h.id))).hasMessageContaining("cannot be changed");
    }

    private int left(Hospital h, String who, String code) throws Exception {
        for (JsonNode b : ok(h.get("owner", "/leave/balances?year=" + TODAY.getYear() + "&employeeId=" + h.employee.get(who)))) if (code.equals(b.path("code").asText())) return b.path("remaining").asInt();
        throw new AssertionError(code);
    }

    @Test
    void lateness_is_taken_from_leave() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "NURSE");
        long casual = jdbc.queryForObject("SELECT id FROM leave_types WHERE tenant_id = :t AND code = 'COMPASSIONATE'", Map.of("t", h.id), Long.class), annual = jdbc.queryForObject("SELECT id FROM leave_types WHERE tenant_id = :t AND code = 'ANNUAL'", Map.of("t", h.id), Long.class), study = jdbc.queryForObject("SELECT id FROM leave_types WHERE tenant_id = :t AND code = 'STUDY'", Map.of("t", h.id), Long.class);
        int c0 = left(h, "nurse", "COMPASSIONATE"), a0 = left(h, "nurse", "ANNUAL");
        for (int i = 0; i < 7; i++) late(h, "nurse", i, 15);
        refused(h.post("owner", "/attendance/lateness/rules", rule("method", "LEAVE", "amount", null, "leaveTypeIds", List.of(study))), "LEAVE_TYPE");
        // After one allowed, every second lateness costs three days: of compassionate leave while it lasts, then of annual leave.
        long id = ok(h.post("owner", "/attendance/lateness/rules", rule("method", "LEAVE", "amount", null, "freeTimes", 1, "everyTimes", 2, "leaveDays", 3, "leaveTypeIds", List.of(casual, annual)))).asLong();
        assertThat(left(h, "nurse", "COMPASSIONATE")).isEqualTo(c0 - 3);
        assertThat(left(h, "nurse", "ANNUAL")).isEqualTo(a0 - 6);
        JsonNode p = penalties(h);
        assertThat(p.path("days").asInt()).isEqualTo(9);
        ok(h.post("owner", "/attendance/lateness/penalties/" + p.path("rows").path(0).path("id").asLong() + "/waive", m("reason", "Flooded road")));
        assertThat(left(h, "nurse", "ANNUAL")).isEqualTo(a0 - 3);
        // A new rule replaces this one from its first day, and every day taken is put back.
        ok(h.post("owner", "/attendance/lateness/rules", rule("freeTimes", 5)));
        assertThat(left(h, "nurse", "COMPASSIONATE")).isEqualTo(c0);
        assertThat(left(h, "nurse", "ANNUAL")).isEqualTo(a0);
        refused(h.post("owner", "/attendance/lateness/rules/" + id + "/end", null), "ALREADY_ENDED");
        Hospital other = hospital();
        assertThat(ok(other.get("owner", "/attendance/lateness/rules")).path("rules")).isEmpty();
        assertStatus(other.post("owner", "/attendance/lateness/rules/" + id + "/end", null), 404);
    }

    private long patient(Hospital h, String by, String name, String sex) throws Exception {
        return h.made(h.post(by, "/patients", m("fullName", name, "sex", sex, "dateOfBirth", "1992-04-12", "phone", "0803" + (1000000 + (int) (Math.random() * 8999999)))));
    }

    private Map<String, Object> entry(String kind, Object... data) {
        return m("kind", kind, "data", m(data));
    }

    @Test
    void a_pregnancy_from_booking_to_the_baby() throws Exception {
        Hospital h = hospital();
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("other", "OFFICE", "DOCTOR");
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        long mum = patient(h, "doctor", "Ada Mother", "FEMALE"), man = patient(h, "doctor", "Obi Father", "MALE");
        refused(h.post("doctor", "/maternity", m("patientId", man, "lastPeriod", TODAY.minusDays(100).toString())), "PATIENT");
        refused(h.post("doctor", "/maternity", m("patientId", mum, "lastPeriod", TODAY.minusDays(100).toString(), "risk", "HIGH")), "RISK_REASON");
        long g = h.made(h.post("doctor", "/maternity", m("patientId", mum, "lastPeriod", TODAY.minusDays(270).toString(), "timesPregnant", 2)));
        refused(h.post("doctor", "/maternity", m("patientId", mum, "lastPeriod", TODAY.minusDays(100).toString())), "ALREADY_EXPECTING");
        JsonNode v = ok(h.get("doctor", "/maternity/" + g));
        assertThat(v.path("dueOn").asText()).isEqualTo(TODAY.plusDays(10).toString());
        assertThat(v.path("weeks").asInt() * 7 + v.path("days").asInt()).isEqualTo(270);

        // Not for other doctors, nor for the administrator.
        refused(h.get("other", "/maternity/" + g), "CHART_RESTRICTED");
        assertThat(ok(h.get("other", "/maternity"))).isEmpty();
        assertStatus(h.get("admin", "/maternity/" + g), 403);
        assertThat(ok(h.get("admin", "/maternity/figures?from=" + TODAY + "&to=" + TODAY)).path("now").path("expecting").asInt()).isEqualTo(1);

        refused(h.post("doctor", "/maternity/" + g + "/entries", entry("ANTENATAL", "systolic", 1200)), "OUT_OF_RANGE");
        refused(h.post("doctor", "/maternity/" + g + "/entries", entry("ANTENATAL", "nonsense", 1)), "FIELD");
        long visit = ok(h.post("doctor", "/maternity/" + g + "/entries", entry("ANTENATAL", "systolic", 120, "diastolic", 70, "fetalHeart", 140, "presentation", "Head"))).asLong();
        refused(h.post("owner", "/maternity/entries/" + visit + "/void", m("reason", "Not mine")), "NOT_YOURS");
        assertThatThrownBy(() -> jdbc.update("UPDATE specialty_entries SET data = '{}' WHERE id = :id", Map.of("id", visit))).hasMessageContaining("cannot be changed");
        ok(h.post("doctor", "/maternity/entries/" + visit + "/void", m("reason", "Wrong patient")));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM specialty_entries WHERE id = :id", Map.of("id", visit))).isInstanceOf(Exception.class);

        refused(h.post("doctor", "/maternity/" + g + "/entries", entry("LABOUR_CHECK", "dilation", 4)), "NOT_IN_LABOUR");
        refused(h.post("doctor", "/maternity/" + g + "/entries", entry("POSTNATAL_MOTHER", "womb", "Firm")), "NOT_DELIVERED");
        ok(h.post("doctor", "/maternity/" + g + "/entries", entry("LABOUR_START", "onset", "By itself", "membranes", "Broken")));
        ok(h.post("doctor", "/maternity/" + g + "/entries", entry("LABOUR_CHECK", "dilation", 7, "contractions", 4, "fetalHeart", 138)));
        String born = Instant.now().minusSeconds(600).toString();
        List<Map<String, Object>> twins = List.of(m("bornAt", born, "sex", "FEMALE", "outcome", "LIVE", "weightG", 2900, "apgar1", 8, "apgar5", 9), m("bornAt", born, "sex", "MALE", "outcome", "STILLBORN", "weightG", 2100));
        refused(h.post("doctor", "/maternity/" + g + "/birth", m("data", m("bloodLoss", 300), "babies", twins)), "REQUIRED");
        long wrong = ok(h.post("doctor", "/maternity/" + g + "/birth", m("data", m("mode", "Vacuum"), "babies", twins))).asLong();
        ok(h.post("doctor", "/maternity/entries/" + wrong + "/void", m("reason", "It was a normal birth")));
        assertThat(ok(h.get("doctor", "/maternity/" + g)).path("status").asText()).isEqualTo("LABOUR");
        long birth = ok(h.post("doctor", "/maternity/" + g + "/birth", m("data", m("mode", "Normal birth", "bloodLoss", 300), "babies", twins))).asLong();
        v = ok(h.get("doctor", "/maternity/" + g));
        assertThat(v.path("status").asText()).isEqualTo("DELIVERED");
        assertThat(v.path("babies").size()).isEqualTo(2);
        long girl = v.path("babies").path(0).path("id").asLong();
        refused(h.post("doctor", "/maternity/babies/" + v.path("babies").path(1).path("id").asLong() + "/register", m("fullName", "No")), "STILLBORN");
        long child = h.made(h.post("doctor", "/maternity/babies/" + girl + "/register", m("fullName", "Baby Ada")));
        refused(h.post("doctor", "/maternity/babies/" + girl + "/register", m("fullName", "Baby Ada")), "ALREADY_REGISTERED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_assignments WHERE tenant_id = :t AND patient_id = :p AND employee_id = :e AND ended_at IS NULL", Map.of("t", h.id, "p", child, "e", h.employee.get("doctor")), Long.class)).isEqualTo(1);
        assertThat(ok(h.get("doctor", "/patients/" + child)).path("nextOfKin").asText()).isEqualTo("Ada Mother");
        refused(h.post("doctor", "/maternity/entries/" + birth + "/void", m("reason", "Too late")), "BABY_REGISTERED");
        ok(h.post("doctor", "/maternity/" + g + "/entries", entry("POSTNATAL_BABY", "baby", 1, "weight", 2850, "feeding", "Breast")));
        JsonNode n = ok(h.get("owner", "/maternity/figures?from=" + TODAY.minusDays(1) + "&to=" + TODAY)).path("now");
        assertThat(n.path("bornAlive").asInt()).isEqualTo(1);
        assertThat(n.path("stillborn").asInt()).isEqualTo(1);

        ok(h.post("doctor", "/gynaecology/patients/" + mum + "/entries", m("kind", "CONTRACEPTION", "data", m("action", "Started", "method", "Implant"), "nextOn", TODAY.plusDays(20).toString())));
        assertThat(ok(h.get("doctor", "/gynaecology/returning"))).hasSize(1);
        assertThat(ok(h.get("doctor", "/clinical/patients/" + mum + "/timeline?kind=SPECIALTY")).toString()).contains("Antenatal visit", "Family planning", "Blood lost 300");
        // Another hospital cannot reach any of it.
        Hospital z = hospital();
        assertStatus(z.get("owner", "/maternity/" + g), 404);
        assertThat(ok(z.get("owner", "/maternity"))).isEmpty();
    }

    @Test
    void ivf_from_consent_to_pregnancy() throws Exception {
        Hospital h = hospital();
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("nurse", "WARD", "NURSE");
        h.hire("lab", "OFFICE", "EMBRYOLOGIST");
        long her = patient(h, "doctor", "Bisi Hope", "FEMALE"), him = patient(h, "doctor", "Kola Hope", "MALE"), nurse = h.employee.get("nurse"), doc = h.employee.get("doctor");
        long f = h.made(h.post("doctor", "/fertility", m("patientId", her, "partnerId", him, "kind", "PRIMARY", "tryingMonths", 40)));
        refused(h.post("doctor", "/fertility", m("patientId", her, "kind", "PRIMARY")), "FILE_OPEN");
        refused(h.post("doctor", "/fertility/" + f + "/cycles", m("kind", "ICSI", "eggSource", "DONOR")), "DONOR");
        long c = ok(h.post("doctor", "/fertility/" + f + "/cycles", m("kind", "ICSI", "dayOne", TODAY.minusDays(20).toString()))).asLong();
        refused(h.post("doctor", "/fertility/" + f + "/cycles", m("kind", "IVF")), "CYCLE_OPEN");
        String go = "/fertility/cycles/" + c;
        ok(h.post("doctor", go + "/entries", entry("FOLLICLE_SCAN", "right", "18, 17, 15", "left", "19, 16", "endometrium", 9.5)));
        ok(h.post("doctor", go + "/entries", entry("TRIGGER", "medicine", "hCG 10,000 units")));
        Map<String, Object> eggs = m("kind", "EGG_COLLECTION", "data", m("eggs", 8), "witnessId", nurse);
        refused(h.post("doctor", go + "/entries", eggs), "CONSENT");
        ok(h.post("doctor", go + "/consent", m("on", TODAY.toString())));
        refused(h.post("doctor", go + "/entries", m("kind", "EGG_COLLECTION", "data", m("eggs", 8))), "WITNESS");
        refused(h.post("doctor", go + "/entries", m("kind", "EGG_COLLECTION", "data", m("eggs", 8), "witnessId", doc)), "WITNESS");
        ok(h.post("doctor", go + "/entries", eggs));
        refused(h.post("doctor", go + "/entries", eggs), "ALREADY_DONE");

        // The laboratory opens the fertility file, not the medical chart, and that is logged.
        assertStatus(h.get("lab", "/clinical/patients/" + her + "/chart"), 403);
        JsonNode file = ok(h.get("lab", "/fertility/" + f));
        assertThat(file.path("patient").has("allergies")).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM patient_access_log WHERE tenant_id = :t AND patient_id = :p AND basis = 'FERTILITY_LAB'", Map.of("t", h.id, "p", her), Long.class)).isEqualTo(1);
        refused(h.post("doctor", go + "/entries", m("kind", "FERTILISATION", "data", m("method", "ICSI", "treated", 6, "fertilised", 4), "witnessId", nurse)), "NOT_PERMITTED");
        refused(h.post("lab", go + "/embryos", m("count", 4, "formedOn", TODAY.toString())), "FERTILISATION");
        refused(h.post("lab", go + "/entries", m("kind", "FERTILISATION", "data", m("method", "ICSI", "treated", 3, "fertilised", 4), "witnessId", nurse)), "COUNT");
        ok(h.post("lab", go + "/entries", m("kind", "FERTILISATION", "data", m("method", "ICSI", "treated", 6, "fertilised", 4), "witnessId", nurse)));
        refused(h.post("lab", go + "/embryos", m("count", 5, "formedOn", TODAY.toString())), "TOO_MANY");
        ok(h.post("lab", go + "/embryos", m("count", 4, "formedOn", TODAY.minusDays(5).toString())));
        JsonNode e = ok(h.get("lab", "/fertility/" + f)).path("embryos");
        long[] id = {e.path(0).path("id").asLong(), e.path(1).path("id").asLong(), e.path(2).path("id").asLong(), e.path(3).path("id").asLong()};
        ok(h.post("lab", "/fertility/embryos/" + id[0], m("action", "CHECKED", "stage", "Blastocyst", "grade", "4AA")));
        Map<String, Object> place = m("tank", "A", "canister", "2", "position", "14");
        ok(h.post("lab", "/fertility/embryos/" + id[1], m("action", "FROZEN", "witnessId", nurse, "place", place, "keepUntil", TODAY.plusDays(30).toString())));
        refused(h.post("lab", "/fertility/embryos/" + id[2], m("action", "FROZEN", "witnessId", nurse, "place", place)), "PLACE_TAKEN");
        refused(h.post("doctor", go + "/transfer", m("entry", m("kind", "TRANSFER", "data", m("ease", "Easy"), "witnessId", nurse), "embryoIds", List.of(id[1]))), "EMBRYO");
        ok(h.post("doctor", go + "/transfer", m("entry", m("kind", "TRANSFER", "data", m("ease", "Easy"), "witnessId", nurse), "embryoIds", List.of(id[0]))));
        refused(h.post("doctor", go + "/close", m("outcome", "PREGNANT")), "EMBRYOS_LEFT");
        refused(h.post("lab", "/fertility/embryos/" + id[2], m("action", "DISCARDED", "witnessId", nurse)), "REASON");
        for (int i = 2; i < 4; i++) ok(h.post("lab", "/fertility/embryos/" + id[i], m("action", "DISCARDED", "witnessId", nurse, "note", "Stopped growing")));
        refused(h.post("doctor", go + "/close", m("outcome", "PREGNANT")), "NO_TEST");
        ok(h.post("doctor", go + "/entries", entry("PREGNANCY_TEST", "result", "Positive", "hcg", 340)));
        ok(h.post("doctor", go + "/close", m("outcome", "PREGNANT")));
        refused(h.post("doctor", go + "/entries", entry("EARLY_SCAN", "report", "One sac")), "CYCLE_CLOSED");

        // Due 266 days after fertilisation, and the pregnancy remembers the cycle.
        long g = h.made(h.post("doctor", "/maternity", m("patientId", her, "cycleId", c)));
        JsonNode preg = ok(h.get("doctor", "/maternity/" + g));
        assertThat(LocalDate.parse(preg.path("dueOn").asText())).isEqualTo(TODAY.minusDays(5).plusDays(266));
        assertThat(ok(h.get("lab", "/fertility/store")).path(0).path("daysLeft").asInt()).isEqualTo(30);
        JsonNode now = ok(h.get("owner", "/fertility/figures?from=" + TODAY.minusDays(1) + "&to=" + TODAY)).path("now");
        assertThat(now.path("transfersPregnant").asInt()).isEqualTo(1);
        assertThat(now.path("frozenEmbryos").asInt()).isEqualTo(1);

        // A frozen embryo in a later cycle, and his sample in his own name.
        refused(h.post("lab", "/fertility/embryos/" + id[1], m("action", "THAWED", "witnessId", nurse)), "NO_CYCLE");
        long again = ok(h.post("doctor", "/fertility/" + f + "/cycles", m("kind", "FROZEN_TRANSFER"))).asLong();
        ok(h.post("doctor", "/fertility/cycles/" + again + "/consent", m("on", TODAY.toString())));
        ok(h.post("lab", "/fertility/embryos/" + id[1], m("action", "THAWED", "witnessId", nurse)));
        ok(h.post("doctor", "/fertility/cycles/" + again + "/transfer", m("entry", m("kind", "TRANSFER", "data", m("ease", "Easy"), "witnessId", nurse), "embryoIds", List.of(id[1]))));
        long s = ok(h.post("lab", "/fertility/" + f + "/frozen", m("kind", "SPERM", "partner", true, "label", "KH-1", "quantity", 4, "place", place, "witnessId", nurse))).asLong();
        assertThat(jdbc.queryForObject("SELECT patient_id FROM frozen_items WHERE id = :s", Map.of("s", s), Long.class)).isEqualTo(him);
        ok(h.post("lab", "/fertility/frozen/" + s + "/out", m("action", "MOVED", "reason", "Sent to another clinic", "witnessId", nurse)));
        ok(h.post("lab", "/fertility/" + f + "/tests", entry("SEMEN", "volume", 3, "count", 22)));
        assertThatThrownBy(() -> jdbc.update("DELETE FROM embryo_events WHERE tenant_id = :t", Map.of("t", h.id))).isInstanceOf(Exception.class);
        Hospital z = hospital();
        assertStatus(z.get("owner", "/fertility/" + f), 404);
        assertThat(ok(z.get("owner", "/fertility/store"))).isEmpty();
    }
}
