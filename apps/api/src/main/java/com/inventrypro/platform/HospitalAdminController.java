package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.branding.BrandingService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.hospital.AttendanceService;
import com.inventrypro.hospital.WorkflowService;
import com.inventrypro.org.ProvisioningService;
import com.inventrypro.security.PlatformRole;
import com.inventrypro.security.Principals;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Super Admin: hospitals, modules, branding, people, approval workflows on a hospital's behalf, demo hospital and demo requests. */
@RestController
@RequestMapping("/api/platform")
@RequiredArgsConstructor
@PlatformRole("SUPER_ADMIN")
public class HospitalAdminController {
    private static final Set<String> WORKFLOWS = Set.of("hospital.workflows.manage");

    private final HospitalAdminService hospitals;
    private final DemoHospital demo;
    private final BrandingService branding;
    private final WorkflowService workflows;
    private final AttendanceService attendance;
    private final ActingFor acting;
    private final AuditService audit;
    private final NamedParameterJdbcTemplate jdbc;

    record Id(long id) {}

    record Reason(@NotBlank @Size(min = 3, max = 255) String reason) {}

    record Modules(@NotEmpty Map<String, Boolean> modules, @NotBlank @Size(min = 3, max = 200) String reason) {}

    record UserStatus(boolean active, @NotBlank @Size(min = 3, max = 255) String reason) {}

    record DemoForm(@NotBlank @Size(max = 200) String password, boolean inParts) {}

    record DemoRequestStatus(@NotBlank @Pattern(regexp = "NEW|CONTACTED|CLOSED") String status) {}

    @PostMapping("/hospitals")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    @ResponseStatus(HttpStatus.CREATED)
    ProvisioningService.Provisioned create(@Valid @RequestBody HospitalAdminService.NewHospital f) {
        return hospitals.create(f);
    }

    @GetMapping("/tenants/{id}/setup")
    @PlatformRole({"SUPER_ADMIN", "BILLING", "SUPPORT"})
    Map<String, Object> view(@PathVariable long id) {
        return hospitals.view(id);
    }

    @PutMapping("/tenants/{id}/details")
    void edit(@PathVariable long id, @Valid @RequestBody HospitalAdminService.Details d) {
        hospitals.edit(id, d);
    }

    @PutMapping("/tenants/{id}/modules")
    @PlatformRole({"SUPER_ADMIN", "BILLING"})
    void modules(@PathVariable long id, @Valid @RequestBody Modules m) {
        hospitals.setModules(id, m.modules(), m.reason());
    }

    // ------------------------------------------------------------------ people

    @GetMapping("/people")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    PageResult people(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String product, @RequestParam(defaultValue = "false") boolean owners, @RequestParam(defaultValue = "0") int page,
                      @RequestParam(defaultValue = "25") int size) {
        return hospitals.people(q, product, owners, page, size);
    }

    @PostMapping("/tenants/{id}/users")
    @ResponseStatus(HttpStatus.CREATED)
    Id addUser(@PathVariable long id, @Valid @RequestBody HospitalAdminService.NewUser f) {
        return new Id(hospitals.addUser(id, f));
    }

    record PasswordReset(@Size(max = 200) String password, @NotBlank @Size(min = 3, max = 255) String reason) {}

    @GetMapping("/tenants/{id}/access-options")
    Map<String, Object> accessOptions(@PathVariable long id) {
        return hospitals.accessOptions(id);
    }

    @PostMapping("/tenants/{id}/staff")
    @ResponseStatus(HttpStatus.CREATED)
    Id addStaff(@PathVariable long id, @Valid @RequestBody HospitalAdminService.StaffAccount f) {
        return new Id(hospitals.addStaff(id, f));
    }

    @PutMapping("/tenants/{id}/staff/{user}")
    void editStaff(@PathVariable long id, @PathVariable long user, @Valid @RequestBody HospitalAdminService.AccessForm f) {
        hospitals.editStaff(id, user, f);
    }

    @PostMapping("/tenants/{id}/users/{user}/password")
    void password(@PathVariable long id, @PathVariable long user, @Valid @RequestBody PasswordReset f) {
        hospitals.resetPassword(id, user, f.password(), f.reason());
    }

    @PostMapping("/tenants/{id}/users/{user}/invite")
    void invite(@PathVariable long id, @PathVariable long user) {
        hospitals.resendInvite(id, user);
    }

    @PostMapping("/tenants/{id}/users/{user}/status")
    void userStatus(@PathVariable long id, @PathVariable long user, @Valid @RequestBody UserStatus s) {
        hospitals.setUserStatus(id, user, s.active(), s.reason());
    }

