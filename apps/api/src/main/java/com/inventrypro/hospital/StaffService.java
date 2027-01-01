package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.UserService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Departments and staff records. */
@Service
@RequiredArgsConstructor
public class StaffService {
    private final TenantDb db;
    private final Staff staff;
    private final Numbers numbers;
    private final UserService users;
    private final AuditService audit;

    public record DepartmentForm(@NotBlank @Pattern(regexp = "[A-Za-z0-9-]{2,20}", message = "Use 2 to 20 letters, digits or hyphens") String code,
                                 @NotBlank @Size(max = 120) String name, Long headEmployeeId, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    /** Creating the sign-in account is part of adding the person: either a link to an existing account, or a new one with roles. */
    public record AccountForm(@NotNull Set<Long> roleIds, @Size(max = 200) String temporaryPassword) {}

    public record EmployeeForm(
            @NotBlank @Size(max = 120) String fullName, @Size(max = 30) String employeeNo, @Size(max = 100) String jobTitle, Long departmentId, Long managerId,
            @NotNull Long branchId, Long userId, @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|LOCUM|INTERN|VOLUNTEER") String employmentType,
            LocalDate hiredOn, @Size(max = 40) String phone, @Email @Size(max = 190) String email, @Pattern(regexp = "FEMALE|MALE|OTHER") String gender,
            @Past LocalDate dateOfBirth, @Size(max = 255) String addressLine, @Size(max = 60) String licenceNo,
            @Size(max = 120) String emergencyName, @Size(max = 40) String emergencyPhone, @Size(max = 60) String emergencyRelationship) {}

    public record StatusForm(@NotBlank @Pattern(regexp = "ACTIVE|SUSPENDED|LEFT") String status, @NotNull LocalDate effectiveOn, @NotBlank @Size(min = 3, max = 255) String reason) {}

    // ------------------------------------------------------------------ departments

    /** Names only, for pickers; every member of staff may choose a department on a request. */
    @Transactional(readOnly = true)
    public List<Row> departments() {
        return db.list("""
                SELECT d.id, d.code, d.name, d.status, d.head_employee_id, h.full_name AS head_name,
                       (SELECT COUNT(*) FROM employees e WHERE e.tenant_id = d.tenant_id AND e.department_id = d.id AND e.status <> 'LEFT') AS staff
                  FROM departments d LEFT JOIN employees h ON h.tenant_id = d.tenant_id AND h.id = d.head_employee_id
                 WHERE d.tenant_id = :tenantId ORDER BY d.status, d.name""");
    }

    @Transactional
    public long saveDepartment(Long id, DepartmentForm f) {
        if (f.headEmployeeId() != null) {
            Row h = db.require("Department head", "SELECT status FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", f.headEmployeeId()));
            if (!"ACTIVE".equals(h.str("status"))) throw ApiException.rule("STAFF_INACTIVE", "Choose an active member of staff to head the department.");
        }
        Map<String, Object> c = map("code", f.code().trim().toUpperCase(), "name", f.name().trim(), "head_employee_id", f.headEmployeeId(),
                "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) {
                id = db.insertDoc("departments", c);
            } else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("UPDATE departments SET code = :code, name = :name, head_employee_id = :head_employee_id, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                        c, "NOT_FOUND", "Department was not found.");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("CODE_IN_USE", "Another department already uses the code " + f.code().trim().toUpperCase() + ".");
        }
        audit.record("DEPARTMENT_SAVED", "DEPARTMENT", id, "Saved department " + f.name().trim());
        return id;
    }

    // ------------------------------------------------------------------ people

