package com.inventrypro.hospital.management;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The hospital's policies and papers, with who has read them, and the jobs people give each other. */
@Service
@RequiredArgsConstructor
public class WorkspaceService {
    private static final String FILES = "LIBRARY";
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    private final TenantDb db;
    private final Staff staff;
    private final StoredFileService files;
    private final NotificationService notifications;
    private final AuditService audit;

    // ------------------------------------------------------------------ documents

    public record DocumentForm(@NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 80) String folder, @Size(max = 1000) String description, @NotNull @Pattern(regexp = "EVERYBODY|DEPARTMENT|MANAGERS") String audience, Long departmentId, boolean mustRead, LocalDate reviewOn) {}

    public record Download(byte[] bytes, String name, String contentType) {}

    private static boolean keeper() {
        return Principals.can("library.manage");
    }

    private Map<String, Object> reader(Map<String, Object> m) {
        m.put("all", keeper());
        m.put("manager", Principals.require().owner() || Principals.can("tasks.manage"));
        m.put("dept", staff.me().map(e -> e.lng("departmentId")).orElse(null));
        m.put("user", Principals.userIdOrNull());
        return m;
    }

    private static final String MAY_READ = " AND (:all OR (d.status = 'CURRENT' AND (d.audience = 'EVERYBODY' OR (d.audience = 'DEPARTMENT' AND d.department_id = CAST(:dept AS bigint)) OR (d.audience = 'MANAGERS' AND :manager))))";
    /** Everybody the document is meant for who can sign in. */
    private static final String MEANT_FOR = """
             \nFROM users u LEFT JOIN employees e ON e.tenant_id = u.tenant_id AND e.user_id = u.id LEFT JOIN departments k ON k.tenant_id = e.tenant_id AND k.id = e.department_id
             WHERE u.tenant_id = d.tenant_id AND u.status = 'ACTIVE' AND (d.audience = 'EVERYBODY' OR (d.audience = 'DEPARTMENT' AND e.department_id = d.department_id) OR (d.audience = 'MANAGERS' AND (u.is_owner
                OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND rp.permission_code = 'tasks.manage'))))""";

    @Transactional(readOnly = true)
    public List<Row> documents(String q, boolean archived) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.list("""
                SELECT d.id, d.title, d.folder, d.description, d.audience, d.department_id, x.name AS department_name, d.must_read, d.review_on, d.version_no, d.status, d.updated_at, v.by_name, v.created_at AS version_at, f.original_name, f.content_type, f.size_bytes,
                       EXISTS (SELECT 1 FROM library_reads r WHERE r.tenant_id = d.tenant_id AND r.document_id = d.id AND r.version_no = d.version_no AND r.user_id = :user) AS read_it,
                       CASE WHEN :all THEN (SELECT COUNT(*) FROM library_reads r WHERE r.tenant_id = d.tenant_id AND r.document_id = d.id AND r.version_no = d.version_no) END AS readers,
                       CASE WHEN :all THEN (SELECT COUNT(DISTINCT u.id) """ + MEANT_FOR + """
                ) END AS meant_for
                  FROM library_documents d JOIN library_versions v ON v.tenant_id = d.tenant_id AND v.document_id = d.id AND v.version_no = d.version_no JOIN stored_files f ON f.tenant_id = v.tenant_id AND f.id = v.file_id LEFT JOIN departments x ON x.tenant_id = d.tenant_id AND x.id = d.department_id
                 WHERE d.tenant_id = :tenantId AND d.status = :s AND (CAST(:like AS text) IS NULL OR d.title ILIKE :like OR d.folder ILIKE :like OR d.description ILIKE :like)""" + MAY_READ + " ORDER BY d.folder, d.title LIMIT 1000", reader(map("like", like, "s", archived ? "ARCHIVED" : "CURRENT")));
    }

    private Row document(long id) {
        return db.require("Document", "SELECT d.* FROM library_documents d WHERE d.tenant_id = :tenantId AND d.id = :id" + MAY_READ, reader(map("id", id)));
    }

    /** Earlier versions, who has read this one and who has not. */
    @Transactional(readOnly = true)
    public Row details(long id) {
        Row d = document(id);
        d.with("versions", db.list("SELECT v.version_no, v.note, v.by_name, v.created_at, f.original_name, f.size_bytes FROM library_versions v JOIN stored_files f ON f.tenant_id = v.tenant_id AND f.id = v.file_id WHERE v.tenant_id = :tenantId AND v.document_id = :id ORDER BY v.version_no DESC", map("id", id)));
        if (keeper()) d.with("people", db.list("SELECT DISTINCT u.id, u.full_name, k.name AS department_name, (SELECT MAX(r.created_at) FROM library_reads r WHERE r.tenant_id = u.tenant_id AND r.document_id = d.id AND r.version_no = d.version_no AND r.user_id = u.id) AS read_at FROM library_documents d CROSS JOIN LATERAL (SELECT u.* "
                + MEANT_FOR.replace("LEFT JOIN departments k ON k.tenant_id = e.tenant_id AND k.id = e.department_id", "") + ") u LEFT JOIN employees e ON e.tenant_id = u.tenant_id AND e.user_id = u.id LEFT JOIN departments k ON k.tenant_id = e.tenant_id AND k.id = e.department_id WHERE d.tenant_id = :tenantId AND d.id = :id ORDER BY u.full_name", map("id", id)));
        return d;
    }

    private long keep(String name, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw ApiException.rule("FILE_TOO_LARGE", "Choose a file of up to 4 MB.");
        // What the file is comes from its content. Office files are zip archives; only the three kinds people write in are taken.
        String head = new String(bytes, 0, Math.min(bytes.length, 5), StandardCharsets.ISO_8859_1), ext = name == null ? "" : name.substring(name.lastIndexOf('.') + 1).toLowerCase();
        String image = com.inventrypro.documents.LetterheadImages.sniff(bytes);
        String type = head.equals("%PDF-") ? "application/pdf" : image != null ? "image/" + image : head.startsWith("PK") ? switch (ext) {
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            default -> null;
        } : null;
        if (type == null) throw ApiException.rule("UNSUPPORTED_FILE", "Choose a PDF, Word, Excel, PowerPoint or picture file.");
        return files.save(FILES, name, type, type.equals("application/pdf") ? "pdf" : image != null ? ("jpeg".equals(image) ? "jpg" : image) : ext, bytes).id();
    }

    private Map<String, Object> columns(DocumentForm f) {
        if ("DEPARTMENT".equals(f.audience())) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", f.departmentId() == null ? 0 : f.departmentId()));
        return map("title", f.title().trim(), "folder", f.folder().trim(), "description", blank(f.description()), "audience", f.audience(), "department_id", "DEPARTMENT".equals(f.audience()) ? f.departmentId() : null, "must_read", f.mustRead(), "review_on", f.reviewOn());
    }

    @Transactional
    public long add(DocumentForm f, String name, byte[] bytes) {
        Map<String, Object> c = columns(f);
        long file = keep(name, bytes), id = db.insertDoc("library_documents", c);
        db.insert("library_versions", map("document_id", id, "version_no", 1, "file_id", file, "by_name", staff.actor(), "created_at", Clock.now()));
        audit.record("LIBRARY_ADDED", "LIBRARY", id, staff.actor() + " added the document " + f.title().trim());
        return id;
    }

    @Transactional
    public void edit(long id, DocumentForm f) {
        Tables.update(db, "library_documents", id, columns(f));
        audit.record("LIBRARY_EDITED", "LIBRARY", id, staff.actor() + " changed the details of " + f.title().trim());
    }

    /** The earlier version stays; people are asked to read the new one. */
    @Transactional
    public void version(long id, String note, String name, byte[] bytes) {
        Row d = db.require("Document", "SELECT * FROM library_documents WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
        int n = d.integer("versionNo") + 1;
        db.insert("library_versions", map("document_id", id, "version_no", n, "file_id", keep(name, bytes), "note", blank(note), "by_name", staff.actor(), "created_at", Clock.now()));
        Tables.update(db, "library_documents", id, map("version_no", n));
        audit.record("LIBRARY_VERSION", "LIBRARY", id, staff.actor() + " added version " + n + " of " + d.str("title"));
    }

    @Transactional
    public void archive(long id, boolean back) {
        Tables.update(db, "library_documents", id, map("status", back ? "CURRENT" : "ARCHIVED"));
        audit.record(back ? "LIBRARY_RESTORED" : "LIBRARY_ARCHIVED", "LIBRARY", id, staff.actor() + (back ? " brought back a document" : " archived a document"));
    }

    @Transactional(readOnly = true)
    public Download open(long id, Integer version) {
        Row d = document(id);
        int n = version == null ? d.integer("versionNo") : version;
        long file = db.require("Document", "SELECT file_id FROM library_versions WHERE tenant_id = :tenantId AND document_id = :id AND version_no = :n", map("id", id, "n", n)).lng("fileId");
        Row f = files.find(file, FILES);
        return new Download(files.read(file, FILES), f.str("originalName"), f.str("contentType"));
    }

    @Transactional
    public void read(long id) {
        Row d = document(id);
        db.update("INSERT INTO library_reads (tenant_id, document_id, version_no, user_id, user_name, created_at) VALUES (:tenantId, :d, :v, :u, :n, :now) ON CONFLICT DO NOTHING", map("d", id, "v", d.integer("versionNo"), "u", Principals.userIdOrNull(), "n", staff.actor(), "now", Clock.now()));
    }

    // ------------------------------------------------------------------ tasks

    public record TaskForm(@NotBlank @Size(max = 200) String title, @Size(max = 4000) String details, @Pattern(regexp = "LOW|NORMAL|HIGH|URGENT") String priority, Long assigneeId, Long departmentId, LocalDate dueOn) {}

    private static final String TASKS = """
            SELECT t.*, e.full_name AS assignee_name, e.user_id AS assignee_user, d.name AS department_name, (SELECT COUNT(*) FROM staff_task_notes n WHERE n.tenant_id = t.tenant_id AND n.task_id = t.id AND NOT n.system) AS notes
              FROM staff_tasks t LEFT JOIN employees e ON e.tenant_id = t.tenant_id AND e.id = t.assignee_id LEFT JOIN departments d ON d.tenant_id = t.tenant_id AND d.id = t.department_id
             WHERE t.tenant_id = :tenantId AND (:all OR t.created_by = :user OR e.user_id = :user OR (t.assignee_id IS NULL AND t.department_id = CAST(:dept AS bigint)))""";

    private Map<String, Object> me(Map<String, Object> m) {
        m.put("all", Principals.can("tasks.manage"));
        m.put("user", Principals.userIdOrNull());
        m.put("dept", staff.me().map(e -> e.lng("departmentId")).orElse(null));
        return m;
    }

    /** {@code view}: MINE, GIVEN (by me), ALL (everything the reader may see). */
    @Transactional(readOnly = true)
    public List<Row> tasks(String view, String status, Long departmentId) {
        return db.list(TASKS + " AND (:view <> 'MINE' OR e.user_id = :user OR (t.assignee_id IS NULL AND t.department_id = CAST(:dept AS bigint))) AND (:view <> 'GIVEN' OR t.created_by = :user) AND (CAST(:s AS text) IS NULL OR t.status = :s OR (:s = 'OPEN' AND t.status IN ('TO_DO','DOING')))"
                + " AND (CAST(:d AS bigint) IS NULL OR t.department_id = :d OR e.department_id = :d) ORDER BY t.status IN ('DONE','CANCELLED'), t.due_on NULLS LAST, CASE t.priority WHEN 'URGENT' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END, t.id DESC LIMIT 500",
                me(map("view", view == null ? "MINE" : view, "s", blank(status), "d", departmentId)));
    }

    private Row task(long id) {
        return db.require("Task", TASKS + " AND t.id = :id", me(map("id", id)));
    }

    @Transactional(readOnly = true)
    public Row taskDetails(long id) {
        return task(id).with("history", db.list("SELECT body, system, by_name, created_at FROM staff_task_notes WHERE tenant_id = :tenantId AND task_id = :id ORDER BY id", map("id", id)));
    }

    private void note(long id, String body, boolean system) {
        db.insert("staff_task_notes", map("task_id", id, "body", body, "system", system, "by_name", staff.actor(), "created_at", Clock.now()));
    }

    @Transactional
    public long give(TaskForm f) {
        Row mine = staff.me().orElse(null);
        Long to = f.assigneeId() == null && f.departmentId() == null ? staff.requireMe().lng("id") : f.assigneeId();
        boolean self = mine != null && Objects.equals(mine.lng("id"), to);
        if (!self) Principals.requirePermission("tasks.manage", "You can add tasks for yourself. Giving them to others needs another role.");
        check(to, f.departmentId());
        long id = db.insertDoc("staff_tasks", map("title", f.title().trim(), "details", blank(f.details()), "priority", f.priority() == null ? "NORMAL" : f.priority(), "assignee_id", to, "department_id", f.departmentId(), "due_on", f.dueOn(), "status", "TO_DO", "created_by_name", staff.actor()));
        note(id, "Added", true);
        tell(id, to, f.departmentId(), f.title().trim());
        return id;
    }

    private void check(Long employee, Long department) {
        if (employee != null && !"ACTIVE".equals(db.require("Staff member", "SELECT status FROM employees WHERE tenant_id = :tenantId AND id = :id", map("id", employee)).str("status"))) throw ApiException.rule("STAFF_INACTIVE", "That person is not active.");
        if (department != null) db.require("Department", "SELECT id FROM departments WHERE tenant_id = :tenantId AND id = :id", map("id", department));
    }

    private void tell(long id, Long employee, Long department, String title) {
        List<Long> users = db.list("SELECT user_id FROM employees WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND user_id IS NOT NULL AND user_id <> :me AND (id = CAST(:e AS bigint) OR (CAST(:e AS bigint) IS NULL AND department_id = CAST(:d AS bigint)))",
                map("e", employee, "d", department, "me", Principals.userIdOrNull())).stream().map(r -> r.lng("userId")).toList();
        if (!users.isEmpty()) notifications.sendTo(users, NotificationEvent.TASK_GIVEN, "INFO", "You have a new task", title, "/hospital/tasks?task=" + id, null);
    }

    @Transactional
    public void change(long id, TaskForm f) {
        Row t = task(id);
        if (!Principals.can("tasks.manage") && !Objects.equals(t.lng("createdBy"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_YOURS", "Only the person who gave this task can change it.");
        boolean moved = !Objects.equals(t.lng("assigneeId"), f.assigneeId()) || !Objects.equals(t.lng("departmentId"), f.departmentId());
        if (moved && f.assigneeId() == null && f.departmentId() == null) throw ApiException.rule("WHO", "Choose who should do it.");
        if (moved) Principals.requirePermission("tasks.manage", "Giving tasks to others needs another role.");
        check(f.assigneeId(), f.departmentId());
        Tables.update(db, "staff_tasks", id, map("title", f.title().trim(), "details", blank(f.details()), "priority", f.priority() == null ? "NORMAL" : f.priority(), "assignee_id", f.assigneeId(), "department_id", f.departmentId(), "due_on", f.dueOn()));
        note(id, moved ? "Given to " + task(id).str(f.assigneeId() == null ? "departmentName" : "assigneeName") : "Changed", true);
        if (moved) tell(id, f.assigneeId(), f.departmentId(), f.title().trim());
    }

    @Transactional
    public void status(long id, String status, String note) {
        Row t = task(id);
        if (status.equals(t.str("status"))) return;
        boolean giver = Principals.can("tasks.manage") || Objects.equals(t.lng("createdBy"), Principals.userIdOrNull());
        if ("CANCELLED".equals(status) && !giver) throw ApiException.forbidden("NOT_YOURS", "Only the person who gave this task can cancel it.");
        Tables.update(db, "staff_tasks", id, map("status", status, "done_at", "DONE".equals(status) ? Clock.now() : null));
        note(id, switch (status) { case "DONE" -> "Done"; case "DOING" -> "Started"; case "CANCELLED" -> "Cancelled"; default -> "Put back to do"; } + (blank(note) == null ? "" : ": " + note.trim()), true);
        if ("DONE".equals(status) && !Objects.equals(t.lng("createdBy"), Principals.userIdOrNull()) && t.lng("createdBy") != null)
            notifications.sendTo(List.of(t.lng("createdBy")), NotificationEvent.TASK_GIVEN, "SUCCESS", "A task you gave is done", t.str("title"), "/hospital/tasks?task=" + id, null);
    }

    @Transactional
    public void say(long id, String body) {
        task(id);
        note(id, body.trim(), false);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
