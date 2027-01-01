package com.inventrypro.hospital.care;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Units of blood from the donor or blood service to the patient. Nothing leaves quarantine before its tests are recorded as clear,
 * nothing is released without a laboratory cross-match, and two people check it at the bedside. The system states no medical rules
 * of its own: when the groups differ it asks the laboratory to say why the unit is right.
 */
@Service
@RequiredArgsConstructor
public class BloodBankService {
    static final String GROUP = "A\\+|A-|B\\+|B-|AB\\+|AB-|O\\+|O-", COMPONENT = "WHOLE|RED_CELLS|PLASMA|PLATELETS|CRYO";

    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;

    public record UnitForm(@NotBlank @Size(max = 60) String unitNo, @NotNull @Pattern(regexp = GROUP) String bloodGroup, @NotNull @Pattern(regexp = COMPONENT) String component, @Min(1) @Max(2000) Integer volumeMl, @NotNull @Pattern(regexp = "DONOR|REPLACEMENT|BLOOD_SERVICE") String source,
                           @Size(max = 160) String sourceName, @Size(max = 80) String donorRef, @NotNull LocalDate collectedOn, @NotNull LocalDate expiresOn) {}

    public record Test(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 80) String result, boolean clear) {}

    public record ScreenForm(@NotEmpty @Size(max = 20) List<@Valid Test> tests, boolean groupConfirmed) {}

    public record RequestForm(@NotNull Long patientId, @Pattern(regexp = GROUP) String bloodGroup, @NotNull @Pattern(regexp = COMPONENT) String component, @Min(1) @Max(50) int units, @Pattern(regexp = "ROUTINE|URGENT|EMERGENCY") String urgency, @NotBlank @Size(min = 3, max = 500) String reason, LocalDateTime neededAt) {}

    public record MatchForm(@NotNull Long unitId, boolean compatible, @Size(max = 500) String groupNote) {}

    public record GiveForm(@NotNull Long checkedById) {}

    public record EndForm(@Size(max = 1000) String reaction) {}

    @Transactional(readOnly = true)
    public Map<String, Object> stock(String status) {
        LocalDate today = staff.today();
        return map("units", db.list("SELECT u.*, i.id AS issue_id, p.full_name AS patient_name FROM blood_units u LEFT JOIN blood_issues i ON i.tenant_id = u.tenant_id AND i.unit_id = u.id AND i.status IN ('RESERVED','ISSUED') LEFT JOIN patients p ON p.tenant_id = i.tenant_id AND p.id = i.patient_id"
                        + " WHERE u.tenant_id = :tenantId AND (CAST(:s AS text) IS NULL AND u.status NOT IN ('TRANSFUSED','DISCARDED') OR u.status = :s) ORDER BY u.expires_on, u.id LIMIT 1000", map("s", Clinic.text(status))),
                "groups", db.list("SELECT blood_group, component, COUNT(*) AS units, MIN(expires_on) AS first_expiry FROM blood_units WHERE tenant_id = :tenantId AND status = 'AVAILABLE' AND expires_on >= :d GROUP BY 1, 2 ORDER BY 1, 2", map("d", today)),
                "expiring", db.count("SELECT COUNT(*) FROM blood_units WHERE tenant_id = :tenantId AND status IN ('QUARANTINE','AVAILABLE','RESERVED') AND expires_on <= :d", map("d", today.plusDays(7))), "today", today);
    }

    @Transactional
    public long receive(UnitForm f) {
        LocalDate today = staff.today();
        if (f.collectedOn().isAfter(today) || !f.expiresOn().isAfter(f.collectedOn())) throw ApiException.rule("DATES", "Check the dates on the bag.");
        if (f.expiresOn().isBefore(today)) throw ApiException.rule("EXPIRED", "This unit has expired.");
        try {
            long id = db.insertDoc("blood_units", map("unit_no", f.unitNo().trim(), "blood_group", f.bloodGroup(), "component", f.component(), "volume_ml", f.volumeMl(), "source", f.source(), "source_name", Clinic.text(f.sourceName()), "donor_ref", Clinic.text(f.donorRef()), "collected_on", f.collectedOn(), "expires_on", f.expiresOn(), "status", "QUARANTINE", "screening", SqlRows.json(List.of())));
            clinic.event("BLOOD_UNIT", id, "RECEIVED", null, "QUARANTINE", f.bloodGroup() + " " + f.component());
            audit.record("BLOOD_RECEIVED", "BLOOD_UNIT", id, staff.actor() + " received blood unit " + f.unitNo().trim());
            return id;
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("UNIT_EXISTS", "A unit with that number is already recorded.");
        }
    }

    private Row unit(long id) {
        return db.require("Blood unit", "SELECT * FROM blood_units WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }

    private void move(Row u, String to, String action, String note) {
        db.update("UPDATE blood_units SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "now", Clock.now(), "id", u.lng("id")));
        clinic.event("BLOOD_UNIT", u.lng("id"), action, u.str("status"), to, note);
    }

    /** Any test that is not clear takes the unit out for good. */
    @Transactional
    public void screen(long id, ScreenForm f) {
        Row u = unit(id);
        if (!"QUARANTINE".equals(u.str("status"))) throw ApiException.conflict("ALREADY_TESTED", "This unit's tests were already recorded.");
        boolean clear = f.tests().stream().allMatch(Test::clear);
        if (clear && !f.groupConfirmed()) throw ApiException.rule("CONFIRM_GROUP", "Confirm that the blood group was tested and matches the label.");
        db.update("UPDATE blood_units SET screening = CAST(:t AS jsonb), screened_by_name = :by, screened_at = :now, discard_reason = :r WHERE tenant_id = :tenantId AND id = :id",
                map("t", f.tests().stream().map(t -> "{\"name\":" + quote(t.name()) + ",\"result\":" + quote(t.result()) + ",\"clear\":" + t.clear() + "}").collect(java.util.stream.Collectors.joining(",", "[", "]")), "by", staff.actor(), "now", Clock.now(), "r", clear ? null : "Failed its tests", "id", id));
        move(u, clear ? "AVAILABLE" : "DISCARDED", clear ? "CLEARED" : "FAILED_TESTS", f.tests().stream().map(t -> t.name() + ": " + t.result()).collect(java.util.stream.Collectors.joining(", ")));
        audit.record("BLOOD_TESTED", "BLOOD_UNIT", id, staff.actor() + " recorded the tests of blood unit " + u.str("unitNo") + (clear ? ": clear" : ": not clear, discarded"));
    }

    private static String quote(String s) {
        return com.fasterxml.jackson.databind.node.TextNode.valueOf(s.trim()).toString();
    }

    @Transactional
    public void discard(long id, String reason) {
        Row u = unit(id);
        if (!List.of("QUARANTINE", "AVAILABLE").contains(u.str("status"))) throw ApiException.conflict("UNIT_BUSY", "This unit is kept or given out for a patient. Take it back first.");
        db.update("UPDATE blood_units SET discard_reason = :r WHERE tenant_id = :tenantId AND id = :id", map("r", reason.trim(), "id", id));
        move(u, "DISCARDED", "DISCARDED", reason.trim());
        audit.record("BLOOD_DISCARDED", "BLOOD_UNIT", id, staff.actor() + " discarded blood unit " + u.str("unitNo") + ": " + reason.trim());
    }

    @Transactional(readOnly = true)
    public Row unitDetails(long id) {
        return db.require("Blood unit", "SELECT * FROM blood_units WHERE tenant_id = :tenantId AND id = :id", map("id", id)).with("history", clinic.events("BLOOD_UNIT", id));
    }

    // ------------------------------------------------------------------ asking and matching

    @Transactional
    public DocRef ask(RequestForm f) {
        clinic.chart(f.patientId());
        Row p = clinic.active(f.patientId());
        String no = numbers.next(DocType.BLOOD_REQUEST), group = f.bloodGroup() != null ? f.bloodGroup() : p.str("bloodGroup");
        long id = db.insertDoc("blood_requests", map("request_no", no, "patient_id", f.patientId(), "blood_group", group != null && group.matches(GROUP) ? group : null, "component", f.component(), "units", f.units(), "urgency", f.urgency() == null ? "ROUTINE" : f.urgency(), "reason", f.reason().trim(),
                "needed_at", f.neededAt() == null ? null : clinic.at(f.neededAt().toLocalDate(), f.neededAt().toLocalTime()), "status", "OPEN", "requested_by_name", staff.actor()));
        clinic.event("BLOOD_REQUEST", id, "REQUESTED", null, "OPEN", f.units() + " " + f.component());
        audit.record("BLOOD_REQUESTED", "PATIENT", f.patientId(), staff.actor() + " requested blood for " + p.str("patientNo") + ". " + no);
        notifications.sendToOthers(NotificationEvent.BLOOD_REQUESTED, "EMERGENCY".equals(f.urgency()) ? "CRITICAL" : "INFO", "EMERGENCY".equals(f.urgency()) ? "Emergency: blood was requested" : "Blood was requested", no + ".", "/hospital/blood?tab=requests", null);
        return new DocRef(id, no);
    }

    /** People who run the blood bank see every request; others see those of their own patients. */
    @Transactional(readOnly = true)
    public List<Row> requests(String status, Long patientId) {
        boolean all = Principals.can("blood.manage");
        return db.list("SELECT r.*, p.full_name AS patient_name, p.patient_no, p.sex, p.date_of_birth, k.name AS ward_name, b.label AS bed_label FROM blood_requests r JOIN patients p ON p.tenant_id = r.tenant_id AND p.id = r.patient_id LEFT JOIN admissions a ON a.tenant_id = r.tenant_id AND a.patient_id = r.patient_id AND a.status = 'ADMITTED'"
                + " LEFT JOIN wards k ON k.tenant_id = a.tenant_id AND k.id = a.ward_id LEFT JOIN beds b ON b.tenant_id = a.tenant_id AND b.id = a.bed_id WHERE r.tenant_id = :tenantId AND (CAST(:s AS text) IS NULL OR r.status = :s) AND (CAST(:p AS bigint) IS NULL OR r.patient_id = :p)" + (all ? "" : clinic.only())
                + " ORDER BY r.status = 'OPEN' DESC, CASE r.urgency WHEN 'EMERGENCY' THEN 0 WHEN 'URGENT' THEN 1 ELSE 2 END, r.id DESC LIMIT 300", clinic.reader(map("s", Clinic.text(status), "p", patientId))).stream().map(this::withIssues).toList();
    }

    private Row withIssues(Row r) {
        return r.with("issues", db.list("SELECT i.*, u.unit_no, u.blood_group, u.component, u.expires_on FROM blood_issues i JOIN blood_units u ON u.tenant_id = i.tenant_id AND u.id = i.unit_id WHERE i.tenant_id = :tenantId AND i.request_id = :id ORDER BY i.id", map("id", r.lng("id"))));
    }

    private Row request(long id) {
        return db.require("Request", "SELECT r.*, p.full_name AS patient_name FROM blood_requests r JOIN patients p ON p.tenant_id = r.tenant_id AND p.id = r.patient_id WHERE r.tenant_id = :tenantId AND r.id = :id FOR UPDATE OF r", map("id", id));
    }

    /** The laboratory's cross-match. A compatible unit is kept for the patient; the other result stays on record. */
    @Transactional
    public long match(long requestId, MatchForm f) {
        Row r = request(requestId);
        if (!"OPEN".equals(r.str("status"))) throw ApiException.conflict("REQUEST_CLOSED", "This request is not open.");
        Row u = unit(f.unitId());
        if (!"AVAILABLE".equals(u.str("status"))) throw ApiException.conflict("UNIT_BUSY", "That unit is not available.");
        if (u.date("expiresOn").isBefore(staff.today())) throw ApiException.rule("EXPIRED", "That unit has expired. Discard it.");
        if (!u.str("component").equals(r.str("component"))) throw ApiException.rule("COMPONENT", "The request is for another blood product.");
        String note = Clinic.text(f.groupNote());
        if (f.compatible() && !u.str("bloodGroup").equals(r.str("bloodGroup")) && note == null) throw ApiException.rule("GROUP_DIFFERS", "The unit is " + u.str("bloodGroup") + " and the patient is " + (r.str("bloodGroup") == null ? "not grouped on record" : r.str("bloodGroup")) + ". Say why this unit is right for the patient.");
        long id = db.insertDoc("blood_issues", map("request_id", requestId, "unit_id", f.unitId(), "patient_id", r.lng("patientId"), "crossmatch", f.compatible() ? "COMPATIBLE" : "INCOMPATIBLE", "crossmatched_by_name", staff.actor(), "group_note", note, "status", f.compatible() ? "RESERVED" : "REFUSED"));
        if (f.compatible()) move(u, "RESERVED", "RESERVED", r.str("requestNo"));
        else clinic.event("BLOOD_UNIT", u.lng("id"), "NOT_COMPATIBLE", u.str("status"), u.str("status"), r.str("requestNo"));
        fill(requestId);
        audit.record("BLOOD_MATCHED", "BLOOD_REQUEST", requestId, staff.actor() + " cross-matched unit " + u.str("unitNo") + " for " + r.str("requestNo") + ": " + (f.compatible() ? "compatible" : "not compatible"));
        return id;
    }

    /** A request is filled once as many units as asked are kept for, given out or given to the patient. */
    private void fill(long requestId) {
        db.update("UPDATE blood_requests r SET status = CASE WHEN (SELECT COUNT(*) FROM blood_issues i WHERE i.tenant_id = r.tenant_id AND i.request_id = r.id AND i.status IN ('RESERVED','ISSUED','TRANSFUSED')) >= r.units THEN 'FILLED' ELSE 'OPEN' END, updated_at = :now WHERE r.tenant_id = :tenantId AND r.id = :id AND r.status <> 'CLOSED'", map("now", Clock.now(), "id", requestId));
    }

    @Transactional
    public void close(long id, String reason) {
        Row r = request(id);
        if (!Principals.can("blood.manage") && !Objects.equals(r.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_YOURS", "Only the person who asked, or the blood bank, can close this.");
        if (db.count("SELECT COUNT(*) FROM blood_issues WHERE tenant_id = :tenantId AND request_id = :id AND status IN ('RESERVED','ISSUED')", map("id", id)) > 0) throw ApiException.rule("UNITS_OUT", "Take back the units kept or given out for this request first.");
        db.updateOne("UPDATE blood_requests SET status = 'CLOSED', close_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND status <> 'CLOSED'", map("r", reason.trim(), "now", Clock.now(), "id", id), "REQUEST_CLOSED", "This request is already closed.");
        clinic.event("BLOOD_REQUEST", id, "CLOSED", r.str("status"), "CLOSED", reason.trim());
    }

    private Row issue(long id) {
        return db.require("Issue", "SELECT i.*, u.unit_no, u.expires_on, r.request_no FROM blood_issues i JOIN blood_units u ON u.tenant_id = i.tenant_id AND u.id = i.unit_id JOIN blood_requests r ON r.tenant_id = i.tenant_id AND r.id = i.request_id WHERE i.tenant_id = :tenantId AND i.id = :id FOR UPDATE OF i", map("id", id));
    }

    private void step(long id, String sql, Map<String, Object> p) {
        p.put("id", id);
        p.put("now", Clock.now());
        db.update("UPDATE blood_issues SET " + sql + ", updated_at = :now WHERE tenant_id = :tenantId AND id = :id", p);
    }

    @Transactional
    public void handOver(long id, String receivedBy) {
        Row i = issue(id);
        if (!"RESERVED".equals(i.str("status"))) throw ApiException.conflict("NOT_RESERVED", "This unit is not waiting to be given out.");
        if (i.date("expiresOn").isBefore(staff.today())) throw ApiException.rule("EXPIRED", "This unit has expired.");
        step(id, "status = 'ISSUED', issued_at = :now, issued_by_name = :by, received_by_name = :r", map("by", staff.actor(), "r", receivedBy.trim()));
        move(unit(i.lng("unitId")), "ISSUED", "ISSUED", "To " + receivedBy.trim());
        audit.record("BLOOD_ISSUED", "BLOOD_REQUEST", i.lng("requestId"), staff.actor() + " gave out unit " + i.str("unitNo") + " to " + receivedBy.trim());
    }

    /** Kept but not needed, or brought back unused. The blood bank decides whether it can be used for somebody else. */
    @Transactional
    public void takeBack(long id, boolean usable, String reason) {
        Row i = issue(id);
        if (!List.of("RESERVED", "ISSUED").contains(i.str("status")) || i.get("startedAt") != null) throw ApiException.conflict("CANNOT_RETURN", "This unit cannot be taken back.");
        boolean out = "ISSUED".equals(i.str("status"));
        step(id, "status = :s", map("s", out ? "RETURNED" : "RELEASED"));
        Row u = unit(i.lng("unitId"));
        if (!usable) db.update("UPDATE blood_units SET discard_reason = :r WHERE tenant_id = :tenantId AND id = :id", map("r", reason.trim(), "id", u.lng("id")));
        move(u, usable ? "AVAILABLE" : "DISCARDED", out ? "RETURNED" : "RELEASED", reason.trim());
        fill(i.lng("requestId"));
        audit.record("BLOOD_RETURNED", "BLOOD_REQUEST", i.lng("requestId"), staff.actor() + " took back unit " + i.str("unitNo") + ": " + reason.trim());
    }

    /** At the bedside, by two people: the one signed in and a second member of staff. */
    @Transactional
    public void start(long id, GiveForm f) {
        Row i = issue(id);
        clinic.chart(i.lng("patientId"));
        if (!"ISSUED".equals(i.str("status")) || i.get("startedAt") != null) throw ApiException.conflict("NOT_ISSUED", "This unit is not waiting to be given.");
        if (i.date("expiresOn").isBefore(staff.today())) throw ApiException.rule("EXPIRED", "This unit has expired. Send it back to the blood bank.");
        Row second = clinic.person(f.checkedById());
        if (Objects.equals(second.lng("userId"), Principals.userIdOrNull())) throw ApiException.rule("SECOND_CHECK", "A second person must check the patient and the bag with you.");
        step(id, "started_at = :now, given_by_name = :by, checked_by_name = :c", map("by", staff.actor(), "c", second.str("fullName")));
        clinic.event("BLOOD_UNIT", i.lng("unitId"), "STARTED", "ISSUED", "ISSUED", "Checked with " + second.str("fullName"));
        audit.record("TRANSFUSION_STARTED", "PATIENT", i.lng("patientId"), staff.actor() + " started blood unit " + i.str("unitNo") + ", checked with " + second.str("fullName"));
    }

    @Transactional
    public void end(long id, EndForm f) {
        Row i = issue(id);
        clinic.chart(i.lng("patientId"));
        if (i.get("startedAt") == null || i.get("endedAt") != null) throw ApiException.conflict("NOT_RUNNING", "This unit is not being given.");
        String reaction = Clinic.text(f.reaction());
        step(id, "ended_at = :now, status = 'TRANSFUSED', reaction = :r", map("r", reaction));
        move(unit(i.lng("unitId")), "TRANSFUSED", reaction == null ? "GIVEN" : "REACTION", reaction);
        audit.record("TRANSFUSION_ENDED", "PATIENT", i.lng("patientId"), staff.actor() + " finished blood unit " + i.str("unitNo") + (reaction == null ? "" : ". A reaction was recorded"));
        if (reaction != null) notifications.sendToOthers(NotificationEvent.BLOOD_REQUESTED, "CRITICAL", "A reaction to blood was recorded", "Unit " + i.str("unitNo") + ".", "/hospital/blood?tab=requests", null);
    }
}
