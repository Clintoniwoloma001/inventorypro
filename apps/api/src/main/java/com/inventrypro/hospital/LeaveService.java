package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Leave types, balances and requests. Leave is counted in calendar days, both ends included, in the hospital's time zone. */
@Service
@RequiredArgsConstructor
public class LeaveService {
    private final TenantDb db;
    private final Staff staff;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;

    public record TypeForm(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,30}") String code, @NotBlank @Size(max = 80) String name, @Min(0) @Max(366) Integer daysPerYear,
                           boolean paid, boolean requiresAttachment, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    /** {@code employeeId} is for HR recording leave for somebody else; everybody else asks for themselves. */
    public record RequestForm(Long employeeId, @NotNull Long leaveTypeId, @NotNull LocalDate fromDate, @NotNull LocalDate toDate, @Size(max = 500) String reason) {}

    public record AdjustForm(@NotNull Long employeeId, @NotNull Long leaveTypeId, @Min(2000) @Max(2100) int year, @Min(-366) @Max(366) int days, @NotBlank @Size(min = 3, max = 255) String reason) {}

    @Transactional(readOnly = true)
    public List<Row> types() {
        return db.list("SELECT id, code, name, days_per_year, paid, requires_attachment, status FROM leave_types WHERE tenant_id = :tenantId ORDER BY status, id");
    }

