package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One shift passing its patients to the next. The system fills in what it knows; the nurse adds what it cannot. */
@Service
@RequiredArgsConstructor
public class HandoverService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Numbers numbers;
    private final NotificationService notifications;

    @Transactional(readOnly = true)
    public Map<String, Object> prepare(long wardId) {
        Row w = ward(wardId);
        Map<String, Object> p = map("w", wardId, "now", Clock.now(), "soon", Clock.now().plusSeconds(4 * 3600), "since", Clock.now().minusSeconds(12 * 3600), "store", w.lng("warehouseId"));
        List<Row> patients = db.list("""
                SELECT p.id AS patient_id, p.patient_no, p.full_name, b.label AS bed_label, a.admitted_at, a.reason, a.source, COALESCE(p.allergies, '') AS allergies, (SELECT string_agg(y.substance, ', ') FROM patient_allergies y WHERE y.tenant_id = p.tenant_id AND y.patient_id = p.id AND y.status = 'ACTIVE') AS allergy_list,
                       (SELECT string_agg(g.title, ', ') FROM diagnoses g WHERE g.tenant_id = p.tenant_id AND g.patient_id = p.id AND g.status IN ('ACTIVE','CHRONIC')) AS diagnoses,
                       (SELECT string_agg(z.label || ' ' || trim_scale(z.value) || COALESCE(' ' || z.unit, ''), ', ') FROM (SELECT DISTINCT ON (o.code) o.label, o.value, o.unit FROM observations o WHERE o.tenant_id = p.tenant_id AND o.patient_id = p.id AND o.taken_at >= :since AND NOT EXISTS (SELECT 1 FROM observations c WHERE c.tenant_id = o.tenant_id AND c.corrects_id = o.id) ORDER BY o.code, o.taken_at DESC, o.id DESC) z) AS vitals,
                       (SELECT COUNT(*) FROM medication_doses d WHERE d.tenant_id = p.tenant_id AND d.patient_id = p.id AND d.status = 'DUE' AND d.due_at < :now) AS doses_late, (SELECT string_agg(l.medicine_name || ' at ' || to_char(d.due_at AT TIME ZONE 'UTC' AT TIME ZONE :zone, 'HH24:MI'), ', ' ORDER BY d.due_at) FROM medication_doses d JOIN medication_lines l ON l.tenant_id = d.tenant_id AND l.id = d.line_id WHERE d.tenant_id = p.tenant_id AND d.patient_id = p.id AND d.status = 'DUE' AND d.due_at < :soon) AS doses_next,
                       (SELECT string_agg(i.test_name, ', ') FROM lab_items i WHERE i.tenant_id = p.tenant_id AND i.patient_id = p.id AND i.status NOT IN ('RELEASED','CANCELLED')) AS tests_waiting,
                       (SELECT string_agg(l.medicine_name, ', ') FROM medication_lines l WHERE l.tenant_id = p.tenant_id AND l.patient_id = p.id AND l.created_at >= :since) AS new_medicines, (SELECT string_agg(x.concern, '; ') FROM escalations x WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.status = 'OPEN') AS concerns
                  FROM admissions a JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id LEFT JOIN beds b ON b.tenant_id = a.tenant_id AND b.id = a.bed_id WHERE a.tenant_id = :tenantId AND a.ward_id = :w AND a.status = 'ADMITTED' ORDER BY b.label, p.full_name""", with(p, "zone", staff.zone().getId()));
        List<Row> low = w.lng("warehouseId") == null ? List.of() : db.list("SELECT i.name, b.quantity, u.code AS unit_code, i.reorder_level FROM stock_balances b JOIN products i ON i.tenant_id = b.tenant_id AND i.id = b.product_id JOIN units u ON u.tenant_id = i.tenant_id AND u.id = i.base_unit_id WHERE b.tenant_id = :tenantId AND b.warehouse_id = :store AND b.quantity <= 5 ORDER BY b.quantity LIMIT 30", p);
        return map("ward", w, "patients", patients, "lowStock", low, "colleagues", db.list("SELECT e.id, e.full_name, e.job_title FROM employees e WHERE e.tenant_id = :tenantId AND e.status = 'ACTIVE' AND e.user_id IS NOT NULL AND (e.department_id = :d OR EXISTS (SELECT 1 FROM ward_assignments x WHERE x.tenant_id = e.tenant_id AND x.ward_id = :w AND x.employee_id = e.id AND (x.to_date IS NULL OR x.to_date >= :t))) AND e.id <> :me ORDER BY e.full_name", map("d", Objects.requireNonNullElse(w.lng("departmentId"), 0L), "w", wardId, "t", staff.today(), "me", Objects.requireNonNullElse(clinic.employee(), 0L))));
    }

    private static Map<String, Object> with(Map<String, Object> m, String k, Object v) {
        m.put(k, v);
        return m;
    }

    private Row ward(long id) {
        Row w = db.require("Ward", "SELECT id, name, kind, department_id, warehouse_id FROM wards WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        Row me = staff.requireMe();
        if (!Objects.equals(w.lng("departmentId"), me.lng("departmentId")) && db.count("SELECT COUNT(*) FROM ward_assignments WHERE tenant_id = :tenantId AND ward_id = :w AND employee_id = :e AND from_date <= :t AND (to_date IS NULL OR to_date >= :t)", map("w", id, "e", me.lng("id"), "t", staff.today())) == 0) throw ApiException.forbidden("NOT_YOUR_WARD", "You are not assigned to this ward.");
        return w;
    }

    public record HandoverForm(@NotNull Long wardId, @NotNull Long toEmployeeId, @Size(max = 4000) String observations, @Size(max = 4000) String unresolved, @Size(max = 4000) String followUp, @Size(max = 2000) String stockIssues) {}

    @Transactional
    public DocRef submit(HandoverForm f) {
        Row me = staff.requireMe(), to = clinic.person(f.toEmployeeId());
        if (me.lng("id").equals(f.toEmployeeId())) throw ApiException.rule("SAME_PERSON", "Choose the colleague taking over.");
        Map<String, Object> now = prepare(f.wardId());
        now.remove("colleagues");
        Row shift = db.one("SELECT sa.shift_id FROM attendance_records a JOIN shift_assignments sa ON sa.tenant_id = a.tenant_id AND sa.id = a.assignment_id WHERE a.tenant_id = :tenantId AND a.employee_id = :e AND a.status = 'OPEN' LIMIT 1", map("e", me.lng("id"))).orElse(null);
        String no = numbers.next(DocType.HANDOVER);
        long id = db.insert("handovers", map("handover_no", no, "ward_id", f.wardId(), "shift_id", shift == null ? null : shift.lng("shiftId"), "handover_on", staff.today(), "from_employee_id", me.lng("id"), "from_name", me.str("fullName"), "to_employee_id", f.toEmployeeId(), "to_name", to.str("fullName"), "snapshot", SqlRows.json(now),
                "observations", Clinic.text(f.observations()), "unresolved", Clinic.text(f.unresolved()), "follow_up", Clinic.text(f.followUp()), "stock_issues", Clinic.text(f.stockIssues()), "status", "SUBMITTED", "created_at", Clock.now(), "updated_at", Clock.now()));
        clinic.event("HANDOVER", id, "SUBMITTED", null, "SUBMITTED", null);
        if (to.lng("userId") != null) notifications.sendTo(List.of(to.lng("userId")), NotificationEvent.HANDOVER_WAITING, "INFO", "A ward handover is waiting for you", no + " from " + me.str("fullName") + ".", "/hospital/clinical/handover?open=" + id, null);
        return new DocRef(id, no);
    }

    /** Only the person taking over can accept, and may add what they found different. */
    @Transactional
    public void acknowledge(long id, String note) {
        Row h = db.require("Handover", "SELECT * FROM handovers WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (!Objects.equals(h.lng("toEmployeeId"), staff.requireMe().lng("id"))) throw ApiException.forbidden("NOT_YOURS", "Only " + h.str("toName") + " can accept this handover.");
        if ("ACKNOWLEDGED".equals(h.str("status"))) throw ApiException.conflict("ALREADY_ACCEPTED", "You have already accepted this handover.");
        db.update("UPDATE handovers SET status = 'ACKNOWLEDGED', acknowledged_at = :now, acknowledge_note = :n, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "n", Clinic.text(note), "id", id));
        clinic.event("HANDOVER", id, "ACKNOWLEDGED", "SUBMITTED", "ACKNOWLEDGED", note);
    }

    @Transactional(readOnly = true)
    public List<Row> list(Long wardId) {
        Long me = Objects.requireNonNullElse(clinic.employee(), 0L);
        return db.list("""
                SELECT h.*, w.name AS ward_name, (h.to_employee_id = :me) AS mine FROM handovers h JOIN wards w ON w.tenant_id = h.tenant_id AND w.id = h.ward_id WHERE h.tenant_id = :tenantId AND (CAST(:w AS bigint) IS NULL OR h.ward_id = :w)
                   AND (h.from_employee_id = :me OR h.to_employee_id = :me OR w.department_id = (SELECT e.department_id FROM employees e WHERE e.tenant_id = h.tenant_id AND e.id = :me) OR EXISTS (SELECT 1 FROM ward_assignments x WHERE x.tenant_id = h.tenant_id AND x.ward_id = h.ward_id AND x.employee_id = :me)) ORDER BY h.status = 'SUBMITTED' DESC, h.id DESC LIMIT 100""", map("me", me, "w", wardId));
    }
}
