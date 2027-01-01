package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What lateness costs, as the owner or the administrator sets it, for everybody or for chosen people. Each calendar month is counted
 * afresh from the attendance records, so a corrected record corrects the penalty as well: money comes off the next payroll and is
 * given back by the next one if it was wrong; days of leave are taken from and returned to the balance.
 */
@Service
@RequiredArgsConstructor
public class LatenessService {
    private final TenantDb db;
    private final Staff staff;
    private final AuditService audit;
    private final NotificationService notifications;

    public record RuleForm(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "EVERYBODY|CHOSEN") String appliesTo, @Size(max = 500) List<@NotNull Long> employeeIds, @NotNull @Pattern(regexp = "CASH|LEAVE|NONE") String method, @Min(0) @Max(31) int freeTimes,
                           @Min(1) @Max(600) Integer minMinutes, @DecimalMin("1") @DecimalMax("10000000") BigDecimal amount, @Min(1) @Max(31) Integer everyTimes, @Min(1) @Max(30) Integer leaveDays, @Size(max = 10) List<@NotNull Long> leaveTypeIds, @NotNull LocalDate startsOn) {}

    // ------------------------------------------------------------------ who decides

    /** The owner, and people with the administrator's role. It is not a permission, so it cannot be given to any other role. */
    public boolean mayDecide() {
        AuthPrincipal me = Principals.current().orElse(null);
        if (me == null || me.type() != AuthPrincipal.Type.USER) return false;
        return me.owner() || db.count("SELECT COUNT(*) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id WHERE ur.tenant_id = :tenantId AND ur.user_id = :u AND r.code = 'HOSPITAL_ADMINISTRATOR' AND r.is_system", map("u", me.userId())) > 0;
    }

    private void decides() {
        if (!mayDecide()) throw ApiException.forbidden("OWNER_OR_ADMINISTRATOR", "Only the hospital's owner or administrator can set or change lateness penalties.");
    }

    // ------------------------------------------------------------------ rules

    @Transactional(readOnly = true)
    public Map<String, Object> rules() {
        List<Row> rows = db.list("""
                SELECT r.*, (SELECT jsonb_agg(jsonb_build_object('id', e.id, 'name', e.full_name) ORDER BY e.full_name) FROM lateness_rule_staff s JOIN employees e ON e.tenant_id = s.tenant_id AND e.id = s.employee_id WHERE s.tenant_id = r.tenant_id AND s.rule_id = r.id) AS people,
                       (SELECT jsonb_agg(jsonb_build_object('id', t.id, 'name', t.name) ORDER BY l.place) FROM lateness_rule_leave l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id WHERE l.tenant_id = r.tenant_id AND l.rule_id = r.id) AS leave_types,
                       CASE WHEN r.ends_on < r.starts_on THEN 'REPLACED' WHEN r.ends_on < :today THEN 'ENDED' WHEN r.starts_on > :today THEN 'LATER' ELSE 'RUNNING' END AS state
                  FROM lateness_rules r WHERE r.tenant_id = :tenantId ORDER BY (r.ends_on IS NULL OR r.ends_on >= :today) DESC, r.applies_to DESC, r.id DESC LIMIT 200""", map("today", staff.today()));
        return map("rules", rows, "mayDecide", mayDecide(), "leaveTypes", db.list("SELECT id, name, days_per_year FROM leave_types WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND days_per_year IS NOT NULL ORDER BY id"));
    }

    @Transactional
    public long set(RuleForm f) {
        decides();
        LocalDate today = staff.today(), first = today.withDayOfMonth(1);
        if (f.startsOn().isBefore(first)) throw ApiException.rule("TOO_EARLY", "A penalty can start from the first day of this month, not earlier.");
        if (f.startsOn().isAfter(today.plusYears(1))) throw ApiException.rule("DATE", "Choose a start date within a year.");
        boolean cash = "CASH".equals(f.method()), leave = "LEAVE".equals(f.method()), chosen = "CHOSEN".equals(f.appliesTo());
        if (cash && f.amount() == null) throw ApiException.rule("AMOUNT", "Enter the amount to take for each lateness.");
        if ("NONE".equals(f.method()) && !chosen) throw ApiException.rule("CHOOSE_STAFF", "Choose the people who are not penalised. To stop the penalty for everybody, end it.");
        List<Long> people = f.employeeIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(f.employeeIds())), types = f.leaveTypeIds() == null ? List.of() : List.copyOf(new LinkedHashSet<>(f.leaveTypeIds()));
        if (chosen && people.isEmpty()) throw ApiException.rule("CHOOSE_STAFF", "Choose at least one member of staff.");
        if (chosen && db.count("SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId AND id IN (:ids) AND status <> 'LEFT'", map("ids", people)) != people.size()) throw ApiException.rule("STAFF", "Somebody chosen is no longer on the staff.");
        // An administrator cannot set their own terms; the owner can.
        if (chosen && !Principals.require().owner() && staff.me().map(m -> people.contains(m.lng("id"))).orElse(false)) throw ApiException.forbidden("OWN_RECORD", "You cannot set a penalty for yourself. The owner must do it.");
        if (leave && types.isEmpty()) throw ApiException.rule("LEAVE_TYPE", "Choose the leave the days are taken from.");
        if (leave && db.count("SELECT COUNT(*) FROM leave_types WHERE tenant_id = :tenantId AND id IN (:ids) AND status = 'ACTIVE' AND days_per_year IS NOT NULL", map("ids", types)) != types.size()) throw ApiException.rule("LEAVE_TYPE", "Choose leave that has a number of days a year.");
        // One at a time, so that two rules for the same people never run together.
        db.list("SELECT tenant_id FROM hospital_profiles WHERE tenant_id = :tenantId FOR UPDATE");
        for (Row old : db.list("SELECT r.id, r.starts_on FROM lateness_rules r WHERE r.tenant_id = :tenantId AND r.applies_to = :a AND (r.ends_on IS NULL OR r.ends_on >= :from)" + (chosen ? "" : " ORDER BY r.id"), map("a", f.appliesTo(), "from", f.startsOn()))) {
            if (chosen) {
                List<Long> had = db.list("SELECT employee_id FROM lateness_rule_staff WHERE tenant_id = :tenantId AND rule_id = :r", map("r", old.lng("id"))).stream().map(x -> x.lng("employeeId")).toList();
                // The newest rule for a person is the one that counts, so an older one ends only when it has nobody left.
                if (!people.containsAll(had)) continue;
            }
            finish(old.lng("id"), f.startsOn().minusDays(1));
        }
        long id = db.insertDoc("lateness_rules", map("name", f.name().trim(), "applies_to", f.appliesTo(), "method", f.method(), "free_times", f.freeTimes(), "min_minutes", f.minMinutes() == null ? 1 : f.minMinutes(), "amount", cash ? Money.of(f.amount()) : null,
                "every_times", f.everyTimes() == null ? 1 : f.everyTimes(), "leave_days", leave ? f.leaveDays() == null ? 1 : f.leaveDays() : null, "starts_on", f.startsOn(), "set_by_name", staff.actor()));
        if (chosen) for (long e : people) db.insert("lateness_rule_staff", map("rule_id", id, "employee_id", e, "created_at", Clock.now()));
        if (leave) for (int i = 0; i < types.size(); i++) db.insert("lateness_rule_leave", map("rule_id", id, "leave_type_id", types.get(i), "place", i, "created_at", Clock.now()));
        audit.record("LATENESS_RULE_SET", "LATENESS_RULE", id, staff.actor() + " set the lateness penalty \u201c" + f.name().trim() + "\u201d for " + (chosen ? people.size() + " chosen staff" : "everybody") + " from " + f.startsOn(), null, map("rule", f));
        recount(first);
        return id;
    }

    private void finish(long id, LocalDate on) {
        db.update("UPDATE lateness_rules SET ends_on = :on, ended_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("on", on, "by", staff.actor(), "now", Clock.now(), "id", id));
    }

    /** From tomorrow nobody is penalised by it. What it already took stays, unless it is waived. */
    @Transactional
    public void end(long id) {
        decides();
        Row r = db.require("Lateness penalty", "SELECT * FROM lateness_rules WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        LocalDate today = staff.today();
        if (r.date("endsOn") != null && !r.date("endsOn").isAfter(today)) throw ApiException.conflict("ALREADY_ENDED", "This penalty has already ended.");
        finish(id, r.date("startsOn").isAfter(today) ? r.date("startsOn").minusDays(1) : today);
        audit.record("LATENESS_RULE_ENDED", "LATENESS_RULE", id, staff.actor() + " ended the lateness penalty \u201c" + r.str("name") + "\u201d");
    }

    // ------------------------------------------------------------------ counting a month

    /** The rule for a person on a day: the newest one that names them, else the one for everybody. */
    private static final String RULE = """
            SELECT r.* FROM lateness_rules r WHERE r.tenant_id = :tenantId AND r.starts_on <= :d AND (r.ends_on IS NULL OR r.ends_on >= :d)
               AND (r.applies_to = 'EVERYBODY' OR EXISTS (SELECT 1 FROM lateness_rule_staff s WHERE s.tenant_id = r.tenant_id AND s.rule_id = r.id AND s.employee_id = :e))
             ORDER BY r.applies_to = 'CHOSEN' DESC, r.id DESC LIMIT 1""";

    private void recount(LocalDate month) {
        db.list("SELECT DISTINCT employee_id FROM attendance_records WHERE tenant_id = :tenantId AND minutes_late > 0 AND work_date BETWEEN :a AND :b ORDER BY employee_id", map("a", month, "b", month.plusMonths(1).minusDays(1))).forEach(r -> count(r.lng("employeeId"), month));
    }

    /** Brings one person's penalties for a month into line with their attendance. Safe to repeat. */
    @Transactional
    public void count(long employee, LocalDate anyDay) {
        LocalDate first = anyDay.withDayOfMonth(1), last = first.plusMonths(1).minusDays(1);
        if (db.count("SELECT COUNT(*) FROM lateness_rules WHERE tenant_id = :tenantId AND starts_on <= :b", map("b", last)) == 0) return;
        Row person = db.require("Staff member", "SELECT id, full_name, user_id FROM employees WHERE tenant_id = :tenantId AND id = :e FOR UPDATE", map("e", employee));
        Map<Long, Row> due = new LinkedHashMap<>();
        Map<LocalDate, Row> ruleOf = new HashMap<>();
        int times = 0;
        for (Row a : db.list("SELECT id, work_date, minutes_late FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND minutes_late > 0 AND work_date BETWEEN :a AND :b ORDER BY work_date, clock_in_at, id", map("e", employee, "a", first, "b", last))) {
            Row rule = ruleOf.computeIfAbsent(a.date("workDate"), d -> db.one(RULE, map("d", d, "e", employee)).orElse(new Row()));
            if (rule.isEmpty() || "NONE".equals(rule.str("method")) || a.integer("minutesLate") < rule.integer("minMinutes")) continue;
            times++;
            int over = times - rule.integer("freeTimes");
            if (over > 0 && over % rule.integer("everyTimes") == 0) due.put(a.lng("id"), a.with("rule", rule).with("times", times));
        }
        for (Row p : db.list("SELECT p.* FROM lateness_penalties p WHERE p.tenant_id = :tenantId AND p.employee_id = :e AND p.work_date BETWEEN :a AND :b AND p.status <> 'CORRECTED' ORDER BY p.id", map("e", employee, "a", first, "b", last))) {
            Row want = due.get(p.lng("recordId"));
            // A waived one stays waived, and one already taken through payroll keeps the terms it was taken on.
            if (want != null && ("WAIVED".equals(p.str("status")) || p.lng("runId") != null || ((Row) want.get("rule")).lng("id").equals(p.lng("ruleId")))) due.remove(p.lng("recordId"));
            else if ("ACTIVE".equals(p.str("status"))) undo(p, "CORRECTED", want == null ? "The attendance no longer calls for it" : "Another rule applies");
        }
        for (Row a : due.values()) add(person, a);
    }

    private void add(Row person, Row a) {
        Row rule = (Row) a.get("rule");
        boolean cash = "CASH".equals(rule.str("method"));
        LocalDate day = a.date("workDate");
        Row type = cash ? null : leaveWith(person.lng("id"), rule, day.getYear());
        long id = db.insertDoc("lateness_penalties", map("employee_id", person.lng("id"), "rule_id", rule.lng("id"), "record_id", a.lng("id"), "work_date", day, "minutes_late", a.integer("minutesLate"), "times_late", a.get("times"), "method", rule.str("method"), "amount", rule.get("amount"),
                "leave_type_id", type == null ? null : type.lng("id"), "leave_days", rule.get("leaveDays")));
        if (type != null) leave(person.lng("id"), type.lng("id"), day, -rule.integer("leaveDays"), "Late on " + day + ", time " + a.get("times") + " that month");
        String what = cash ? Money.of(rule.dec("amount")).toPlainString() + " comes off your next pay" : type == null ? "You have no such leave left to take, so the administrator will decide" : rule.integer("leaveDays") + " day(s) of " + type.str("name").toLowerCase() + " were taken";
        if (person.lng("userId") != null) notifications.sendTo(List.of(person.lng("userId")), NotificationEvent.ATTENDANCE_DECIDED, "WARNING", "Lateness penalty", "You were " + a.integer("minutesLate") + " minutes late on " + day + ", your number " + a.get("times") + " this month. " + what + ".", "/hospital/attendance?tab=me", "lateness:" + id);
    }

    private Row leaveWith(long employee, Row rule, int year) {
        return db.list("""
                SELECT t.id, t.name, t.days_per_year + (SELECT COALESCE(SUM(a.days), 0) FROM leave_adjustments a WHERE a.tenant_id = t.tenant_id AND a.leave_type_id = t.id AND a.employee_id = :e AND a.year = :y)
                         - (SELECT COALESCE(SUM(LEAST(q.to_date, CAST(:last AS date)) - GREATEST(q.from_date, CAST(:first AS date)) + 1), 0) FROM leave_requests q WHERE q.tenant_id = t.tenant_id AND q.leave_type_id = t.id AND q.employee_id = :e AND q.status IN ('APPROVED','PENDING') AND q.from_date <= :last AND q.to_date >= :first) AS remaining
                  FROM lateness_rule_leave l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id WHERE l.tenant_id = :tenantId AND l.rule_id = :r ORDER BY l.place""",
                map("e", employee, "r", rule.lng("id"), "y", year, "first", LocalDate.of(year, 1, 1), "last", LocalDate.of(year, 12, 31))).stream().filter(t -> t.get("remaining") != null && t.integer("remaining") >= rule.integer("leaveDays")).findFirst().orElse(null);
    }

    private void leave(long employee, long type, LocalDate day, int days, String why) {
        db.insertDoc("leave_adjustments", map("employee_id", employee, "leave_type_id", type, "year", day.getYear(), "days", days, "reason", why));
    }

    private void undo(Row p, String status, String why) {
        db.update("UPDATE lateness_penalties SET status = :s, ended_by_name = :by, ended_reason = :why, ended_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", status, "by", staff.actor(), "why", why, "now", Clock.now(), "id", p.lng("id")));
        if (p.lng("leaveTypeId") != null) leave(p.lng("employeeId"), p.lng("leaveTypeId"), p.date("workDate"), p.integer("leaveDays"), "Lateness penalty of " + p.date("workDate") + " taken back");
    }

    // ------------------------------------------------------------------ what was taken

    @Transactional(readOnly = true)
    public Map<String, Object> penalties(LocalDate from, LocalDate to, Long employeeId, Long departmentId) {
        if (to.isBefore(from) || from.plusDays(400).isBefore(to)) throw ApiException.rule("DATE_RANGE", "Choose dates up to a year apart.");
        List<Row> rows = db.list(SELECT + " AND (p.status <> 'CORRECTED' OR p.run_id IS NOT NULL) AND p.work_date BETWEEN :from AND :to AND (CAST(:e AS bigint) IS NULL OR p.employee_id = :e) AND (CAST(:dep AS bigint) IS NULL OR e.department_id = :dep)" + staff.clause("e") + BranchScope.clause("e.branch_id") + " ORDER BY p.work_date DESC, p.id DESC LIMIT 1000",
                BranchScope.params(staff.scope(map("from", from, "to", to, "e", employeeId, "dep", departmentId))));
        List<Row> live = rows.stream().filter(r -> "ACTIVE".equals(r.str("status"))).toList();
        return map("rows", rows, "mayDecide", mayDecide(), "cash", live.stream().filter(r -> "CASH".equals(r.str("method"))).map(r -> r.dec("amount")).reduce(Money.ZERO, BigDecimal::add), "days", live.stream().filter(r -> r.lng("leaveTypeId") != null).mapToInt(r -> r.integer("leaveDays")).sum(), "people", live.stream().map(r -> r.lng("employeeId")).distinct().count());
    }

    private static final String SELECT = """
            SELECT p.id, p.employee_id, e.full_name, e.employee_no, d.name AS department_name, p.work_date, p.minutes_late, p.times_late, p.method, p.amount, t.name AS leave_name, p.leave_type_id, p.leave_days, p.status, p.ended_by_name, p.ended_reason, r.name AS rule_name, r.free_times,
                   n.run_no, n.status AS run_status, b.run_no AS refund_run_no, (p.status <> 'ACTIVE' AND n.status IN ('APPROVED','PAID') AND p.refund_run_id IS NULL) AS refund_due
              FROM lateness_penalties p JOIN employees e ON e.tenant_id = p.tenant_id AND e.id = p.employee_id JOIN lateness_rules r ON r.tenant_id = p.tenant_id AND r.id = p.rule_id LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
              LEFT JOIN leave_types t ON t.tenant_id = p.tenant_id AND t.id = p.leave_type_id LEFT JOIN payroll_runs n ON n.tenant_id = p.tenant_id AND n.id = p.run_id LEFT JOIN payroll_runs b ON b.tenant_id = p.tenant_id AND b.id = p.refund_run_id WHERE p.tenant_id = :tenantId""";

    /** A person's own position this month: how many times late, what is allowed, and what it has cost. */
    @Transactional(readOnly = true)
    public Map<String, Object> mine() {
        Row me = staff.me().orElse(null);
        if (me == null) return map("rule", null, "penalties", List.of());
        LocalDate today = staff.today(), first = today.withDayOfMonth(1);
        Row rule = db.one(RULE, map("d", today, "e", me.lng("id"))).filter(r -> !"NONE".equals(r.str("method"))).orElse(null);
        if (rule != null) rule = rule.with("leaveTypes", db.list("SELECT t.name FROM lateness_rule_leave l JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id WHERE l.tenant_id = :tenantId AND l.rule_id = :r ORDER BY l.place", map("r", rule.lng("id"))).stream().map(x -> x.str("name")).toList());
        return map("rule", rule, "timesLate", db.count("SELECT COUNT(*) FROM attendance_records WHERE tenant_id = :tenantId AND employee_id = :e AND work_date BETWEEN :a AND :b AND minutes_late >= :m", map("e", me.lng("id"), "a", first, "b", today, "m", rule == null ? 1 : rule.integer("minMinutes"))),
                "penalties", db.list(SELECT + " AND p.employee_id = :e AND p.status <> 'CORRECTED' AND p.work_date >= :a ORDER BY p.work_date DESC LIMIT 50", map("e", me.lng("id"), "a", first.minusMonths(2))));
    }

    @Transactional
    public void waive(long id, String reason) {
        decides();
        long employee = db.require("Penalty", "SELECT employee_id FROM lateness_penalties WHERE tenant_id = :tenantId AND id = :id", map("id", id)).lng("employeeId");
        // Held in the same order as a recount, so the two cannot undo the same penalty.
        Row e = db.require("Staff member", "SELECT id, full_name, user_id, branch_id FROM employees WHERE tenant_id = :tenantId AND id = :e FOR UPDATE", map("e", employee));
        Row p = db.require("Penalty", "SELECT * FROM lateness_penalties WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        Principals.requireBranch(e.lng("branchId"));
        if (!Principals.require().owner()) staff.notOwn(e);
        if (!"ACTIVE".equals(p.str("status"))) throw ApiException.conflict("ALREADY_ENDED", "This penalty was already taken back.");
        undo(p, "WAIVED", reason.trim());
        boolean back = p.lng("runId") != null;
        audit.record("LATENESS_WAIVED", "EMPLOYEE", employee, staff.actor() + " waived the lateness penalty of " + e.str("fullName") + " for " + p.date("workDate") + ": " + reason.trim(), e.lng("branchId"), null);
        if (e.lng("userId") != null) notifications.sendTo(List.of(e.lng("userId")), NotificationEvent.ATTENDANCE_DECIDED, "SUCCESS", "A lateness penalty was waived", "For " + p.date("workDate") + "." + (back ? " It was already taken from your pay, so it is added to the next one." : ""), "/hospital/attendance?tab=me", null);
    }

    // ------------------------------------------------------------------ payroll

    /** What a month's payroll should take from a person, oldest first, and what it should give back. */
    public record Due(List<Row> take, List<Row> giveBack) {}

    public Due due(long employee, LocalDate month) {
        count(employee, month);
        LocalDate last = month.plusMonths(1).minusDays(1);
        return new Due(db.list("SELECT id, work_date, amount FROM lateness_penalties WHERE tenant_id = :tenantId AND employee_id = :e AND method = 'CASH' AND status = 'ACTIVE' AND run_id IS NULL AND work_date <= :d ORDER BY work_date, id", map("e", employee, "d", last)),
                db.list("SELECT p.id, p.work_date, p.amount FROM lateness_penalties p JOIN payroll_runs r ON r.tenant_id = p.tenant_id AND r.id = p.run_id AND r.status IN ('APPROVED','PAID') WHERE p.tenant_id = :tenantId AND p.employee_id = :e AND p.method = 'CASH' AND p.status <> 'ACTIVE' AND p.refund_run_id IS NULL ORDER BY p.id", map("e", employee)));
    }

    /** As it is written on the payslip, one line for each month the lateness was in. */
    public static List<Map<String, Object>> lines(List<Row> rows, String what) {
        Map<LocalDate, List<Row>> months = new LinkedHashMap<>();
        rows.forEach(r -> months.computeIfAbsent(r.date("workDate").withDayOfMonth(1), m -> new ArrayList<>()).add(r));
        return months.entrySet().stream().map(m -> map("name", what + ", " + m.getValue().size() + (m.getValue().size() == 1 ? " time in " : " times in ") + m.getKey().getMonth().getDisplayName(TextStyle.FULL, Locale.UK) + " " + m.getKey().getYear(),
                "amount", m.getValue().stream().map(r -> r.dec("amount")).reduce(Money.ZERO, BigDecimal::add))).toList();
    }

    public void used(long run, List<Long> taken, List<Long> givenBack) {
        if (!taken.isEmpty()) db.update("UPDATE lateness_penalties SET run_id = :run, updated_at = :now WHERE tenant_id = :tenantId AND id IN (:ids)", map("run", run, "now", Clock.now(), "ids", taken));
        if (!givenBack.isEmpty()) db.update("UPDATE lateness_penalties SET refund_run_id = :run, updated_at = :now WHERE tenant_id = :tenantId AND id IN (:ids)", map("run", run, "now", Clock.now(), "ids", givenBack));
    }

    /** True if something the run takes was waived or corrected after it was prepared. */
    public boolean changed(long run) {
        return db.count("SELECT COUNT(*) FROM lateness_penalties WHERE tenant_id = :tenantId AND run_id = :run AND status <> 'ACTIVE'", map("run", run)) > 0;
    }

    /** A cancelled payroll took nothing and gave nothing back. */
    public void release(long run) {
        db.update("UPDATE lateness_penalties SET run_id = CASE WHEN run_id = :run THEN NULL ELSE run_id END, refund_run_id = CASE WHEN refund_run_id = :run THEN NULL ELSE refund_run_id END, updated_at = :now WHERE tenant_id = :tenantId AND (run_id = :run OR refund_run_id = :run)", map("run", run, "now", Clock.now()));
    }
}