    // ------------------------------------------------------------------ branding

    private <T> T brand(long id, String what, Supplier<T> work) {
        T out = acting.support(id, Set.of("org.manage"), work);
        if (what != null) audit.platform("TENANT_BRANDING_SAVED", id, "TENANT", id, what + " of account " + id, null);
        return out;
    }

    @GetMapping("/tenants/{id}/branding")
    Row branding(@PathVariable long id) {
        return brand(id, null, branding::current);
    }

    @PutMapping("/tenants/{id}/branding")
    Row saveBranding(@PathVariable long id, @Valid @RequestBody BrandingService.BrandingForm f) {
        return brand(id, "Changed the branding", () -> branding.save(f));
    }

    @PostMapping(path = "/tenants/{id}/branding/{image:logo|favicon}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Row uploadBranding(@PathVariable long id, @PathVariable String image, @RequestPart("file") MultipartFile file) throws IOException {
        byte[] bytes = file.getBytes();
        return brand(id, "Uploaded the " + image, () -> branding.upload("favicon".equals(image), file.getOriginalFilename(), bytes));
    }

    @DeleteMapping("/tenants/{id}/branding/{image:logo|favicon}")
    Row removeBranding(@PathVariable long id, @PathVariable String image) {
        return brand(id, "Removed the " + image, () -> branding.removeImage("favicon".equals(image)));
    }

    @GetMapping("/tenants/{id}/branding/{image:logo|favicon}")
    ResponseEntity<byte[]> brandingImage(@PathVariable long id, @PathVariable String image) {
        return DocumentController.image(brand(id, null, () -> branding.image("favicon".equals(image))));
    }

    // ------------------------------------------------------------------ approval workflows, for a hospital that asks for help

    private <T> T workflow(long id, String what, Supplier<T> work) {
        T out = acting.support(id, WORKFLOWS, () -> {
            if (!Principals.require().hospital()) throw ApiException.rule("NOT_A_HOSPITAL", "Approval workflows belong to Hospital OS.");
            return work.get();
        });
        if (what != null) audit.platform("WORKFLOW_SUPPORT", id, "WORKFLOW", null, what + " for hospital " + id, null);
        return out;
    }

    @GetMapping("/tenants/{id}/workflows")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    Map<String, Object> workflows(@PathVariable long id) {
        return workflow(id, null, workflows::dashboard);
    }

    @PostMapping("/tenants/{id}/workflows")
    Id addWorkflow(@PathVariable long id, @Valid @RequestBody WorkflowService.WorkflowForm f) {
        return new Id(workflow(id, "Created the approval workflow " + f.name(), () -> workflows.create(f)));
    }

    @PostMapping("/tenants/{id}/workflows/starter")
    Id starter(@PathVariable long id, @RequestParam @Pattern(regexp = "REQUISITION|EXPENSE") String type) {
        return new Id(workflow(id, "Created an example approval workflow", () -> workflows.starter(type)));
    }

    @PutMapping("/tenants/{id}/workflows/{w}")
    Id editWorkflow(@PathVariable long id, @PathVariable long w, @Valid @RequestBody WorkflowService.WorkflowForm f) {
        return new Id(workflow(id, "Edited the approval workflow " + f.name(), () -> {
            workflows.edit(w, f);
            return w;
        }));
    }

    @PostMapping("/tenants/{id}/workflows/{w}/draft")
    Id draft(@PathVariable long id, @PathVariable long w) {
        return new Id(workflow(id, "Started a new version of approval workflow " + w, () -> workflows.draft(w)));
    }

    @PutMapping("/tenants/{id}/workflows/{w}/draft")
    Id saveDraft(@PathVariable long id, @PathVariable long w, @Valid @RequestBody WorkflowService.DraftForm f) {
        return new Id(workflow(id, "Changed the draft of approval workflow " + w, () -> {
            workflows.saveDraft(w, f);
            return w;
        }));
    }

    @PostMapping("/tenants/{id}/workflows/{w}/{action:activate|deactivate}")
    Id activate(@PathVariable long id, @PathVariable long w, @PathVariable String action) {
        return new Id(workflow(id, ("activate".equals(action) ? "Activated" : "Deactivated") + " approval workflow " + w, () -> {
            if ("activate".equals(action)) workflows.activate(w);
            else workflows.deactivate(w);
            return w;
        }));
    }

    @GetMapping("/tenants/{id}/workflows/versions/{v}/check")
    Map<String, Object> check(@PathVariable long id, @PathVariable long v) {
        return workflow(id, null, () -> workflows.check(v));
    }

