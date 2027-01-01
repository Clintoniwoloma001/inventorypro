package com.inventrypro.hospital.recruitment;

import static com.inventrypro.common.SqlRows.map;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.hospital.AttachmentService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.StaffService;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Job adverts, the people who apply, and what their CVs show. The match is a reading aid: only a person moves an applicant on or turns them away. */
@Service
@RequiredArgsConstructor
public class RecruitmentService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String FILE = "JOB_CV", EVENT = "JOB_APPLICATION";
    private static final int MAX_BYTES = 4 * 1024 * 1024, MOST_APPLICATIONS = 2000;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'at' h:mm a", Locale.UK);
    private static final List<String> OVER = List.of("HIRED", "REJECTED", "WITHDRAWN");

    private final TenantDb db;
    private final Staff staff;
    private final StaffService register;
    private final StoredFileService files;
    private final Numbers numbers;
    private final EmailOutbox email;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AppProperties props;
    private final Clinic clinic;

    // ------------------------------------------------------------------ adverts

    public record Want(@NotBlank @Size(max = 120) String name, @NotNull @Pattern(regexp = "SKILL|QUALIFICATION|LICENCE") String kind, boolean must, @Size(max = 300) String also) {}

    public record JobForm(@NotBlank @Size(max = 120) String title, Long departmentId, @NotNull Long branchId, @NotNull @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|LOCUM|INTERN|VOLUNTEER") String employmentType, @Min(1) @Max(500) int positions,
                          @Size(max = 160) String location, @Size(max = 160) String pay, @NotBlank @Size(max = 4000) String summary, @Size(max = 8000) String duties, @Size(max = 4000) String benefits, @Min(0) @Max(50) int minYears,
                          @NotEmpty @Size(max = 30) List<@Valid @NotNull Want> requirements, LocalDate closesOn) {}

    private static final String JOB = """
            \nSELECT j.*, d.name AS department_name, b.name AS branch_name, (SELECT COUNT(*) FROM job_applications a WHERE a.tenant_id = j.tenant_id AND a.job_id = j.id) AS applications,
                   (SELECT COUNT(*) FROM job_applications a WHERE a.tenant_id = j.tenant_id AND a.job_id = j.id AND a.stage = 'NEW') AS unread, (SELECT COUNT(*) FROM job_applications a WHERE a.tenant_id = j.tenant_id AND a.job_id = j.id AND a.stage = 'HIRED') AS hired
              FROM job_openings j JOIN branches b ON b.tenant_id = j.tenant_id AND b.id = j.branch_id LEFT JOIN departments d ON d.tenant_id = j.tenant_id AND d.id = j.department_id WHERE j.tenant_id = :tenantId""";

    @Transactional(readOnly = true)
    public Map<String, Object> jobs() {
        String slug = db.require("Hospital", "SELECT careers_slug FROM hospital_profiles WHERE tenant_id = :tenantId", map()).str("careersSlug");
        return map("careers", slug == null ? null : site() + "/careers/" + slug, "jobs", db.list(JOB + " ORDER BY CASE j.status WHEN 'OPEN' THEN 0 WHEN 'DRAFT' THEN 1 ELSE 2 END, j.id DESC LIMIT 500").stream().map(this::shown).toList(),
                "branches", register.sites(), "departments", db.list("SELECT id, name FROM departments WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name"));
    }

    @Transactional(readOnly = true)
    public Row job(long id) {
        return shown(db.require("Job", JOB + " AND j.id = :id", map("id", id)));
    }

    private Row shown(Row j) {
        boolean ended = j.get("closesOn") != null && j.date("closesOn").isBefore(staff.today());
        return j.with("url", site() + "/jobs/" + j.str("slug")).with("taking", "OPEN".equals(j.str("status")) && !ended);
    }

    private String site() {
        return props.webUrl().replaceAll("/+$", "");
    }

    @Transactional
    public long save(Long id, JobForm f) {
        if (f.requirements().stream().map(r -> r.name().trim().toLowerCase(Locale.ROOT)).distinct().count() != f.requirements().size()) throw ApiException.rule("REQUIREMENT_TWICE", "The same requirement is there twice.");
        if (f.closesOn() != null && f.closesOn().isBefore(staff.today())) throw ApiException.rule("DATE", "The last day to apply has passed.");
        db.require("Branch", "SELECT id FROM branches WHERE tenant_id = :tenantId AND id = :id", map("id", f.branchId()));
        if (f.departmentId() != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", f.departmentId()));
        Map<String, Object> c = map("title", f.title().trim(), "department_id", f.departmentId(), "branch_id", f.branchId(), "employment_type", f.employmentType(), "positions", f.positions(), "location", Clinic.text(f.location()), "pay", Clinic.text(f.pay()),
                "summary", f.summary().trim(), "duties", Clinic.text(f.duties()), "benefits", Clinic.text(f.benefits()), "min_years", f.minYears(), "requirements", SqlRows.json(f.requirements()), "closes_on", f.closesOn());
        if (id == null) {
            c.putAll(map("job_no", numbers.next(DocType.JOB), "slug", slug(f.title())));
            id = db.insertDoc("job_openings", c);
            audit.record("JOB_ADDED", "JOB", id, staff.actor() + " wrote the job advert " + f.title().trim());
            return id;
        }
        Row was = db.require("Job", "SELECT status, min_years, requirements FROM job_openings WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        c.putAll(map("id", id, "now", Clock.now()));
        db.update("""
                \nUPDATE job_openings SET title = :title, department_id = :department_id, branch_id = :branch_id, employment_type = :employment_type, positions = :positions, location = :location, pay = :pay, summary = :summary, duties = :duties,
                       benefits = :benefits, min_years = :min_years, requirements = :requirements, closes_on = :closes_on, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""", c);
        audit.record("JOB_CHANGED", "JOB", id, staff.actor() + " changed the job advert " + f.title().trim());
        // Everybody is measured against the advert as it now stands, never some against the old one.
        if (was.integer("minYears") != f.minYears() || !wants(was).equals(wants(f.requirements()))) for (Row a : db.list("SELECT id, cv_text, cover_note, cv_years, stated_years FROM job_applications WHERE tenant_id = :tenantId AND job_id = :j AND cv_text IS NOT NULL", map("j", id))) {
            JobMatch.Result m = JobMatch.match(wants(f.requirements()), f.minYears(), a.str("cvText"), a.str("coverNote"), number(a, "cvYears"), number(a, "statedYears"));
            db.update("UPDATE job_applications SET match_percent = :p, match_detail = :d, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("p", m.percent(), "d", SqlRows.json(m.detail()), "now", Clock.now(), "id", a.lng("id")));
        }
        return id;
    }

    private static List<JobMatch.Requirement> wants(List<Want> l) {
        return l.stream().map(w -> new JobMatch.Requirement(w.name().trim(), w.kind(), w.must(), Clinic.text(w.also()))).toList();
    }

    private static List<JobMatch.Requirement> wants(Row job) {
        List<JobMatch.Requirement> out = new ArrayList<>();
        for (JsonNode n : (JsonNode) job.get("requirements")) out.add(new JobMatch.Requirement(n.path("name").asText().trim(), n.path("kind").asText(), n.path("must").asBoolean(), n.path("also").isTextual() ? Clinic.text(n.path("also").asText()) : null));
        return out;
    }

    private static Double number(Row r, String k) {
        return r.get(k) == null ? null : r.dec(k).doubleValue();
    }

    private static String slug(String name) {
        byte[] b = new byte[4];
        RANDOM.nextBytes(b);
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return (s.length() > 60 ? s.substring(0, 60).replaceAll("-$", "") : s.isEmpty() ? "job" : s) + "-" + HexFormat.of().formatHex(b);
    }

    @Transactional
    public void status(long id, String to) {
        Row j = db.require("Job", "SELECT title, status, closes_on FROM job_openings WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (to.equals(j.str("status"))) return;
        if ("OPEN".equals(to)) {
            if (j.get("closesOn") != null && j.date("closesOn").isBefore(staff.today())) throw ApiException.rule("DATE", "The last day to apply has passed. Change it first.");
            Row h = db.require("Hospital", "SELECT t.name, h.careers_slug FROM hospital_profiles h JOIN tenants t ON t.id = h.tenant_id WHERE h.tenant_id = :tenantId FOR UPDATE OF h", map());
            if (h.str("careersSlug") == null) db.update("UPDATE hospital_profiles SET careers_slug = :s WHERE tenant_id = :tenantId", map("s", slug(h.str("name"))));
        }
        db.update("UPDATE job_openings SET status = :s, opened_at = CASE WHEN :s = 'OPEN' THEN COALESCE(opened_at, :now) ELSE opened_at END, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "now", Clock.now(), "id", id));
        audit.record("JOB_" + to, "JOB", id, staff.actor() + ("OPEN".equals(to) ? " posted the job " : " stopped applications for ") + j.str("title"));
    }

    // ------------------------------------------------------------------ the public side: open adverts only, and nothing can be read back

    @Transactional(readOnly = true)
    public Map<String, Object> careers(String slug) {
        Row h = db.require("Page", "SELECT t.name FROM hospital_profiles h JOIN tenants t ON t.id = h.tenant_id WHERE h.tenant_id = :tenantId AND h.careers_slug = :s", map("s", slug));
        return map("hospital", h.str("name"), "jobs", db.list(OPEN + " ORDER BY j.opened_at DESC, j.id DESC", map("today", staff.today())));
    }

    private static final String OPEN = """
            \nSELECT j.slug, j.title, j.employment_type, j.positions, j.location, j.pay, j.closes_on, j.summary, j.min_years, b.name AS branch_name, d.name AS department_name FROM job_openings j JOIN branches b ON b.tenant_id = j.tenant_id AND b.id = j.branch_id
              LEFT JOIN departments d ON d.tenant_id = j.tenant_id AND d.id = j.department_id WHERE j.tenant_id = :tenantId AND j.status = 'OPEN' AND (j.closes_on IS NULL OR j.closes_on >= :today)""";

    private Row open(String slug) {
        return db.require("Job", "SELECT * FROM job_openings WHERE tenant_id = :tenantId AND slug = :s AND status = 'OPEN' AND (closes_on IS NULL OR closes_on >= :today)", map("s", slug, "today", staff.today()));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> advert(String slug) {
        Row j = open(slug), shown = db.require("Job", OPEN + " AND j.slug = :s", map("s", slug, "today", staff.today()));
        Row h = db.require("Hospital", "SELECT t.name, h.careers_slug FROM hospital_profiles h JOIN tenants t ON t.id = h.tenant_id WHERE h.tenant_id = :tenantId", map());
        shown.with("duties", j.str("duties")).with("benefits", j.str("benefits")).with("requirements", wants(j).stream().map(r -> map("name", r.name(), "must", r.must())).toList());
        return map("hospital", h.str("name"), "careersSlug", h.str("careersSlug"), "job", shown);
    }

    public record ApplyForm(@NotBlank @Size(max = 160) String fullName, @NotBlank @Email @Size(max = 190) String email, @NotBlank @Pattern(regexp = "[0-9+() -]{7,40}") String phone, @DecimalMin("0") @DecimalMax("60") Double years, @Size(max = 4000) String note, boolean consent, @Size(max = 200) String website) {}

    @Transactional
    public Map<String, Object> apply(String slug, ApplyForm f, String fileName, byte[] cv) {
        if (Clinic.text(f.website()) != null) throw ApiException.badRequest("FORM", "Please try again.");
        if (!f.consent()) throw ApiException.rule("CONSENT", "Tick the box to let the hospital keep your details for this job.");
        Row j = open(slug);
        Row a = add(j, f.fullName(), f.email(), f.phone(), f.years(), f.note(), "PUBLIC", fileName, cv);
        Row h = hospital();
        if (!h.bool("isDemo")) email.queue(TenantContext.require(), f.email().trim(), "We have your application | " + h.str("name"), "We have your application", "Thank you for applying to be " + j.str("title") + " at " + h.str("name") + ". Your reference is " + a.str("applicationNo") + ".\n\nWe will contact you if you are invited to an interview.", null, null);
        notifications.sendToOthers(NotificationEvent.JOB_APPLICATION, "INFO", "New application: " + j.str("title"), "Open it to read the CV.", "/hospital/recruitment?job=" + j.lng("id"), j.lng("branchId"));
        return map("reference", a.str("applicationNo"), "hospital", h.str("name"), "title", j.str("title"));
    }

    private Row hospital() {
        return db.require("Hospital", "SELECT name, is_demo FROM tenants WHERE id = :tenantId", map());
    }

    private Row add(Row j, String name, String mail, String phone, Double years, String note, String source, String fileName, byte[] bytes) {
        if (bytes.length == 0) throw ApiException.rule("CV_REQUIRED", "Attach the CV.");
        if (bytes.length > MAX_BYTES) throw ApiException.rule("FILE_TOO_LARGE", "The CV can be up to 4 MB.");
        CvReader.Cv cv = CvReader.read(bytes, YearMonth.from(staff.today()));
        String who = Clinic.text(name) != null ? name.trim() : cv.name() != null ? cv.name() : "Name not found in the CV", address = Clinic.text(mail) != null ? mail.trim() : cv.email(), call = Clinic.text(phone) != null ? phone.trim() : cv.phone();
        if (db.count("SELECT COUNT(*) FROM job_applications WHERE tenant_id = :tenantId AND job_id = :j", map("j", j.lng("id"))) >= MOST_APPLICATIONS) throw ApiException.rule("JOB_FULL", "This job is not taking more applications.");
        if (address != null && db.count("SELECT COUNT(*) FROM job_applications WHERE tenant_id = :tenantId AND job_id = :j AND lower(email) = lower(:e)", map("j", j.lng("id"), "e", address)) > 0)
            throw ApiException.conflict("ALREADY_APPLIED", "An application with the email " + address + " is already in for this job.");
        JobMatch.Result m = cv.text() == null ? null : JobMatch.match(wants(j), j.integer("minYears"), cv.text(), note, cv.years(), years);
        var file = files.save(FILE, fileName, "pdf".equals(cv.type()) ? "application/pdf" : "application/vnd.openxmlformats-officedocument.wordprocessingml.document", cv.type(), bytes);
        String no = numbers.next(DocType.JOB_APPLICATION);
        long id;
        try {
            id = db.insertDoc("job_applications", map("job_id", j.lng("id"), "application_no", no, "full_name", Clinic.cut(who, 160), "email", address, "phone", call, "cover_note", Clinic.text(note), "stated_years", years, "source", source, "file_id", file.id(), "cv_text", cv.text(), "cv_years", cv.years(),
                    "match_percent", m == null ? null : m.percent(), "match_detail", m == null ? null : SqlRows.json(m.detail()), "consent_at", "PUBLIC".equals(source) ? Clock.now() : null));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_APPLIED", "An application with the email " + address + " is already in for this job.");
        }
        db.insert("record_events", map("entity_type", EVENT, "entity_id", id, "action", "RECEIVED", "from_status", null, "to_status", "NEW", "note", "PUBLIC".equals(source) ? "Applied online" : "CV added by staff", "user_id", com.inventrypro.security.Principals.userIdOrNull(),
                "user_name", "PUBLIC".equals(source) ? "Applicant" : staff.actor(), "created_at", Clock.now()));
        return db.require("Application", "SELECT id, application_no, full_name, match_percent FROM job_applications WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    // ------------------------------------------------------------------ applicants

    /** A CV that came by hand or by email. The name, email and phone are read from it. */
    @Transactional
    public Row upload(long jobId, String fileName, byte[] bytes) {
        Row a = add(db.require("Job", "SELECT * FROM job_openings WHERE tenant_id = :tenantId AND id = :id", map("id", jobId)), null, null, null, null, null, "STAFF", fileName, bytes);
        audit.record("JOB_CV_ADDED", EVENT, a.lng("id"), staff.actor() + " added the CV of applicant " + a.str("applicationNo"));
        return a;
    }

    @Transactional(readOnly = true)
    public List<Row> applications(Long jobId, String stage, String q) {
        return db.list("""
                \nSELECT a.id, a.application_no, a.job_id, j.title AS job_title, a.full_name, a.email, a.phone, a.stated_years, a.cv_years, a.match_percent, CAST(a.match_detail ->> 'missingRequired' AS int) AS missing_required, a.cv_text IS NOT NULL AS readable,
                       a.stage, a.source, a.interview_at, a.employee_id, a.erased_at, a.created_at FROM job_applications a JOIN job_openings j ON j.tenant_id = a.tenant_id AND j.id = a.job_id
                 WHERE a.tenant_id = :tenantId AND (CAST(:j AS bigint) IS NULL OR a.job_id = :j) AND (CAST(:s AS text) IS NULL OR a.stage = :s) AND (CAST(:q AS text) IS NULL OR a.full_name ILIKE :q OR a.email ILIKE :q OR a.application_no ILIKE :q OR a.cv_text ILIKE :q)
                 ORDER BY a.match_percent DESC NULLS LAST, a.id LIMIT 2000""", map("j", jobId, "s", Clinic.text(stage), "q", Clinic.text(q) == null ? null : "%" + q.trim() + "%"));
    }

    @Transactional(readOnly = true)
    public Row application(long id) {
        Row a = db.require("Application", "SELECT a.*, j.title AS job_title, j.branch_id, j.department_id, j.employment_type, f.original_name AS file_name, f.content_type FROM job_applications a JOIN job_openings j ON j.tenant_id = a.tenant_id AND j.id = a.job_id LEFT JOIN stored_files f ON f.tenant_id = a.tenant_id AND f.id = a.file_id AND f.deleted_at IS NULL WHERE a.tenant_id = :tenantId AND a.id = :id", map("id", id));
        a.put("history", clinic.events(EVENT, id));
        return a;
    }

    @Transactional(readOnly = true)
    public AttachmentService.Download cv(long id) {
        Row a = db.require("Application", "SELECT file_id FROM job_applications WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        if (a.lng("fileId") == null) throw ApiException.notFound("CV");
        Row f = files.find(a.lng("fileId"), FILE);
        return new AttachmentService.Download(files.read(a.lng("fileId"), FILE), f.str("originalName"), f.str("contentType"));
    }

    public record StageForm(@NotNull @Pattern(regexp = "NEW|SHORTLISTED|INTERVIEW|OFFERED|REJECTED|WITHDRAWN") String stage, @Size(max = 1000) String note, Instant interviewAt, @Size(max = 200) String interviewPlace, boolean tell, @Size(max = 4000) String message) {}

    @Transactional
    public void move(long id, StageForm f) {
        Row a = db.require("Application", "SELECT a.*, j.title FROM job_applications a JOIN job_openings j ON j.tenant_id = a.tenant_id AND j.id = a.job_id WHERE a.tenant_id = :tenantId AND a.id = :id FOR UPDATE OF a", map("id", id));
        if ("HIRED".equals(a.str("stage"))) throw ApiException.rule("ALREADY_HIRED", a.str("fullName") + " is already on the staff register.");
        if (a.get("erasedAt") != null) throw ApiException.rule("ERASED", "This applicant's details have been removed.");
        boolean interview = "INTERVIEW".equals(f.stage());
        if (interview && f.interviewAt() == null) throw ApiException.rule("INTERVIEW_TIME", "Choose the day and time of the interview.");
        if (interview && f.interviewAt().isBefore(Clock.now())) throw ApiException.rule("INTERVIEW_TIME", "The interview time has passed.");
        String told = null;
        if (f.tell()) {
            if (a.str("email") == null) throw ApiException.rule("NO_EMAIL", "There is no email address for " + a.str("fullName") + ".");
            String text = Clinic.text(f.message());
            if (text == null) throw ApiException.rule("MESSAGE", "Write what the email should say.");
            Row h = hospital();
            if (interview) text += "\n\nInterview: " + f.interviewAt().atZone(staff.zone()).format(WHEN) + (Clinic.text(f.interviewPlace()) == null ? "" : "\nWhere: " + f.interviewPlace().trim());
            if (!h.bool("isDemo")) email.queue(TenantContext.require(), a.str("email"), a.str("title") + " | " + h.str("name"), "Your application to be " + a.str("title"), text + "\n\n" + h.str("name") + "\nReference " + a.str("applicationNo"), null, null);
            told = h.bool("isDemo") ? "No email is sent from the demo hospital" : "Emailed the applicant";
        }
        db.update("UPDATE job_applications SET stage = :s, interview_at = CASE WHEN :i THEN :at ELSE interview_at END, interview_place = CASE WHEN :i THEN :p ELSE interview_place END, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("s", f.stage(), "i", interview, "at", f.interviewAt() == null ? Clock.now() : f.interviewAt(), "p", Clinic.text(f.interviewPlace()), "now", Clock.now(), "id", id));
        clinic.event(EVENT, id, "MOVED", a.str("stage"), f.stage(), String.join(". ", java.util.stream.Stream.of(Clinic.text(f.note()), told).filter(Objects::nonNull).toList()));
        audit.record("APPLICANT_MOVED", EVENT, id, staff.actor() + " moved applicant " + a.str("applicationNo") + " to " + f.stage().toLowerCase(Locale.ROOT));
    }

    @Transactional
    public void note(long id, String text) {
        db.require("Application", "SELECT id FROM job_applications WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        clinic.event(EVENT, id, "NOTE", null, null, text.trim());
    }

    public record HireForm(@NotBlank @Size(max = 120) String fullName, @Size(max = 100) String jobTitle, Long departmentId, @NotNull Long branchId, @Pattern(regexp = "FULL_TIME|PART_TIME|CONTRACT|LOCUM|INTERN|VOLUNTEER") String employmentType, @NotNull LocalDate startsOn) {}

    /** Puts the person on the staff register. Their sign-in account is made there, by whoever may make accounts. */
    @Transactional
    public long hire(long id, HireForm f) {
        com.inventrypro.security.Principals.requirePermission("hospital.staff.manage", "Your role cannot add staff.");
        Row a = db.require("Application", "SELECT * FROM job_applications WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (OVER.contains(a.str("stage")) || a.get("erasedAt") != null) throw ApiException.rule("APPLICATION_CLOSED", "This application is closed.");
        long employee = register.create(new StaffService.EmployeeForm(f.fullName(), null, f.jobTitle(), f.departmentId(), null, f.branchId(), null, f.employmentType(), f.startsOn(), a.str("phone"), a.str("email"), null, null, null, null, null, null, null), null);
        db.update("UPDATE job_applications SET stage = 'HIRED', employee_id = :e, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("e", employee, "now", Clock.now(), "id", id));
        clinic.event(EVENT, id, "HIRED", a.str("stage"), "HIRED", "Added to the staff register");
        audit.record("APPLICANT_HIRED", EVENT, id, staff.actor() + " hired applicant " + a.str("applicationNo"));
        return employee;
    }

    /** Removes the person's details and CV, when they ask or when the job is long over. That they applied, and what was decided, stays. */
    @Transactional
    public void erase(long id) {
        Row a = db.require("Application", "SELECT stage, file_id, application_no, erased_at FROM job_applications WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        if (a.get("erasedAt") != null) return;
        if (!OVER.contains(a.str("stage"))) throw ApiException.rule("STILL_OPEN", "Decide on this application first: not successful, withdrawn or hired.");
        db.update("UPDATE job_applications SET full_name = 'Details removed', email = NULL, phone = NULL, cover_note = NULL, cv_text = NULL, match_detail = NULL, interview_place = NULL, file_id = NULL, erased_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
        if (a.lng("fileId") != null) files.delete(a.lng("fileId"));
        clinic.event(EVENT, id, "ERASED", null, null, null);
        audit.record("APPLICANT_ERASED", EVENT, id, staff.actor() + " removed the details of applicant " + a.str("applicationNo"));
    }
}