    @Transactional
    public long saveType(Long id, TypeForm f) {
        Map<String, Object> c = map("code", f.code().trim().toUpperCase(), "name", f.name().trim(), "days_per_year", f.daysPerYear(), "paid", f.paid(),
                "requires_attachment", f.requiresAttachment(), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) {
                id = db.insertDoc("leave_types", c);
            } else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("""
                        UPDATE leave_types SET code = :code, name = :name, days_per_year = :days_per_year, paid = :paid, requires_attachment = :requires_attachment, status = :status,
                               updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c, "NOT_FOUND", "Leave type was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CODE_IN_USE", "Another leave type already uses that code.");
        }
        audit.record("LEAVE_TYPE_SAVED", "LEAVE_TYPE", id, "Saved leave type " + f.name().trim());
        return id;
    }

    /** Allowance, extra days, used and awaiting approval, for each leave type in a year. */
    @Transactional(readOnly = true)
    public List<Row> balances(Long employeeId, int year) {
        long id = employeeId == null ? staff.requireMe().lng("id") : own(employeeId) ? employeeId : staff.visible(employeeId).lng("id");
        return balanceRows(id, year);
    }

    private boolean own(long employeeId) {
        return staff.me().map(e -> e.lng("id") == employeeId).orElse(false);
    }

    private List<Row> balanceRows(long employeeId, int year) {
        String taken = """
                (SELECT COALESCE(SUM(LEAST(l.to_date, CAST(:last AS date)) - GREATEST(l.from_date, CAST(:first AS date)) + 1), 0) FROM leave_requests l
                  WHERE l.tenant_id = t.tenant_id AND l.leave_type_id = t.id AND l.employee_id = :e AND l.status = '%s' AND l.from_date <= :last AND l.to_date >= :first)""";
        List<Row> rows = db.list("SELECT t.id AS leave_type_id, t.code, t.name, t.days_per_year, t.paid, t.requires_attachment, "
                + "(SELECT COALESCE(SUM(a.days), 0) FROM leave_adjustments a WHERE a.tenant_id = t.tenant_id AND a.leave_type_id = t.id AND a.employee_id = :e AND a.year = :y) AS adjusted, "
                + taken.formatted("APPROVED") + " AS used, " + taken.formatted("PENDING") + " AS pending FROM leave_types t WHERE t.tenant_id = :tenantId AND t.status = 'ACTIVE' ORDER BY t.id",
                map("e", employeeId, "y", year, "first", LocalDate.of(year, 1, 1), "last", LocalDate.of(year, 12, 31)));
        for (Row r : rows) {
            r.put("remaining", r.get("daysPerYear") == null ? null : r.integer("daysPerYear") + r.integer("adjusted") - r.integer("used") - r.integer("pending"));
        }
        return rows;
    }

    @Transactional
    public DocRef request(RequestForm f) {
        Row e = f.employeeId() == null || own(f.employeeId()) ? staff.requireMe() : behalf(f.employeeId());
        if (f.toDate().isBefore(f.fromDate())) throw ApiException.rule("DATE_ORDER", "The last day cannot be before the first day.");
        long days = ChronoUnit.DAYS.between(f.fromDate(), f.toDate()) + 1;
        if (days > 366) throw ApiException.rule("DATE_RANGE", "A request can cover up to 366 days.");
        if (f.fromDate().isBefore(staff.today().minusDays(30))) throw ApiException.rule("PAST_DATE", "Leave can be recorded up to 30 days back.");
        Row t = db.require("Leave type", "SELECT id, name, status FROM leave_types WHERE tenant_id = :tenantId AND id = :id", map("id", f.leaveTypeId()));
        if (!"ACTIVE".equals(t.str("status"))) throw ApiException.rule("LEAVE_TYPE_INACTIVE", t.str("name") + " is not in use.");
        // One request at a time per person, so two sent together cannot both fit the same balance.
        db.list("SELECT id FROM employees WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", e.lng("id")));
        db.one("""
                SELECT request_no, from_date, to_date FROM leave_requests WHERE tenant_id = :tenantId AND employee_id = :e AND status IN ('PENDING','APPROVED')
                   AND from_date <= :to AND to_date >= :from LIMIT 1""", map("e", e.lng("id"), "from", f.fromDate(), "to", f.toDate())).ifPresent(o -> {
            throw ApiException.conflict("LEAVE_OVERLAP", "These dates overlap " + o.str("requestNo") + " (" + o.date("fromDate") + " to " + o.date("toDate") + ").");
        });
        for (int y = f.fromDate().getYear(); y <= f.toDate().getYear(); y++) requireBalance(e.lng("id"), t, f, y);
        String no = numbers.next(DocType.LEAVE);
        long id = db.insertDoc("leave_requests", map("request_no", no, "employee_id", e.lng("id"), "leave_type_id", t.lng("id"), "from_date", f.fromDate(), "to_date", f.toDate(),
                "days", days, "reason", f.reason()));
        String body = t.str("name") + " from " + f.fromDate() + " to " + f.toDate() + " (" + days + " day" + (days == 1 ? "" : "s") + ").";
        List<Long> to = staff.supervisors(e.lng("id"), "hospital.leave.approve");
        if (to.isEmpty()) notifications.sendToOthers(NotificationEvent.LEAVE_REQUESTED, "INFO", e.str("fullName") + " asked for leave", body, "/hospital/leave?tab=approvals", e.lng("branchId"));
        else notifications.sendTo(to, NotificationEvent.LEAVE_REQUESTED, "INFO", e.str("fullName") + " asked for leave", body, "/hospital/leave?tab=approvals", null);
        audit.record("LEAVE_REQUESTED", "LEAVE", id, "Leave request " + no + " for " + e.str("fullName") + ": " + body, e.lng("branchId"), null);
        return new DocRef(id, no);
    }

    private Row behalf(long employeeId) {
        Principals.requirePermission("hospital.leave.manage", "Only HR can record leave for somebody else.");
        Row e = staff.visible(employeeId);
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not active.");
        return e;
    }

    private void requireBalance(long employee, Row type, RequestForm f, int year) {
        LocalDate first = LocalDate.of(year, 1, 1), last = LocalDate.of(year, 12, 31);
        long wanted = ChronoUnit.DAYS.between(f.fromDate().isBefore(first) ? first : f.fromDate(), f.toDate().isAfter(last) ? last : f.toDate()) + 1;
        balanceRows(employee, year).stream().filter(r -> r.lng("leaveTypeId").equals(type.lng("id")) && r.get("remaining") != null && r.integer("remaining") < wanted).findFirst().ifPresent(r -> {
            throw ApiException.rule("LEAVE_BALANCE", "Only " + Math.max(0, r.integer("remaining")) + " day(s) of " + type.str("name").toLowerCase() + " are left in " + year + "; " + wanted + " requested.");
        });
    }

    private static final String COLUMNS = """
            l.id, l.request_no, l.employee_id, e.full_name AS employee_name, e.employee_no, d.name AS department_name, l.leave_type_id, t.name AS leave_type, t.requires_attachment,
            l.from_date, l.to_date, l.days, l.reason, l.status, l.decision_note, l.decided_at, u.full_name AS decided_by_name, l.created_at,
            (SELECT COUNT(*) FROM hospital_documents x WHERE x.tenant_id = l.tenant_id AND x.entity_type = 'LEAVE' AND x.entity_id = l.id AND x.removed_at IS NULL) AS attachments""";
    private static final String FROM = """
             \nFROM leave_requests l JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id
              JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
              LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
              LEFT JOIN users u ON u.tenant_id = l.tenant_id AND u.id = l.decided_by
             WHERE l.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public PageResult mine(int page, int size) {
        return db.page(COLUMNS, FROM + " AND l.employee_id = :e", "l.id DESC", map("e", staff.requireMe().lng("id")), page, size);
    }

    @Transactional(readOnly = true)
    public PageResult list(String status, Long departmentId, LocalDate from, LocalDate to, int page, int size) {
        return db.page(COLUMNS, FROM + """
                 \nAND (CAST(:s AS text) IS NULL OR l.status = :s) AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d)
                 AND (CAST(:from AS date) IS NULL OR l.to_date >= :from) AND (CAST(:to AS date) IS NULL OR l.from_date <= :to)""" + staff.clause("e"),
                "CASE l.status WHEN 'PENDING' THEN 0 ELSE 1 END, l.from_date DESC, l.id DESC",
                staff.scope(map("s", status == null || status.isBlank() ? null : status, "d", departmentId, "from", from, "to", to)), page, size);
    }

    private Row lock(long id) {
        return db.require("Leave request", """
                SELECT l.*, e.full_name, e.user_id, e.branch_id, t.name AS leave_type, t.requires_attachment FROM leave_requests l
                  JOIN employees e ON e.tenant_id = l.tenant_id AND e.id = l.employee_id JOIN leave_types t ON t.tenant_id = l.tenant_id AND t.id = l.leave_type_id
                 WHERE l.tenant_id = :tenantId AND l.id = :id FOR UPDATE OF l""", map("id", id));
    }

    @Transactional
    public void decide(long id, boolean approve, String note) {
        Row l = lock(id);
        staff.notOwn(staff.visible(l.lng("employeeId")));
        if (!"PENDING".equals(l.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This request is already " + l.str("status").toLowerCase() + ".");
        if (!approve && (note == null || note.isBlank())) throw ApiException.rule("REASON_REQUIRED", "Say why the request is rejected.");
        if (approve && l.bool("requiresAttachment") && db.count("SELECT COUNT(*) FROM hospital_documents WHERE tenant_id = :tenantId AND entity_type = 'LEAVE' AND entity_id = :id AND removed_at IS NULL", map("id", id)) == 0) {
            throw ApiException.rule("ATTACHMENT_REQUIRED", l.str("leaveType") + " needs a supporting document, such as a medical report, before it can be approved.");
        }
        db.update("UPDATE leave_requests SET status = :s, decided_by = :u, decided_at = :now, decision_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", approve ? "APPROVED" : "REJECTED", "u", Principals.userIdOrNull(), "now", Clock.now(), "n", note, "id", id));
        String what = l.str("leaveType") + " from " + l.date("fromDate") + " to " + l.date("toDate");
        if (l.lng("userId") != null) {
            notifications.sendTo(List.of(l.lng("userId")), NotificationEvent.LEAVE_DECIDED, approve ? "SUCCESS" : "WARNING", "Your leave was " + (approve ? "approved" : "rejected"),
                    what + "." + (note == null || note.isBlank() ? "" : " " + note), "/hospital/leave", null);
        }
        audit.record(approve ? "LEAVE_APPROVED" : "LEAVE_REJECTED", "LEAVE", id, (approve ? "Approved " : "Rejected ") + l.str("requestNo") + " of " + l.str("fullName") + ": " + what, l.lng("branchId"), map("note", note));
    }

    /** People withdraw their own request, or approved leave that has not begun. After that only HR can end it. */
    @Transactional
    public void cancel(long id, String reason) {
        Row l = lock(id);
        boolean own = Objects.equals(l.lng("userId"), Principals.userIdOrNull());
        boolean hr = Principals.can("hospital.leave.manage");
        if (!own && !hr) throw ApiException.forbidden("NOT_PERMITTED", "Only the person or HR can cancel this request.");
        if (!own) staff.visible(l.lng("employeeId"));
        if (!List.of("PENDING", "APPROVED").contains(l.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This request is already " + l.str("status").toLowerCase() + ".");
        if ("APPROVED".equals(l.str("status")) && !l.date("fromDate").isAfter(staff.today()) && (own || !hr)) {
            throw ApiException.rule("LEAVE_STARTED", "This leave has already begun. Ask HR to cancel it.");
        }
        db.update("UPDATE leave_requests SET status = 'CANCELLED', cancelled_by = :u, cancelled_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("u", Principals.userIdOrNull(), "now", Clock.now(), "id", id));
        audit.record("LEAVE_CANCELLED", "LEAVE", id, "Cancelled " + l.str("requestNo") + " of " + l.str("fullName") + (reason == null || reason.isBlank() ? "" : ": " + reason), l.lng("branchId"), null);
    }

    @Transactional
    public void adjust(AdjustForm f) {
        Row e = staff.visible(f.employeeId());
        staff.notOwn(e);
        if (f.days() == 0) throw ApiException.badRequest("ZERO_DAYS", "Enter the days to add, or a minus number to take away.");
        Row t = db.require("Leave type", "SELECT name FROM leave_types WHERE tenant_id = :tenantId AND id = :id", map("id", f.leaveTypeId()));
        db.insertDoc("leave_adjustments", map("employee_id", f.employeeId(), "leave_type_id", f.leaveTypeId(), "year", f.year(), "days", f.days(), "reason", f.reason().trim()));
        audit.record("LEAVE_ADJUSTED", "EMPLOYEE", f.employeeId(), (f.days() > 0 ? "Added " : "Took away ") + Math.abs(f.days()) + " day(s) of " + t.str("name") + " " + f.year() + " for " + e.str("fullName") + ": " + f.reason().trim());
    }
}
