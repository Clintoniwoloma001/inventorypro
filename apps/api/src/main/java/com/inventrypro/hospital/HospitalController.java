package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The hospital's people: dashboard, settings, staff, attendance, shifts, leave and attached documents. */
@RestController
@RequestMapping("/api/hospital")
@RequiredArgsConstructor
public class HospitalController {
    private final DashboardService dashboard;
    private final StaffService staff;
    private final ShiftService shifts;
    private final LeaveService leave;
    private final AttendanceService attendance;
    private final AttendanceInsights insights;
    private final AttachmentService attachments;
    private final Idempotency idempotency;
    private final TenantDb db;
    private final AuditService audit;

    record Id(long id) {}

    record NewStaff(@NotNull @Valid StaffService.EmployeeForm employee, @Valid StaffService.AccountForm account) {}

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    record Decision(boolean approve, @Size(max = 500) String note) {}

    public record SettingsForm(@NotBlank @Pattern(regexp = "GENERAL|SPECIALIST|TEACHING|CLINIC|MATERNITY|DIAGNOSTIC|PRIMARY_CARE|OTHER") String hospitalType, @Size(max = 120) String contactPerson,
                               @Size(max = 200) @Pattern(regexp = "|https?://\\S+", message = "Start with http:// or https://") String website, @Min(0) @Max(30) int refillToleranceDays) {}

    @GetMapping("/dashboard")
    @TenantUser
    Map<String, Object> dashboard() {
        return dashboard.view();
    }

    @GetMapping("/settings")
    @TenantUser
    Row settings() {
        return db.require("Hospital settings", "SELECT hospital_type, contact_person, website, refill_tolerance_days FROM hospital_profiles WHERE tenant_id = :tenantId", map());
    }

    @PutMapping("/settings")
    @Can("org.manage")
    @Transactional
    public Row saveSettings(@Valid @RequestBody SettingsForm f) {
        Row before = settings();
        db.update("UPDATE hospital_profiles SET hospital_type = :t, contact_person = :c, website = :w, refill_tolerance_days = :r, updated_at = :now WHERE tenant_id = :tenantId",
                map("t", f.hospitalType(), "c", f.contactPerson(), "w", f.website() == null || f.website().isBlank() ? null : f.website(), "r", f.refillToleranceDays(), "now", Clock.now()));
        audit.record("SETTINGS_UPDATED", "ORGANISATION", null, "Changed the hospital's details" + (before.integer("refillToleranceDays") != f.refillToleranceDays() ? "; refills are now allowed " + f.refillToleranceDays() + " day(s) early without a reason" : ""),
                null, map("before", before, "after", f));
        return settings();
    }

    // ------------------------------------------------------------------ staff

    @GetMapping("/departments")
    @TenantUser
    List<Row> departments() {
        return staff.departments();
    }

    @PostMapping("/departments")
    @Can("hospital.staff.manage")
    Id addDepartment(@Valid @RequestBody StaffService.DepartmentForm f) {
        return new Id(staff.saveDepartment(null, f));
    }

    @PutMapping("/departments/{id}")
    @Can("hospital.staff.manage")
    Id editDepartment(@PathVariable long id, @Valid @RequestBody StaffService.DepartmentForm f) {
        return new Id(staff.saveDepartment(id, f));
    }

    @GetMapping("/staff")
    @Can({"hospital.staff.view", "hospital.shifts.manage", "hospital.stock.issue"})
    PageResult staff(@RequestParam(required = false) String q, @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean withoutAccount,
                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return staff.list(q, branchId, departmentId, status, withoutAccount, page, size);
    }

    @GetMapping("/staff/{id}")
    @Can("hospital.staff.view")
    Row employee(@PathVariable long id) {
        return staff.get(id);
    }

    @PostMapping("/staff")
    @Can("hospital.staff.manage")
    @RequiresFeature(Feature.HOSPITAL_STAFF)
    Id addStaff(@Valid @RequestBody NewStaff f) {
        return new Id(staff.create(f.employee(), f.account()));
    }

    @PostMapping("/accounts")
    @Can("users.manage")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    Id account(@Valid @RequestBody StaffService.NewAccount f) {
        return new Id(staff.account(f));
    }

    @PostMapping("/staff/{id}/account")
    @Can("users.manage")
    Map<String, Object> giveAccount(@PathVariable long id, @Valid @RequestBody StaffService.StaffAccount f) {
        return staff.giveAccount(id, f);
    }

    @PostMapping("/staff/self")
    @Can("users.manage")
    Id self(@Valid @RequestBody StaffService.SelfForm f) {
        return new Id(staff.self(f));
    }

    @PutMapping("/staff/{id}")
    @Can("hospital.staff.manage")
    Id editStaff(@PathVariable long id, @Valid @RequestBody StaffService.EmployeeForm f) {
        staff.update(id, f);
        return new Id(id);
    }

