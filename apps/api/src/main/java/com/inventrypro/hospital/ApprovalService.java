package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves requests through their approval chain. The rules it holds to, whatever the screen sends: nobody approves their own
 * request; only the approver of the current stage, or somebody they delegated to, can act; mandatory stages are never
 * skipped; and every action is written to a history that cannot be changed.
 */
@Service
public class ApprovalService {
    private static final Set<String> OPEN = Set.of("PENDING", "INFO_REQUESTED");

    private final TenantDb db;
    private final WorkflowService workflows;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Map<String, Approvable> documents;

    public ApprovalService(TenantDb db, WorkflowService workflows, NotificationService notifications, AuditService audit, @Lazy List<Approvable> documents) {
        this.db = db;
        this.workflows = workflows;
        this.notifications = notifications;
        this.audit = audit;
        this.documents = new HashMap<>();
        this.lazy = documents;
    }

    private final List<Approvable> lazy;

    private Approvable document(Row r) {
        if (documents.isEmpty()) lazy.forEach(d -> documents.put(d.type(), d));
        return documents.get(r.str("documentType"));
    }

    record Submission(String type, long documentId, String number, String title, String category, BigDecimal amount, Long departmentId, long branchId) {}

    // ------------------------------------------------------------------ submitting

    /** Starts the chain, or starts it again after the request was returned for changes. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long submit(Submission d) {
        Long me = Principals.userIdOrNull();
        if (me == null) throw ApiException.forbidden("NOT_PERMITTED", "Requests are submitted by hospital staff.");
        Instant now = Clock.now();
        Row old = db.one("SELECT * FROM approval_requests WHERE tenant_id = :tenantId AND document_type = :t AND document_id = :d FOR UPDATE", map("t", d.type(), "d", d.documentId())).orElse(null);
        long version, id;
        int round = 1;
        if (old == null) {
            version = workflows.resolve(d.type(), d.category()).lng("id");
            id = db.insert("approval_requests", map("version_id", version, "document_type", d.type(), "document_id", d.documentId(), "document_no", d.number(), "title", d.title(), "category", d.category(), "amount", d.amount(),
                    "department_id", d.departmentId(), "branch_id", d.branchId(), "requester_id", me, "requester_name", name(), "submitted_at", now, "created_at", now, "updated_at", now));
        } else {
            if (!"RETURNED".equals(old.str("status"))) throw ApiException.conflict("ALREADY_SUBMITTED", d.number() + " has already been submitted.");
            if (!me.equals(old.lng("requesterId"))) throw ApiException.forbidden("NOT_PERMITTED", "Only the person who raised it can submit it again.");
            id = old.lng("id");
            version = old.lng("versionId");
            round = old.integer("roundNo") + 1;
            db.update("UPDATE approval_request_stages SET status = 'SUPERSEDED' WHERE tenant_id = :tenantId AND request_id = :r", map("r", id));
            db.update("""
                    UPDATE approval_requests SET round_no = :n, status = 'PENDING', title = :title, category = :c, amount = :a, department_id = :dep, submitted_at = :now, completed_at = NULL, updated_at = :now
                     WHERE tenant_id = :tenantId AND id = :id""", map("n", round, "title", d.title(), "c", d.category(), "a", d.amount(), "dep", d.departmentId(), "now", now, "id", id));
        }
        build(id, version, round, d.amount(), d.number());
        action(id, null, null, round, old == null ? "SUBMITTED" : "RESUBMITTED", null, null);
        advance(id);
        return id;
    }

    /** Copies the stages that apply to this amount and makes sure enough different people can approve them. */
    private void build(long request, long version, int round, BigDecimal amount, String number) {
        List<Row> route = workflows.stages(version).stream().filter(s -> WorkflowService.applies(s, amount)).toList();
        if (route.stream().noneMatch(s -> s.bool("mandatory"))) throw ApiException.rule("NO_ROUTE", "The approval workflow has no mandatory stage for " + LossPrevention.naira(amount) + ". Ask your administrator to correct it.");
        int n = 1;
        for (Row s : route) {
            db.insert("approval_request_stages", map("request_id", request, "stage_id", s.lng("id"), "round_no", round, "sequence_no", n++, "name", s.str("name"), "mandatory", s.bool("mandatory"), "approvals_required", s.integer("approvalsRequired")));
        }
        Row r = request(request);
        List<List<Long>> seats = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Row s : stages(request, round)) {
            if (!s.bool("mandatory")) continue;
            List<Long> who = new ArrayList<>(eligible(r, s, true));
            if (who.size() < s.integer("approvalsRequired")) {
                throw ApiException.rule("NO_APPROVER", "Nobody" + (who.isEmpty() ? "" : " else") + " can approve the stage " + s.str("name") + " for " + number + (("DEPARTMENT_HEAD".equals(s.str("assigneeType"))) ? ": the department needs a head with an active account other than you." : ". You cannot approve your own request; ask your administrator to add an approver or an escalation."));
            }
            for (int i = 0; i < s.integer("approvalsRequired"); i++) {
                seats.add(who);
                names.add(s.str("name"));
            }
        }
        if (r.bool("distinctApprovers")) {
            int stuck = unfilled(seats);
            if (stuck >= 0) throw ApiException.rule("NO_APPROVER", "Each stage must be approved by a different person, and nobody is left for " + names.get(stuck) + ". Ask your administrator to add an approver.");
        }
    }

    /** Whether different people can fill every seat (bipartite matching). Returns the first seat that cannot be filled, or -1. */
    static int unfilled(List<List<Long>> seats) {
        Map<Long, Integer> taken = new HashMap<>();
        for (int i = 0; i < seats.size(); i++) if (!seat(i, seats, taken, new HashSet<>())) return i;
        return -1;
    }

    private static boolean seat(int i, List<List<Long>> seats, Map<Long, Integer> taken, Set<Long> tried) {
        for (Long who : seats.get(i)) {
            if (!tried.add(who)) continue;
            if (!taken.containsKey(who) || seat(taken.get(who), seats, taken, tried)) {
                taken.put(who, i);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ who can act

    private Row request(long id) {
        return db.require("Approval request", """
                SELECT r.*, v.distinct_approvers, v.version_no, v.workflow_id, w.name AS workflow_name FROM approval_requests r JOIN approval_workflow_versions v ON v.tenant_id = r.tenant_id AND v.id = r.version_id
                  JOIN approval_workflows w ON w.tenant_id = v.tenant_id AND w.id = v.workflow_id WHERE r.tenant_id = :tenantId AND r.id = :id FOR UPDATE OF r""", map("id", id));
    }

    private static final String STAGES = """
            SELECT s.*, w.assignee_type, w.role_id, w.user_id, w.same_department, w.department_id, w.on_reject, w.escalate_after_hours, w.escalate_role_id, w.escalate_user_id, w.allow_delegation,
                   w.above_amount, w.up_to_amount, ro.name AS role_name, us.full_name AS user_name
              FROM approval_request_stages s JOIN approval_workflow_stages w ON w.tenant_id = s.tenant_id AND w.id = s.stage_id
              LEFT JOIN roles ro ON ro.tenant_id = w.tenant_id AND ro.id = w.role_id LEFT JOIN users us ON us.tenant_id = w.tenant_id AND us.id = w.user_id
             WHERE s.tenant_id = :tenantId AND s.request_id = :r""";

    private List<Row> stages(long request, int round) {
        return db.list(STAGES + " AND s.round_no = :n ORDER BY s.sequence_no", map("r", request, "n", round));
    }

    private Row active(long request) {
        return db.one(STAGES + " AND s.status = 'ACTIVE'", map("r", request)).orElse(null);
    }

    /** Active accounts that may approve a stage: the assignees (and, once escalated, the escalation), never the requester. */
    private Set<Long> eligible(Row r, Row s, boolean withEscalation) {
        Map<String, Object> p = map("role", s.lng("roleId"), "user", s.lng("userId"), "dep", r.lng("departmentId"), "own", s.lng("departmentId"), "branch", r.lng("branchId"), "same", s.bool("sameDepartment"),
                "erole", s.lng("escalateRoleId"), "euser", s.lng("escalateUserId"));
        String base = " FROM users u WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND (u.all_branches OR EXISTS (SELECT 1 FROM user_branches b WHERE b.tenant_id = u.tenant_id AND b.user_id = u.id AND b.branch_id = :branch)) AND ";
        String who = switch (s.str("assigneeType")) {
            case "USER" -> "u.id = :user";
            case "DEPARTMENT_HEAD" -> "EXISTS (SELECT 1 FROM departments d JOIN employees e ON e.tenant_id = d.tenant_id AND e.id = d.head_employee_id AND e.status = 'ACTIVE' WHERE d.tenant_id = u.tenant_id AND d.id = :dep AND e.user_id = u.id)";
            default -> "EXISTS (SELECT 1 FROM user_roles ur WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND ur.role_id = :role)"
                    + " AND (NOT :same OR EXISTS (SELECT 1 FROM employees e WHERE e.tenant_id = u.tenant_id AND e.user_id = u.id AND e.department_id = :dep))"
                    + " AND (CAST(:own AS bigint) IS NULL OR EXISTS (SELECT 1 FROM employees e WHERE e.tenant_id = u.tenant_id AND e.user_id = u.id AND e.department_id = :own))";
        };
        Set<Long> out = new LinkedHashSet<>();
        db.list("SELECT u.id" + base + who + " ORDER BY u.id", p).forEach(u -> out.add(u.lng("id")));
        out.remove(r.lng("requesterId"));
        boolean short_ = out.size() < s.integer("approvalsRequired");
        if ((s.get("escalatedAt") != null || (withEscalation && short_)) && (s.get("escalateRoleId") != null || s.get("escalateUserId") != null)) {
            db.list("SELECT u.id" + base + "(u.id = :euser OR EXISTS (SELECT 1 FROM user_roles ur WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND ur.role_id = :erole)) ORDER BY u.id", p).forEach(u -> out.add(u.lng("id")));
        }
        out.remove(r.lng("requesterId"));
        return out;
    }

    /** People who already approved another stage that still counts, or this one. */
    private Set<Long> spent(Row r, Row s) {
        return db.list("""
                SELECT DISTINCT a.user_id FROM approval_actions a JOIN approval_request_stages x ON x.tenant_id = a.tenant_id AND x.id = a.request_stage_id
                 WHERE a.tenant_id = :tenantId AND a.request_id = :r AND a.action = 'APPROVED' AND a.user_id IS NOT NULL AND (x.id = :s OR (:distinct AND x.status = 'APPROVED'))""",
                map("r", r.lng("id"), "s", s.lng("id"), "distinct", r.bool("distinctApprovers"))).stream().map(x -> x.lng("userId")).collect(Collectors.toSet());
    }

    /** Who can act now, each with the person they act for (null when acting in their own right). */
    private Map<Long, Long> actors(Row r, Row s) {
        Map<Long, Long> out = new HashMap<>();
        Set<Long> direct = eligible(r, s, false);
        for (Row d : db.list("""
                SELECT g.from_user_id, g.to_user_id FROM approval_delegations g JOIN users u ON u.tenant_id = g.tenant_id AND u.id = g.to_user_id AND u.status = 'ACTIVE'
                 WHERE g.tenant_id = :tenantId AND g.request_stage_id = :s ORDER BY g.id""", map("s", s.lng("id")))) out.put(d.lng("toUserId"), d.lng("fromUserId"));
        direct.forEach(u -> out.put(u, null));
        out.remove(r.lng("requesterId"));
        spent(r, s).forEach(out::remove);
        return out;
    }

    // ------------------------------------------------------------------ moving on

    private void advance(long id) {
        while (true) {
            Row r = request(id);
            Row s = db.one(STAGES + " AND s.round_no = :n AND s.status = 'WAITING' ORDER BY s.sequence_no LIMIT 1", map("r", id, "n", r.integer("roundNo"))).orElse(null);
            if (s == null) {
                finish(r, "APPROVED");
                action(id, null, null, r.integer("roundNo"), "COMPLETED", "All stages approved", null);
                document(r).approved(r.lng("documentId"));
                tellRequester(r, "SUCCESS", r.str("documentNo") + " is fully approved", r.str("title") + " for " + LossPrevention.naira(r.dec("amount")) + " has passed every stage.");
                audit.record("APPROVAL_COMPLETED", entity(r), r.lng("documentId"), r.str("documentNo") + " passed every approval stage", r.lng("branchId"), null);
                return;
            }
            Instant now = Clock.now();
            Integer hours = s.get("escalateAfterHours") == null ? null : s.integer("escalateAfterHours");
            // Nobody in the ordinary role can act (all left, or the requester is the head): start with the escalation at once.
            Set<Long> ordinary = eligible(r, s, false);
            ordinary.removeAll(spent(r, s));
            boolean lift = ordinary.size() < s.integer("approvalsRequired") && (s.get("escalateRoleId") != null || s.get("escalateUserId") != null);
            db.update("UPDATE approval_request_stages SET status = 'ACTIVE', activated_at = :now, due_at = :due, escalated_at = :esc WHERE tenant_id = :tenantId AND id = :id",
                    map("now", now, "due", hours == null ? null : now.plus(Duration.ofHours(hours)), "esc", lift ? now : null, "id", s.lng("id")));
            if (lift) action(id, s.lng("id"), s.str("name"), r.integer("roundNo"), "ESCALATED", "No ordinary approver is available", null);
            Row on = active(id);
            Set<Long> who = actors(r, on).keySet();
            if (who.size() < on.integer("approvalsRequired")) {
                if (!on.bool("mandatory")) {
                    db.update("UPDATE approval_request_stages SET status = 'SKIPPED', decided_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", now, "id", on.lng("id")));
                    action(id, on.lng("id"), on.str("name"), r.integer("roundNo"), "SKIPPED", "Optional stage with no available approver", null);
                    continue;
                }
                notifications.sendTo(managers(), NotificationEvent.APPROVAL_NEEDED, "CRITICAL", r.str("documentNo") + " is stuck: nobody can approve " + on.str("name"), "Assign the stage to somebody from the request.", link(r), null);
            }
            tellApprovers(r, on, who);
            return;
        }
    }

    private List<Long> managers() {
        return db.list("""
                SELECT u.id FROM users u WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND (u.is_owner OR EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions p ON p.tenant_id = ur.tenant_id AND p.role_id = ur.role_id
                   WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND p.permission_code = 'hospital.workflows.manage'))""").stream().map(u -> u.lng("id")).toList();
    }

    private void finish(Row r, String status) {
        db.update("UPDATE approval_requests SET status = :s, completed_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", status, "now", Clock.now(), "id", r.lng("id")));
    }

    private void tellApprovers(Row r, Row s, Set<Long> who) {
        notifications.sendTo(who, NotificationEvent.APPROVAL_NEEDED, "WARNING", r.str("documentNo") + " needs your approval", s.str("name") + ": " + r.str("title") + " for " + LossPrevention.naira(r.dec("amount")) + ", from " + r.str("requesterName") + ".",
                "/hospital/approvals?view=" + r.lng("id"), null);
    }

    private void tellRequester(Row r, String severity, String title, String body) {
        notifications.sendTo(List.of(r.lng("requesterId")), NotificationEvent.APPROVAL_UPDATE, severity, title, body, link(r), null);
    }

    private String link(Row r) {
        return document(r).link(r.lng("documentId"));
    }

    /** How the activity log calls the document: a request for money is not yet an expense. */
    private static String entity(Row r) {
        return "EXPENSE".equals(r.str("documentType")) ? "EXPENSE_REQUEST" : r.str("documentType");
    }

    private static String name() {
        return Principals.current().map(p -> p.name()).orElse("System");
    }

    private void action(long request, Long stage, String stageName, int round, String action, String comment, Long behalf) {
        String behalfName = behalf == null ? null : db.require("User", "SELECT full_name FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", behalf)).str("fullName");
        db.insert("approval_actions", map("request_id", request, "request_stage_id", stage, "stage_name", stageName, "round_no", round, "action", action, "user_id", Principals.userIdOrNull(), "user_name", name(),
                "on_behalf_of", behalf, "on_behalf_of_name", behalfName, "comment", comment == null || comment.isBlank() ? null : comment.trim(), "created_at", Clock.now()));
    }

    // ------------------------------------------------------------------ acting

    /** APPROVE, REJECT, RETURN, REQUEST_INFO or ESCALATE by an approver of the current stage; SKIP for an optional stage. */
    @Transactional
    public void act(long id, String what, String comment) {
        Row r = request(id);
        if (!OPEN.contains(r.str("status"))) throw ApiException.conflict("NOT_PENDING", r.str("documentNo") + " is already " + r.str("status").toLowerCase().replace('_', ' ') + ".");
        Row s = active(id);
        Long me = Principals.userIdOrNull();
        if (me != null && me.equals(r.lng("requesterId"))) throw ApiException.forbidden("OWN_REQUEST", "You cannot approve or decide your own request.");
        Map<Long, Long> actors = actors(r, s);
        if (me == null || !actors.containsKey(me)) {
            throw ApiException.forbidden("NOT_YOUR_STAGE", "This request is at the stage " + s.str("name") + ", which is not yours to decide.");
        }
        Long behalf = actors.get(me);
        boolean blank = comment == null || comment.isBlank();
        if (!"APPROVE".equals(what) && blank) throw ApiException.rule("COMMENT_REQUIRED", "Write a comment to explain.");
        int round = r.integer("roundNo");
        switch (what) {
            case "APPROVE" -> {
                action(id, s.lng("id"), s.str("name"), round, "APPROVED", comment, behalf);
                if ("INFO_REQUESTED".equals(r.str("status"))) status(id, "PENDING");
                long got = db.count("SELECT COUNT(DISTINCT user_id) FROM approval_actions WHERE tenant_id = :tenantId AND request_stage_id = :s AND action = 'APPROVED'", map("s", s.lng("id")));
                if (got >= s.integer("approvalsRequired")) {
                    close(s, "APPROVED");
                    advance(id);
                }
            }
            case "REJECT" -> {
                action(id, s.lng("id"), s.str("name"), round, "REJECTED", comment, behalf);
                switch (s.str("onReject")) {
                    case "RETURN" -> giveBack(r, s, comment);
                    case "PREVIOUS_STAGE" -> previous(r, s, comment);
                    default -> {
                        close(s, "REJECTED");
                        finish(r, "REJECTED");
                        document(r).rejected(r.lng("documentId"));
                        tellRequester(r, "WARNING", r.str("documentNo") + " was rejected", s.str("name") + " (" + name() + "): " + comment.trim());
                    }
                }
            }
            case "RETURN" -> {
                action(id, s.lng("id"), s.str("name"), round, "RETURNED", comment, behalf);
                giveBack(r, s, comment);
            }
            case "REQUEST_INFO" -> {
                action(id, s.lng("id"), s.str("name"), round, "INFO_REQUESTED", comment, behalf);
                status(id, "INFO_REQUESTED");
                tellRequester(r, "WARNING", "A question about " + r.str("documentNo"), name() + ": " + comment.trim());
            }
            case "ESCALATE" -> escalate(r, s, comment);
            case "SKIP" -> {
                if (s.bool("mandatory")) throw ApiException.rule("MANDATORY_STAGE", s.str("name") + " is mandatory and cannot be skipped.");
                action(id, s.lng("id"), s.str("name"), round, "SKIPPED", comment, behalf);
                close(s, "SKIPPED");
                advance(id);
            }
            default -> throw ApiException.badRequest("ACTION", "Unknown action.");
        }
        audit.record("APPROVAL_" + what, entity(r), r.lng("documentId"), name() + ": " + what.toLowerCase().replace('_', ' ') + " " + r.str("documentNo") + " at " + s.str("name") + (blank ? "" : ". " + comment.trim()), r.lng("branchId"), null);
    }

    private void status(long id, String s) {
        db.update("UPDATE approval_requests SET status = :s, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", s, "now", Clock.now(), "id", id));
    }

    private void close(Row s, String status) {
        db.update("UPDATE approval_request_stages SET status = :s, decided_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", status, "now", Clock.now(), "id", s.lng("id")));
    }

    private void giveBack(Row r, Row s, String comment) {
        close(s, "RETURNED");
        status(r.lng("id"), "RETURNED");
        document(r).returned(r.lng("documentId"));
        tellRequester(r, "WARNING", r.str("documentNo") + " was returned to you", name() + ": " + comment.trim() + " Change it and submit it again.");
    }

    /** Sends the request one stage back, in a new round that starts there. From the first stage it goes back to the requester. */
    private void previous(Row r, Row s, String comment) {
        long id = r.lng("id");
        List<Row> all = stages(id, r.integer("roundNo"));
        Row before = null;
        for (Row x : all) if (x.integer("sequenceNo") < s.integer("sequenceNo") && "APPROVED".equals(x.str("status"))) before = x;
        if (before == null) {
            // The stage before this one may have been decided in an earlier round.
            before = db.one(STAGES + " AND s.round_no < :n AND s.status = 'APPROVED' ORDER BY s.round_no DESC, s.sequence_no DESC LIMIT 1", map("r", id, "n", r.integer("roundNo"))).orElse(null);
        }
        if (before == null) {
            giveBack(r, s, comment);
            return;
        }
        int round = r.integer("roundNo") + 1;
        close(s, "REJECTED");
        close(before, "SUPERSEDED");
        db.update("UPDATE approval_request_stages SET status = 'SUPERSEDED' WHERE tenant_id = :tenantId AND request_id = :r AND status = 'WAITING'", map("r", id));
        List<Row> again = new ArrayList<>();
        again.add(before);
        all.stream().filter(x -> x.integer("sequenceNo") >= s.integer("sequenceNo")).forEach(again::add);
        int n = 1;
        for (Row x : again) {
            db.insert("approval_request_stages", map("request_id", id, "stage_id", x.lng("stageId"), "round_no", round, "sequence_no", n++, "name", x.str("name"), "mandatory", x.bool("mandatory"), "approvals_required", x.integer("approvalsRequired")));
        }
        db.update("UPDATE approval_requests SET round_no = :n, status = 'PENDING', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("n", round, "now", Clock.now(), "id", id));
        advance(id);
    }

    private void escalate(Row r, Row s, String comment) {
        if (s.get("escalatedAt") != null) throw ApiException.conflict("ALREADY_ESCALATED", "This stage is already escalated.");
        if (s.get("escalateRoleId") == null && s.get("escalateUserId") == null) throw ApiException.rule("NO_ESCALATION", s.str("name") + " has nobody to escalate to.");
        db.update("UPDATE approval_request_stages SET escalated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", s.lng("id")));
        action(r.lng("id"), s.lng("id"), s.str("name"), r.integer("roundNo"), "ESCALATED", comment, null);
        Row now = active(r.lng("id"));
        tellApprovers(r, now, actors(r, now).keySet());
    }

    /**
     * Hands this stage of this request to somebody else. The approver gives it away themselves; somebody who manages workflows
     * can assign a stage whose approver is unavailable, but never to themself.
     */
    @Transactional
    public void delegate(long id, long toUser, String reason) {
        Row r = request(id);
        if (!OPEN.contains(r.str("status"))) throw ApiException.conflict("NOT_PENDING", "This request is no longer waiting for approval.");
        Row s = active(id);
        Long me = Principals.userIdOrNull();
        if (me == null) throw ApiException.forbidden("NOT_PERMITTED", "Only hospital staff can delegate.");
        if (reason == null || reason.trim().length() < 3) throw ApiException.rule("COMMENT_REQUIRED", "Say why you are handing this over.");
        boolean approver = eligible(r, s, false).contains(me) && !spent(r, s).contains(me);
        if (!approver && !Principals.can("hospital.workflows.manage")) throw ApiException.forbidden("NOT_YOUR_STAGE", "Only the approver of this stage can hand it over.");
        if (me.equals(r.lng("requesterId"))) throw ApiException.forbidden("OWN_REQUEST", "You cannot choose who approves your own request.");
        if (approver && !s.bool("allowDelegation")) throw ApiException.rule("DELEGATION_OFF", s.str("name") + " cannot be delegated.");
        if (toUser == me) throw ApiException.rule("DELEGATE_SELF", "Choose somebody else.");
        if (toUser == r.lng("requesterId")) throw ApiException.rule("OWN_REQUEST", "The person who raised the request cannot approve it.");
        if (spent(r, s).contains(toUser)) throw ApiException.rule("ALREADY_APPROVED", "That person has already approved a stage of this request.");
        Row to = db.require("User", "SELECT id, full_name, status FROM users WHERE tenant_id = :tenantId AND id = :id", map("id", toUser));
        if (!"ACTIVE".equals(to.str("status"))) throw ApiException.rule("USER_INACTIVE", to.str("fullName") + "'s account is not active.");
        try {
            db.insert("approval_delegations", map("request_stage_id", s.lng("id"), "from_user_id", me, "to_user_id", toUser, "reason", reason.trim(), "created_at", Clock.now()));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_DELEGATED", "You have already handed this to " + to.str("fullName") + ".");
        }
        action(id, s.lng("id"), s.str("name"), r.integer("roundNo"), "DELEGATED", "To " + to.str("fullName") + ": " + reason.trim(), null);
        tellApprovers(r, s, Set.of(toUser));
        audit.record("APPROVAL_DELEGATED", entity(r), r.lng("documentId"), name() + " handed the stage " + s.str("name") + " of " + r.str("documentNo") + " to " + to.str("fullName") + ": " + reason.trim(), r.lng("branchId"), null);
    }

    /** The requester answers a question and the clock carries on. */
    @Transactional
    public void answer(long id, String text) {
        Row r = request(id);
        if (!Objects.equals(r.lng("requesterId"), Principals.userIdOrNull())) throw ApiException.forbidden("NOT_PERMITTED", "Only the person who raised the request can answer.");
        if (!"INFO_REQUESTED".equals(r.str("status"))) throw ApiException.conflict("NO_QUESTION", "No question is waiting for an answer.");
        Row s = active(id);
        action(id, s.lng("id"), s.str("name"), r.integer("roundNo"), "INFO_PROVIDED", text, null);
        status(id, "PENDING");
        tellApprovers(r, s, actors(r, s).keySet());
    }

    /** Withdraws a request that is still being decided. Called by the document's own service, which has checked who is asking. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(String type, long documentId, String reason) {
        db.one("SELECT id FROM approval_requests WHERE tenant_id = :tenantId AND document_type = :t AND document_id = :d AND status IN ('PENDING','INFO_REQUESTED','RETURNED')", map("t", type, "d", documentId)).ifPresent(x -> {
            Row r = request(x.lng("id"));
            db.update("UPDATE approval_request_stages SET status = 'SUPERSEDED' WHERE tenant_id = :tenantId AND request_id = :r AND status IN ('ACTIVE','WAITING')", map("r", r.lng("id")));
            finish(r, "CANCELLED");
            action(r.lng("id"), null, null, r.integer("roundNo"), "CANCELLED", reason, null);
        });
    }

    /** Moves an open request to the version now active. It starts again from the first stage of that version. */
    @Transactional
    public void migrate(long id, String reason) {
        Row r = request(id);
        if (!OPEN.contains(r.str("status"))) throw ApiException.conflict("NOT_PENDING", "Only requests still being decided can be moved.");
        Row v = workflows.resolve(r.str("documentType"), r.str("category"));
        if (v.lng("id").equals(r.lng("versionId"))) throw ApiException.conflict("SAME_VERSION", "This request already uses the active workflow.");
        int round = r.integer("roundNo") + 1;
        db.update("UPDATE approval_request_stages SET status = 'SUPERSEDED' WHERE tenant_id = :tenantId AND request_id = :r", map("r", id));
        db.update("UPDATE approval_requests SET version_id = :v, round_no = :n, status = 'PENDING', updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("v", v.lng("id"), "n", round, "now", Clock.now(), "id", id));
        build(id, v.lng("id"), round, r.dec("amount"), r.str("documentNo"));
        action(id, null, null, round, "MIGRATED", "To " + v.str("name") + " version " + v.integer("versionNo") + ": " + reason, null);
        audit.record("APPROVAL_MIGRATED", entity(r), r.lng("documentId"), "Moved " + r.str("documentNo") + " to version " + v.integer("versionNo") + " of " + v.str("name") + ": " + reason, r.lng("branchId"), null);
        advance(id);
    }

    /** Escalates stages that have waited too long. Run by the hourly job. */
    @Transactional
    public int escalateDue() {
        int n = 0;
        for (Row due : db.list("""
                SELECT s.request_id FROM approval_request_stages s JOIN approval_requests r ON r.tenant_id = s.tenant_id AND r.id = s.request_id
                 WHERE s.tenant_id = :tenantId AND s.status = 'ACTIVE' AND s.escalated_at IS NULL AND s.due_at < :now AND r.status = 'PENDING'""", map("now", Clock.now()))) {
            Row r = request(due.lng("requestId")), s = active(due.lng("requestId"));
            if (s == null || s.get("escalatedAt") != null || (s.get("escalateRoleId") == null && s.get("escalateUserId") == null)) continue;
            escalate(r, s, "Not decided within " + s.integer("escalateAfterHours") + " hours");
            n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ reading

    private static final String COLUMNS = """
            r.id, r.document_type, r.document_id, r.document_no, r.title, r.category, r.amount, r.status, r.requester_id, r.requester_name, r.submitted_at, r.completed_at, d.name AS department_name,
            s.name AS stage_name, s.activated_at, s.due_at, s.escalated_at""";
    private static final String FROM = """
             \nFROM approval_requests r LEFT JOIN departments d ON d.tenant_id = r.tenant_id AND d.id = r.department_id
              LEFT JOIN approval_request_stages s ON s.tenant_id = r.tenant_id AND s.request_id = r.id AND s.status = 'ACTIVE' WHERE r.tenant_id = :tenantId""";

    /** Requests waiting for the signed-in person. */
    @Transactional
    public List<Row> inbox() {
        Long me = Principals.userIdOrNull();
        if (me == null) return List.of();
        List<Row> out = new ArrayList<>();
        // A cheap first cut in SQL; the engine's own rule then decides, so the inbox never offers what would be refused.
        for (Row r : db.list("SELECT " + COLUMNS + FROM + """
                 \nAND r.status IN ('PENDING','INFO_REQUESTED') AND r.requester_id <> :me AND EXISTS (SELECT 1 FROM approval_workflow_stages w WHERE w.tenant_id = s.tenant_id AND w.id = s.stage_id AND (
                       w.assignee_type = 'DEPARTMENT_HEAD' OR w.user_id = :me OR w.escalate_user_id = :me
                    OR EXISTS (SELECT 1 FROM user_roles ur WHERE ur.tenant_id = w.tenant_id AND ur.user_id = :me AND ur.role_id IN (w.role_id, w.escalate_role_id))
                    OR EXISTS (SELECT 1 FROM approval_delegations g WHERE g.tenant_id = s.tenant_id AND g.request_stage_id = s.id AND g.to_user_id = :me))) ORDER BY s.activated_at LIMIT 200""", map("me", me))) {
            Row full = db.require("Approval request", "SELECT r.*, v.distinct_approvers FROM approval_requests r JOIN approval_workflow_versions v ON v.tenant_id = r.tenant_id AND v.id = r.version_id WHERE r.tenant_id = :tenantId AND r.id = :id", map("id", r.lng("id")));
            if (actors(full, active(r.lng("id"))).containsKey(me)) out.add(r);
        }
        return out;
    }

    /** Everything, for people who oversee procurement; otherwise what the reader raised or acted on. */
    @Transactional(readOnly = true)
    public PageResult list(String status, String type, int page, int size) {
        boolean all = Principals.can("hospital.workflows.manage") || Principals.can("hospital.procurement.view_all");
        return db.page(COLUMNS, FROM + " AND (CAST(:s AS text) IS NULL OR r.status = :s) AND (CAST(:t AS text) IS NULL OR r.document_type = :t)"
                        + (all ? "" : " AND (r.requester_id = :me OR EXISTS (SELECT 1 FROM approval_actions a WHERE a.tenant_id = r.tenant_id AND a.request_id = r.id AND a.user_id = :me))"), "r.id DESC",
                map("s", status == null || status.isBlank() ? null : status, "t", type == null || type.isBlank() ? null : type, "me", Principals.userIdOrNull() == null ? 0 : Principals.userIdOrNull()), page, size);
    }

    /** The whole chain of one request, with its history and what the reader can do. */
    @Transactional(noRollbackFor = ApiException.class)
    public Map<String, Object> view(long id) {
        Row r = request(id);
        Row s = OPEN.contains(r.str("status")) ? active(id) : null;
        Long me = Principals.userIdOrNull();
        Map<Long, Long> actors = s == null ? Map.of() : actors(r, s);
        boolean mine = me != null && actors.containsKey(me), own = Objects.equals(me, r.lng("requesterId")), manager = Principals.can("hospital.workflows.manage");
        boolean acted = me != null && db.count("SELECT COUNT(*) FROM approval_actions WHERE tenant_id = :tenantId AND request_id = :r AND user_id = :u", map("r", id, "u", me)) > 0;
        if (!mine && !own && !manager && !acted && !Principals.can("hospital.procurement.view_all")) throw ApiException.notFound("Approval request");
        List<Row> chain = db.list(STAGES + " ORDER BY s.round_no, s.sequence_no", map("r", id));
        List<Row> people = actors.isEmpty() ? List.of() : db.list("SELECT id, full_name AS name FROM users WHERE tenant_id = :tenantId AND id IN (:ids) ORDER BY full_name", map("ids", actors.keySet()));
        List<String> can = new ArrayList<>();
        if (mine) {
            can.addAll(List.of("APPROVE", "REJECT", "RETURN", "REQUEST_INFO"));
            if (!s.bool("mandatory")) can.add("SKIP");
            if (s.get("escalatedAt") == null && (s.get("escalateRoleId") != null || s.get("escalateUserId") != null)) can.add("ESCALATE");
            if (s.bool("allowDelegation")) can.add("DELEGATE");
        } else if (manager && s != null && !own) can.add("DELEGATE");
        if (own && "INFO_REQUESTED".equals(r.str("status"))) can.add("ANSWER");
        if (manager && s != null) can.add("MIGRATE");
        return map("request", r, "stages", chain, "waitingFor", people, "can", can, "history",
                db.list("SELECT id, stage_name, round_no, action, user_name, on_behalf_of_name, comment, created_at FROM approval_actions WHERE tenant_id = :tenantId AND request_id = :r ORDER BY id", map("r", id)));
    }

    /** People a stage can be handed to. */
    @Transactional(readOnly = true)
    public List<Row> colleagues() {
        return db.list("SELECT id, full_name AS name FROM users WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND id <> :me ORDER BY full_name", map("me", Principals.userIdOrNull() == null ? 0 : Principals.userIdOrNull()));
    }

    Long requestId(String type, long documentId) {
        return db.one("SELECT id FROM approval_requests WHERE tenant_id = :tenantId AND document_type = :t AND document_id = :d", map("t", type, "d", documentId)).map(x -> x.lng("id")).orElse(null);
    }
}