    private static final String LIST = """
            e.id, e.employee_no, e.full_name, e.job_title, e.phone, e.email, e.status, e.hired_on, e.employment_type, e.department_id, d.name AS department_name,
            e.branch_id, b.name AS branch_name, e.manager_id, m.full_name AS manager_name, e.user_id, u.email AS user_email, u.status AS user_status, u.last_login_at,
            (SELECT STRING_AGG(r.name, ', ' ORDER BY r.name) FROM user_roles ur JOIN roles r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
              WHERE ur.tenant_id = e.tenant_id AND ur.user_id = e.user_id) AS roles""";
    private static final String FROM = """
             \nFROM employees e LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
              LEFT JOIN branches b ON b.tenant_id = e.tenant_id AND b.id = e.branch_id
              LEFT JOIN employees m ON m.tenant_id = e.tenant_id AND m.id = e.manager_id
              LEFT JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id
             WHERE e.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public PageResult list(String q, Long branchId, Long departmentId, String status, boolean withoutAccount, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.page(LIST, FROM + """
                 \nAND (CAST(:like AS text) IS NULL OR e.full_name ILIKE :like OR e.employee_no ILIKE :like OR e.job_title ILIKE :like OR e.phone ILIKE :like)
                 AND (CAST(:b AS bigint) IS NULL OR e.branch_id = :b) AND (CAST(:d AS bigint) IS NULL OR e.department_id = :d) AND (CAST(:s AS text) IS NULL OR e.status = :s)""" + (withoutAccount ? " AND e.user_id IS NULL" : "") + staff.clause("e"), "e.full_name, e.id",
                staff.scope(map("like", like, "b", branchId, "d", departmentId, "s", status == null || status.isBlank() ? null : status)), page, size);
    }

    /** The full record. Date of birth, address and emergency contact are for HR and for the person themself. */
    @Transactional(readOnly = true)
    public Row get(long id) {
        Row mine = staff.me().orElse(null);
        boolean own = mine != null && mine.lng("id") == id;
        if (!own) staff.visible(id);
        Row e = db.require("Staff member", "SELECT " + LIST + ", e.gender, e.date_of_birth, e.address_line, e.licence_no, e.emergency_name, e.emergency_phone, e.emergency_relationship" + FROM
                + " AND e.id = :id", map("id", id));
        if (!own && !Principals.can("hospital.staff.manage")) {
            for (String k : List.of("dateOfBirth", "addressLine", "emergencyName", "emergencyPhone", "emergencyRelationship")) e.remove(k);
        }
        e.put("history", db.list("""
                SELECT h.from_status, h.to_status, h.effective_on, h.reason, h.created_at, u.full_name AS changed_by_name FROM employee_status_history h
                  LEFT JOIN users u ON u.tenant_id = h.tenant_id AND u.id = h.changed_by WHERE h.tenant_id = :tenantId AND h.employee_id = :id ORDER BY h.id DESC""", map("id", id)));
        return e;
    }

    @Transactional
    public long create(EmployeeForm f, AccountForm account) {
        Long user = f.userId();
        if (account != null) {
            Principals.requirePermission("users.manage", "Your role cannot create sign-in accounts. Save the staff record without one.");
            if (user != null) throw ApiException.badRequest("ACCOUNT_CHOICE", "Link an existing account or create a new one, not both.");
            if (f.email() == null || f.email().isBlank()) throw ApiException.rule("EMAIL_REQUIRED", "Enter an email address to create the sign-in account.");
            user = users.create(new UserService.NewUser(f.fullName(), f.email(), f.phone(), account.roleIds(), false, Set.of(f.branchId()), account.temporaryPassword()));
        }
        check(null, f, user);
        String no = f.employeeNo() == null || f.employeeNo().isBlank() ? numbers.next(DocType.EMPLOYEE) : f.employeeNo().trim();
        Map<String, Object> c = columns(f, user);
        c.put("employee_no", no);
        c.put("status", "ACTIVE");
        long id;
        try {
            id = db.insertDoc("employees", c);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("STAFF_NO_IN_USE", "Another member of staff already has the ID " + no + ".");
        }
        history(id, null, "ACTIVE", f.hiredOn() == null ? staff.today() : f.hiredOn(), "Added to the staff register");
        audit.record("STAFF_ADDED", "EMPLOYEE", id, "Added staff member " + f.fullName().trim() + " (" + no + ")", f.branchId(), null);
        return id;
    }

    /** One form for somebody who signs in: their account, roles and branches, and the staff record that clinical work and attendance need. */
    public record NewAccount(@NotBlank @Size(max = 120) String fullName, @NotBlank @Email @Size(max = 190) String email, @Size(max = 40) String phone, @Size(max = 100) String jobTitle, Long departmentId,
                             @jakarta.validation.constraints.NotEmpty Set<Long> roleIds, boolean allBranches, Set<Long> branchIds, @Size(max = 200) String temporaryPassword) {}

    /** The account's number. A staff record with the same email and no account is linked rather than made twice. */
    @Transactional
    public long account(NewAccount f) {
        long user = users.create(new UserService.NewUser(f.fullName(), f.email(), f.phone(), f.roleIds(), f.allBranches(), f.branchIds(), f.temporaryPassword()));
        long branch = f.allBranches() || f.branchIds() == null || f.branchIds().isEmpty() ? headOffice() : f.branchIds().iterator().next();
        Row known = db.one("SELECT id FROM employees WHERE tenant_id = :tenantId AND lower(email) = lower(:e) AND user_id IS NULL AND status = 'ACTIVE' ORDER BY id LIMIT 1", map("e", f.email().trim())).orElse(null);
        if (known != null) {
            db.update("UPDATE employees SET user_id = :u, job_title = COALESCE(:j, job_title), department_id = COALESCE(:d, department_id), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("u", user, "j", f.jobTitle(), "d", f.departmentId(), "now", Clock.now(), "id", known.lng("id")));
            audit.record("STAFF_UPDATED", "EMPLOYEE", known.lng("id"), "Gave " + f.fullName().trim() + " a sign-in account", branch, null);
        } else record(f.fullName(), f.email(), f.phone(), f.jobTitle(), f.departmentId(), branch, user);
        return user;
    }

    /** Without an address, the one on the staff record is used. Without a temporary password they are invited by email. */
    public record StaffAccount(@Email @Size(max = 190) String email, @jakarta.validation.constraints.NotEmpty Set<Long> roleIds, @Size(max = 200) String temporaryPassword) {}

    /** An account for somebody who is on the staff register without one. Someone who already signs in here is joined to their record and keeps their roles. */
    @Transactional
    public Map<String, Object> giveAccount(long id, StaffAccount f) {
        staff.visible(id);
        Row e = db.require("Staff member", "SELECT full_name, email, phone, branch_id, user_id, status FROM employees WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", e.str("fullName") + " is not an active member of staff.");
        if (e.lng("userId") != null) throw ApiException.conflict("HAS_ACCOUNT", e.str("fullName") + " already has an account.");
        String email = f.email() == null || f.email().isBlank() ? e.str("email") : f.email().trim();
        if (email == null || email.isBlank()) throw ApiException.rule("EMAIL_REQUIRED", "Enter an email address. They sign in with it.");
        Row user = db.one("""
                SELECT u.id, (SELECT x.full_name FROM employees x WHERE x.tenant_id = u.tenant_id AND x.user_id = u.id ORDER BY x.id LIMIT 1) AS taken_by
                  FROM users u WHERE u.tenant_id = :tenantId AND lower(u.email) = lower(:e)""", map("e", email)).orElse(null);
        if (user != null && user.str("takenBy") != null) throw ApiException.conflict("ACCOUNT_LINKED", user.str("takenBy") + " already signs in with " + email + ". Each person needs their own address.");
        long account = user != null ? user.lng("id") : users.createForStaff(new UserService.NewUser(e.str("fullName"), email, e.str("phone"), f.roleIds(), false, Set.of(e.lng("branchId")), f.temporaryPassword()));
        db.update("UPDATE employees SET user_id = :u, email = :e, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("u", account, "e", email, "now", Clock.now(), "id", id));
        audit.record("STAFF_UPDATED", "EMPLOYEE", id, (user == null ? "Gave " + e.str("fullName") + " a sign-in account" : "Joined " + e.str("fullName") + " to the account they already had"), e.lng("branchId"), null);
        return map("id", id, "joined", user != null);
    }

    /** What a list of staff is compared with, so that nobody is added twice. */
    @Transactional(readOnly = true)
    public List<Row> register() {
        return db.list("SELECT id, employee_no, full_name, email, phone, date_of_birth FROM employees WHERE tenant_id = :tenantId ORDER BY id");
    }

    @Transactional(readOnly = true)
    public List<Row> sites() {
        return db.list("SELECT id, name FROM branches WHERE tenant_id = :tenantId ORDER BY id");
    }

    public record SelfForm(@NotBlank @Size(max = 100) String jobTitle, Long departmentId, Long branchId) {}

    /** The owner, or an administrator, as a member of staff: needed to be booked, to see patients and to sign notes. */
    @Transactional
    public long self(SelfForm f) {
        if (staff.me().isPresent()) throw ApiException.conflict("ALREADY_STAFF", "You already have a staff record.");
        var me = Principals.require();
        return record(me.name(), me.email(), null, f.jobTitle(), f.departmentId(), f.branchId() == null ? headOffice() : f.branchId(), me.userId());
    }

    private long headOffice() {
        return db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId ORDER BY is_head_office DESC, id LIMIT 1", map()).lng("id");
    }

    private long record(String name, String email, String phone, String title, Long department, long branch, long user) {
        return create(new EmployeeForm(name, null, title, department, null, branch, user, null, staff.today(), phone, email, null, null, null, null, null, null, null), null);
    }

    @Transactional
    public void update(long id, EmployeeForm f) {
        Row before = staff.visible(id);
        check(id, f, f.userId());
        Map<String, Object> c = columns(f, f.userId());
        c.put("employee_no", f.employeeNo() == null || f.employeeNo().isBlank() ? before.str("employeeNo") : f.employeeNo().trim());
        StringBuilder set = new StringBuilder();
        c.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        c.put("id", id);
        c.put("now", Clock.now());
        try {
            db.update("UPDATE employees SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("STAFF_NO_IN_USE", "Another member of staff already has that ID.");
        }
        audit.record("STAFF_UPDATED", "EMPLOYEE", id, "Updated staff member " + f.fullName().trim(), f.branchId(),
                Objects.equals(before.lng("departmentId"), f.departmentId()) ? null : map("departmentBefore", before.lng("departmentId"), "departmentAfter", f.departmentId()));
    }

    /** Suspends, reinstates or records that somebody left. Leaving or suspension also stops their account. */
    @Transactional
    public void setStatus(long id, StatusForm f) {
        Row e = staff.visible(id);
        staff.notOwn(e);
        if (e.str("status").equals(f.status())) throw ApiException.conflict("STATUS_UNCHANGED", e.str("fullName") + " already has that status.");
        db.update("UPDATE employees SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", f.status(), "now", Clock.now(), "id", id));
        history(id, e.str("status"), f.status(), f.effectiveOn(), f.reason());
        if (!"ACTIVE".equals(f.status())) {
            db.update("UPDATE shift_assignments SET status = 'CANCELLED', updated_at = :now WHERE tenant_id = :tenantId AND employee_id = :e AND status = 'SCHEDULED' AND starts_at > :now",
                    map("now", Clock.now(), "e", id));
            db.update("UPDATE departments SET head_employee_id = NULL, updated_at = :now WHERE tenant_id = :tenantId AND head_employee_id = :e", map("now", Clock.now(), "e", id));
            if (e.lng("userId") != null) users.stopAccount(e.lng("userId"));
        }
        audit.record("STAFF_STATUS", "EMPLOYEE", id, e.str("fullName") + " is now " + f.status().toLowerCase() + " from " + f.effectiveOn() + ": " + f.reason(), e.lng("branchId"), null);
    }

    private void history(long id, String from, String to, LocalDate on, String reason) {
        db.insert("employee_status_history", map("employee_id", id, "from_status", from, "to_status", to, "effective_on", on, "reason", reason,
                "changed_by", Principals.userIdOrNull(), "created_at", Clock.now()));
    }

    private void check(Long id, EmployeeForm f, Long userId) {
        if (!Principals.can("users.manage")) Principals.requireBranch(f.branchId());
        db.require("Site", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", f.branchId()));
        if (f.departmentId() != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", f.departmentId()));
        if (userId != null) {
            db.require("User account", "SELECT id FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", userId));
            if (db.count("SELECT COUNT(*) FROM employees WHERE tenant_id = :tenantId AND user_id = :u AND id <> :id", map("u", userId, "id", id == null ? 0 : id)) > 0) {
                throw ApiException.conflict("ACCOUNT_LINKED", "That account already belongs to another member of staff.");
            }
        }
        // A reporting line must never lead back to the same person.
        Set<Long> seen = new HashSet<>();
        Long m = f.managerId();
        while (m != null) {
            if (m.equals(id) || !seen.add(m)) throw ApiException.rule("REPORTING_LOOP", "That reporting line leads back to the same person. Choose another manager.");
            m = db.require("Manager", "SELECT manager_id FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", m)).lng("managerId");
        }
    }

    private static Map<String, Object> columns(EmployeeForm f, Long user) {
        return map("full_name", f.fullName().trim(), "job_title", f.jobTitle(), "department_id", f.departmentId(), "manager_id", f.managerId(), "branch_id", f.branchId(),
                "user_id", user, "employment_type", f.employmentType(), "hired_on", f.hiredOn(), "phone", f.phone(), "email", f.email() == null || f.email().isBlank() ? null : f.email().trim(),
                "gender", f.gender(), "date_of_birth", f.dateOfBirth(), "address_line", f.addressLine(), "licence_no", f.licenceNo(),
                "emergency_name", f.emergencyName(), "emergency_phone", f.emergencyPhone(), "emergency_relationship", f.emergencyRelationship());
    }
}