    @GetMapping("/tenants/{id}/workflows/versions/{v}/simulate")
    Map<String, Object> simulate(@PathVariable long id, @PathVariable long v, @RequestParam BigDecimal amount, @RequestParam(required = false) String category) {
        return workflow(id, null, () -> workflows.simulate(v, amount, category));
    }

    // ------------------------------------------------------------------ attendance areas (geofences) of every hospital

    /** Every hospital's areas on one map. Staff positions are never part of this. */
    @GetMapping("/attendance-locations")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    List<Row> allLocations() {
        return jdbc.query("""
                SELECT t.id AS tenant_id, t.name AS tenant_name, t.is_demo, l.id, l.name, l.building, l.latitude, l.longitude, l.radius_m, l.status
                  FROM tenants t LEFT JOIN attendance_locations l ON l.tenant_id = t.id WHERE t.product = 'HOSPITAL' ORDER BY t.name, t.id, l.name""", Map.of(), SqlRows.MAPPER);
    }

    private <T> T fences(long id, Supplier<T> work) {
        return acting.support(id, Set.of("hospital.attendance.manage"), () -> {
            if (!Principals.require().hospital()) throw ApiException.rule("NOT_A_HOSPITAL", "Attendance areas belong to Hospital OS.");
            return work.get();
        });
    }

    @GetMapping("/tenants/{id}/attendance-locations")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    Map<String, Object> locations(@PathVariable long id) {
        return fences(id, () -> map("locations", attendance.locations(), "rules", attendance.rules(), "branches", attendance.sites()));
    }

    @PostMapping("/tenants/{id}/attendance-locations")
    Id addLocation(@PathVariable long id, @Valid @RequestBody AttendanceService.LocationForm f) {
        return saveLocation(id, null, f);
    }

    @PutMapping("/tenants/{id}/attendance-locations/{l}")
    Id editLocation(@PathVariable long id, @PathVariable long l, @Valid @RequestBody AttendanceService.LocationForm f) {
        return saveLocation(id, l, f);
    }

    private Id saveLocation(long id, Long l, AttendanceService.LocationForm f) {
        long saved = fences(id, () -> attendance.saveLocation(l, f));
        audit.platform("ATTENDANCE_LOCATION", id, "ATTENDANCE", saved, "Set the attendance area " + f.name() + " (radius " + f.radiusM() + " m) of hospital " + id, map("location", f));
        return new Id(saved);
    }

    @PostMapping("/tenants/{id}/attendance-locations/test")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    Map<String, Object> testLocation(@PathVariable long id, @Valid @RequestBody AttendanceService.PointForm f) {
        return fences(id, () -> attendance.testPoint(f));
    }

    // ------------------------------------------------------------------ demo hospital and demo requests

    @GetMapping("/demo-hospital")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    Map<String, Object> demo() {
        return demo.view();
    }

    /** Creates the sample hospital, or puts it back to its starting state. With {@code inParts} the caller adds the rest through /clinic, in shorter requests. */
    @PostMapping("/demo-hospital")
    Map<String, Object> resetDemo(@Valid @RequestBody DemoForm f) {
        return demo.reset(f.password(), f.inParts());
    }

    /** Adds patients, wards, laboratory, bookings and end-of-day reports to the demo hospital that is already there. */
    @PostMapping("/demo-hospital/clinic")
    Map<String, Object> addDemoClinic(@Valid @RequestBody DemoForm f) {
        return demo.addClinic(f.password());
    }

    @DeleteMapping("/demo-hospital")
    void removeDemo() {
        demo.remove();
    }

    @GetMapping("/demo-requests")
    @PlatformRole({"SUPER_ADMIN", "BILLING", "SUPPORT"})
    List<Row> demoRequests() {
        return jdbc.query("""
                SELECT d.id, d.full_name, d.organisation, d.email, d.phone, d.staff_count, d.message, d.status, d.created_at, a.full_name AS handled_by_name FROM demo_requests d
                  LEFT JOIN platform_admins a ON a.id = d.handled_by ORDER BY (d.status = 'NEW') DESC, d.id DESC LIMIT 200""", Map.of(), SqlRows.MAPPER);
    }

    @PutMapping("/demo-requests/{id}")
    @PlatformRole({"SUPER_ADMIN", "BILLING", "SUPPORT"})
    void demoRequest(@PathVariable long id, @Valid @RequestBody DemoRequestStatus s) {
        if (jdbc.update("UPDATE demo_requests SET status = :s, handled_by = :a, updated_at = :now WHERE id = :id", SqlRows.bind(map("s", s.status(), "a", Principals.require().adminId(), "now", Clock.now(), "id", id))) == 0) {
            throw ApiException.notFound("Demo request");
        }
    }
}
