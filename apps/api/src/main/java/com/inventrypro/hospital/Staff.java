package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Who the signed-in person is as a member of staff, and whose records they may see. Hospital-wide roles see everybody; a
 * department head sees the departments they lead; anybody else with a view permission sees their own department.
 */
@Component
@RequiredArgsConstructor
public class Staff {
    private static final List<String> HOSPITAL_WIDE = List.of("hospital.staff.manage", "hospital.attendance.manage", "hospital.leave.manage", "hospital.reports.view", "audit.view");

    private final TenantDb db;
    private final OrgSettings settings;

    /** The staff record linked to the signed-in account, if there is one. */
    public Optional<Row> me() {
        Long user = Principals.userIdOrNull();
        if (user == null) return Optional.empty();
        return db.one("""
                SELECT e.id, e.employee_no, e.full_name, e.department_id, e.branch_id, e.status, d.name AS department_name
                  FROM employees e LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                 WHERE e.tenant_id = :tenantId AND e.user_id = :u ORDER BY e.status, e.id LIMIT 1""", map("u", user));
    }

    public Row requireMe() {
        Row e = me().orElseThrow(() -> ApiException.rule("NO_STAFF_RECORD", "Your account is not linked to a staff record yet. Ask HR to link it."));
        if (!"ACTIVE".equals(e.str("status"))) throw ApiException.rule("STAFF_INACTIVE", "Your staff record is not active. Ask HR.");
        return e;
    }

    /** Null means every department. Otherwise only these; the set may be empty. */
    public Set<Long> visibleDepartments() {
        AuthPrincipal p = Principals.current().orElse(null);
        if (p == null || p.owner() || p.type() != AuthPrincipal.Type.USER || HOSPITAL_WIDE.stream().anyMatch(p::can)) return null;
        Row me = me().orElse(null);
        if (me == null) return Set.of();
        Set<Long> heads = db.list("SELECT id FROM departments WHERE tenant_id = :tenantId AND head_employee_id = :e", map("e", me.lng("id"))).stream()
                .map(r -> r.lng("id")).collect(Collectors.toSet());
        if (!heads.isEmpty()) return heads;
        return me.lng("departmentId") == null ? Set.of() : Set.of(me.lng("departmentId"));
    }

    /** SQL limiting an employee alias to the people the reader may see. Use with {@link #scope(Map)}. */
    public String clause(String employeeAlias) {
        return visibleDepartments() == null ? "" : " AND " + employeeAlias + ".department_id IN (:scopeDepartments)";
    }

    public Map<String, Object> scope(Map<String, Object> params) {
        Set<Long> d = visibleDepartments();
        params.put("scopeDepartments", d == null || d.isEmpty() ? List.of(0L) : List.copyOf(d));
        return params;
    }

    /** An employee the signed-in person may manage, or "not found". */
    public Row visible(long employeeId) {
        return db.require("Staff member", """
                SELECT e.id, e.employee_no, e.full_name, e.department_id, e.branch_id, e.user_id, e.status FROM employees e
                 WHERE e.tenant_id = :tenantId AND e.id = :id""" + clause("e"), scope(map("id", employeeId)));
    }

    /** Refuses decisions about one's own records: nobody approves their own leave or attendance. */
    public void notOwn(Row employee) {
        Long user = Principals.userIdOrNull();
        if (user != null && user.equals(employee.lng("userId"))) {
            throw ApiException.forbidden("OWN_RECORD", "You cannot decide on your own request. Another supervisor must do it.");
        }
    }

    /** User accounts of the people who supervise an employee: their manager, department head, then holders of a permission. */
    public List<Long> supervisors(long employeeId, String permission) {
        return db.list("""
                SELECT DISTINCT u.id FROM employees e
                  LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = e.department_id
                  JOIN employees s ON s.tenant_id = e.tenant_id AND s.id IN (e.manager_id, d.head_employee_id) AND s.id <> e.id
                  JOIN users u ON u.tenant_id = s.tenant_id AND u.id = s.user_id AND u.status = 'ACTIVE'
                 WHERE e.tenant_id = :tenantId AND e.id = :id
                   AND (u.is_owner OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                         WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND rp.permission_code = :p))""", map("id", employeeId, "p", permission))
                .stream().map(r -> r.lng("id")).toList();
    }

    public java.time.LocalDate today() {
        return settings.today();
    }

    public java.time.ZoneId zone() {
        return java.time.ZoneId.of(settings.current().getTimezone());
    }

    public String actor() {
        return Principals.current().map(AuthPrincipal::name).orElse("InventryPro");
    }
}