    @PostMapping("/staff/{id}/status")
    @Can("hospital.staff.manage")
    Id staffStatus(@PathVariable long id, @Valid @RequestBody StaffService.StatusForm f) {
        staff.setStatus(id, f);
        return new Id(id);
    }

    // ------------------------------------------------------------------ attached documents: access follows the record

    @GetMapping("/attachments/{type}/{entityId}")
    @TenantUser
    List<Row> attachments(@PathVariable String type, @PathVariable long entityId) {
        return attachments.list(type, entityId);
    }

    @PostMapping(path = "/attachments/{type}/{entityId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @TenantUser
    Id attach(@PathVariable String type, @PathVariable long entityId, @RequestPart("file") MultipartFile file, @RequestParam(required = false) @Size(max = 160) String title,
              @RequestParam(required = false) LocalDate expiresOn) throws IOException {
        return new Id(attachments.add(type, entityId, title, expiresOn, file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping("/attachments/file/{id}")
    @TenantUser
    ResponseEntity<byte[]> attachment(@PathVariable long id) {
        AttachmentService.Download d = attachments.read(id);
        return file(d.bytes(), d.name(), d.contentType());
    }

    @DeleteMapping("/attachments/file/{id}")
    @TenantUser
    void detach(@PathVariable long id) {
        attachments.remove(id);
    }

    static ResponseEntity<byte[]> file(byte[] bytes, String name, String type) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type)).header("Content-Disposition", ContentDisposition.attachment().filename(name == null ? "document" : name, java.nio.charset.StandardCharsets.UTF_8).build().toString())
                .header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    // ------------------------------------------------------------------ attendance

    @GetMapping("/attendance/today")
    @Can("hospital.attendance.self")
    Map<String, Object> today() {
        return attendance.today();
    }

    @PostMapping("/attendance/clock")
    @Can("hospital.attendance.self")
    @RequiresFeature(Feature.HOSPITAL_ATTENDANCE)
    Row clock(@Valid @RequestBody AttendanceService.ClockForm f) {
        return attendance.clock(f);
    }

    @GetMapping("/attendance/mine")
    @Can("hospital.attendance.self")
    List<Row> myAttendance(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return attendance.mine(from, to);
    }

    @GetMapping("/attendance/register")
    @Can("hospital.attendance.view")
    List<Row> register(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long employeeId) {
        return attendance.register(from, to, branchId, departmentId, employeeId);
    }

    /** Scorecards, charts and rankings for a period, for whoever may see those people's attendance. */
    @GetMapping("/attendance/summary")
    @Can("hospital.attendance.view")
    AttendanceInsights.Summary attendanceSummary(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long employeeId) {
        return insights.summary(new AttendanceInsights.Scope(from, to, branchId, departmentId, employeeId));
    }

    @GetMapping("/attendance/events")
    @Can("hospital.attendance.view")
    PageResult events(@RequestParam(required = false) Long employeeId, @RequestParam(required = false) Boolean accepted, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return attendance.events(employeeId, accepted, page, size);
    }

    @GetMapping("/attendance/corrections")
    @Can({"hospital.attendance.self", "hospital.attendance.approve"})
    PageResult corrections(@RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean mine, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return attendance.corrections(status, mine || !com.inventrypro.security.Principals.can("hospital.attendance.approve"), page, size);
    }

    @PostMapping("/attendance/corrections")
    @Can("hospital.attendance.self")
    @RequiresFeature(Feature.HOSPITAL_ATTENDANCE)
    Id correct(@Valid @RequestBody AttendanceService.CorrectionForm f) {
        return new Id(attendance.requestCorrection(f));
    }

    @PostMapping("/attendance/corrections/{id}/decision")
    @Can("hospital.attendance.approve")
    Id decideCorrection(@PathVariable long id, @Valid @RequestBody Decision d) {
        attendance.decideCorrection(id, d.approve(), d.note());
        return new Id(id);
    }

    @GetMapping("/attendance/locations")
    @Can({"hospital.attendance.self", "hospital.attendance.manage", "hospital.attendance.view"})
    List<Row> locations() {
        return attendance.locations();
    }

    /** Everything the map screen needs: the areas, the sites and how precise a phone must be. */
    @GetMapping("/attendance/areas")
    @Can({"hospital.attendance.manage", "hospital.attendance.view"})
    Map<String, Object> areas() {
        return map("locations", attendance.locations(), "rules", attendance.rules(), "branches", attendance.sites());
    }

    @PostMapping("/attendance/locations")
    @Can("hospital.attendance.manage")
    @RequiresFeature(Feature.HOSPITAL_ATTENDANCE)
    Id addLocation(@Valid @RequestBody AttendanceService.LocationForm f) {
        return new Id(attendance.saveLocation(null, f));
    }

    @PutMapping("/attendance/locations/{id}")
    @Can("hospital.attendance.manage")
    Id editLocation(@PathVariable long id, @Valid @RequestBody AttendanceService.LocationForm f) {
        return new Id(attendance.saveLocation(id, f));
    }

    /** Tells an administrator walking the edge of an area whether the clock would accept them there. */
    @PostMapping("/attendance/locations/test")
    @Can("hospital.attendance.manage")
    Map<String, Object> testLocation(@Valid @RequestBody AttendanceService.PointForm f) {
        return attendance.testPoint(f);
    }

    @GetMapping("/attendance/rules")
    @Can({"hospital.attendance.manage", "hospital.attendance.view"})
    Row rules() {
        return attendance.rules();
    }

    @PutMapping("/attendance/rules")
    @Can("hospital.attendance.manage")
    Row saveRules(@Valid @RequestBody AttendanceService.RulesForm f) {
        return attendance.saveRules(f);
    }

    // ------------------------------------------------------------------ shifts

    @GetMapping("/shifts")
    @TenantUser
    List<Row> shifts() {
        return shifts.shifts();
    }

    @PostMapping("/shifts")
    @Can("hospital.shifts.manage")
    @RequiresFeature(Feature.HOSPITAL_SHIFTS)
    Id addShift(@Valid @RequestBody ShiftService.ShiftForm f) {
        return new Id(shifts.save(null, f));
    }

    @PutMapping("/shifts/{id}")
    @Can("hospital.shifts.manage")
    Id editShift(@PathVariable long id, @Valid @RequestBody ShiftService.ShiftForm f) {
        return new Id(shifts.save(id, f));
    }

    @GetMapping("/roster")
    @Can({"hospital.shifts.manage", "hospital.attendance.view"})
    Map<String, Object> roster(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) Long departmentId) {
        return shifts.roster(from, to, departmentId);
    }

    @GetMapping("/roster/mine")
    @Can("hospital.attendance.self")
    List<Row> myRoster(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return shifts.mine(from, to);
    }

    @PostMapping("/roster")
    @Can("hospital.shifts.manage")
    @RequiresFeature(Feature.HOSPITAL_SHIFTS)
    Map<String, Object> assign(@Valid @RequestBody ShiftService.AssignForm f) {
        return shifts.assign(f);
    }

    @DeleteMapping("/roster/{id}")
    @Can("hospital.shifts.manage")
    void unassign(@PathVariable long id) {
        shifts.cancel(id);
    }

    // ------------------------------------------------------------------ leave

    @GetMapping("/leave/types")
    @TenantUser
    List<Row> leaveTypes() {
        return leave.types();
    }

    @PostMapping("/leave/types")
    @Can("hospital.leave.manage")
    @RequiresFeature(Feature.HOSPITAL_LEAVE)
    Id addLeaveType(@Valid @RequestBody LeaveService.TypeForm f) {
        return new Id(leave.saveType(null, f));
    }

    @PutMapping("/leave/types/{id}")
    @Can("hospital.leave.manage")
    Id editLeaveType(@PathVariable long id, @Valid @RequestBody LeaveService.TypeForm f) {
        return new Id(leave.saveType(id, f));
    }

    @GetMapping("/leave/balances")
    @Can({"hospital.leave.self", "hospital.leave.approve", "hospital.leave.manage"})
    List<Row> balances(@RequestParam(required = false) Long employeeId, @RequestParam int year) {
        return leave.balances(employeeId, year);
    }

    @GetMapping("/leave/mine")
    @Can("hospital.leave.self")
    PageResult myLeave(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return leave.mine(page, size);
    }

    @GetMapping("/leave")
    @Can({"hospital.leave.approve", "hospital.leave.manage"})
    PageResult leave(@RequestParam(required = false) String status, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return leave.list(status, departmentId, from, to, page, size);
    }

    @PostMapping("/leave")
    @Can({"hospital.leave.self", "hospital.leave.manage"})
    @RequiresFeature(Feature.HOSPITAL_LEAVE)
    DocRef requestLeave(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LeaveService.RequestForm f) {
        return idempotency.run("LEAVE", key, f, DocRef.class, () -> leave.request(f));
    }

    @PostMapping("/leave/{id}/decision")
    @Can({"hospital.leave.approve", "hospital.leave.manage"})
    Id decideLeave(@PathVariable long id, @Valid @RequestBody Decision d) {
        if (!d.approve() && (d.note() == null || d.note().isBlank())) throw ApiException.rule("COMMENT_REQUIRED", "Say why the leave is refused.");
        leave.decide(id, d.approve(), d.note());
        return new Id(id);
    }

    @PostMapping("/leave/{id}/cancel")
    @Can({"hospital.leave.self", "hospital.leave.manage"})
    Id cancelLeave(@PathVariable long id, @Valid @RequestBody Reason r) {
        leave.cancel(id, r.reason());
        return new Id(id);
    }

    @PostMapping("/leave/adjustments")
    @Can("hospital.leave.manage")
    void adjustLeave(@Valid @RequestBody LeaveService.AdjustForm f) {
        leave.adjust(f);
    }
}
