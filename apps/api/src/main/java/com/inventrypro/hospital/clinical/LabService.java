package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.hospital.Staff;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A laboratory request from the doctor's click to a result checked by a second person. */
@Service
@RequiredArgsConstructor
public class LabService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final Numbers numbers;
    private final OrderService orders;
    private final UsageService usage;
    private final NotificationService notifications;
    private final AuditService audit;

    // ------------------------------------------------------------------ the list of tests

    public record Parameter(@NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_]{0,29}") String key, @NotBlank @Size(max = 80) String label, @NotNull @Pattern(regexp = "NUMBER|TEXT|CHOICE") String type, @Size(max = 20) String unit, BigDecimal low, BigDecimal high, @Size(max = 20) List<@Size(max = 60) String> choices) {}

    public record TestForm(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,20}") String code, @NotBlank @Size(max = 160) String name, @NotNull @Pattern(regexp = "HAEMATOLOGY|CHEMISTRY|MICROBIOLOGY|SEROLOGY|PARASITOLOGY|URINALYSIS|ENDOCRINOLOGY|HISTOPATHOLOGY|OTHER") String category, @NotBlank @Size(max = 80) String specimen,
                           @Size(max = 80) String container, @Size(max = 500) String instructions, Long departmentId, @Min(1) Integer turnaroundHours, BigDecimal price, @NotEmpty @Size(max = 60) List<@Valid Parameter> parameters, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    @Transactional(readOnly = true)
    public List<Row> tests(String q, boolean all) {
        return db.list("""
                \nSELECT t.*, (SELECT c.passed FROM lab_controls c WHERE c.tenant_id = t.tenant_id AND c.test_id = t.id ORDER BY c.id DESC LIMIT 1) AS last_control_passed FROM lab_tests t
                 WHERE t.tenant_id = :tenantId AND (:all OR t.status = 'ACTIVE') AND (CAST(:like AS text) IS NULL OR t.name ILIKE :like OR t.code ILIKE :like) ORDER BY t.needs_setup AND :all DESC, t.uses DESC, t.name LIMIT 300""", map("all", all, "like", Clinic.text(q) == null ? null : "%" + q.trim() + "%"));
    }

    @Transactional
    public long test(Long id, TestForm f) {
        if (f.parameters().stream().map(Parameter::key).distinct().count() != f.parameters().size()) throw ApiException.rule("DUPLICATE_PARAMETER", "Two results have the same name.");
        for (Parameter p : f.parameters()) {
            if (p.low() != null && p.high() != null && p.low().compareTo(p.high()) > 0) throw ApiException.rule("RANGE", p.label() + ": the lower limit is above the upper limit.");
            if ("CHOICE".equals(p.type()) && (p.choices() == null || p.choices().isEmpty())) throw ApiException.rule("CHOICES", p.label() + ": list the choices.");
        }
        Map<String, Object> c = map("code", f.code(), "name", f.name().trim(), "category", f.category(), "specimen", f.specimen().trim(), "container", Clinic.text(f.container()), "instructions", Clinic.text(f.instructions()), "department_id", f.departmentId(), "turnaround_hours", f.turnaroundHours(), "price", f.price(),
                "parameters", SqlRows.json(f.parameters()), "status", f.status() == null ? "ACTIVE" : f.status());
        try {
            if (id == null) id = db.insertDoc("lab_tests", c);
            else {
                c.put("id", id);
                c.put("now", Clock.now());
                db.updateOne("""
                        \nUPDATE lab_tests SET code = :code, name = :name, category = :category, specimen = :specimen, container = :container, instructions = :instructions, department_id = :department_id, turnaround_hours = :turnaround_hours, price = :price, parameters = :parameters, needs_setup = FALSE, status = :status, updated_at = :now
                         WHERE tenant_id = :tenantId AND id = :id""", c, "NOT_FOUND", "Test was not found.");
            }
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("CODE_IN_USE", "Another test uses that code.");
        }
        audit.record("LAB_TEST_SAVED", "LAB_TEST", id, "Saved the laboratory test " + f.name().trim());
        return id;
    }

    // ------------------------------------------------------------------ asking for tests

    public record Pick(Long testId, @Size(max = 160) String name) {}

    public record LabOrderForm(@NotEmpty @Size(max = 30) List<@Valid Pick> tests, @Pattern(regexp = "ROUTINE|URGENT|STAT") String priority, @Size(max = 500) String indication, @Size(max = 1000) String instructions) {}

    @Transactional
    public DocRef order(long patientId, Long encounterId, LabOrderForm f) {
        clinic.chart(patientId);
        Row patient = clinic.active(patientId);
        List<Row> tests = new ArrayList<>();
        for (Pick p : f.tests()) {
            Row t = p.testId() != null ? db.require("Test", "SELECT * FROM lab_tests WHERE tenant_id = :tenantId AND id = :id AND status = 'ACTIVE'", map("id", p.testId())) : typed(p.name());
            if (tests.stream().noneMatch(x -> x.lng("id").equals(t.lng("id")))) tests.add(t);
        }
        DocRef o = orders.create(patient, encounterId, "LAB", String.join(", ", tests.stream().map(t -> t.str("name")).toList()), f.priority(), null, f.indication(), f.instructions());
        Instant now = Clock.now();
        for (Row t : tests) {
            db.insert("lab_items", map("order_id", o.id(), "patient_id", patientId, "test_id", t.lng("id"), "test_name", t.str("name"), "status", "AWAITING_COLLECTION", "created_at", now, "updated_at", now));
            db.update("UPDATE lab_tests SET uses = uses + 1 WHERE tenant_id = :tenantId AND id = :id", map("id", t.lng("id")));
        }
        notifications.sendToOthers(NotificationEvent.LAB_ORDER_NEW, "STAT".equals(f.priority()) ? "WARNING" : "INFO", ("STAT".equals(f.priority()) ? "Urgent laboratory request " : "New laboratory request ") + o.number(), tests.size() + " test(s) from " + staff.actor() + ".", "/hospital/lab?open=" + o.id(), null);
        return o;
    }

    /** A test the doctor typed joins the list at once, and the laboratory is asked to complete its details. */
    private Row typed(String name) {
        String n = Clinic.text(name);
        if (n == null || n.length() < 2) throw ApiException.badRequest("TEST", "Choose or type a test.");
        String clean = n.replaceAll("\\s+", " ");
        return db.one("SELECT * FROM lab_tests WHERE tenant_id = :tenantId AND (lower(name) = lower(:n) OR lower(code) = lower(:n)) ORDER BY status LIMIT 1", map("n", clean)).orElseGet(() -> {
            long id = db.insertDoc("lab_tests", map("code", "NEW-" + Long.toString(Clock.now().toEpochMilli() * 100 + java.util.concurrent.ThreadLocalRandom.current().nextInt(100), 36).toUpperCase(), "name", clean, "category", "OTHER", "specimen", "To be confirmed", "needs_setup", true,
                    "parameters", SqlRows.json(List.of(new Parameter("result", "Result", "TEXT", null, null, null, null)))));
            return db.require("Test", "SELECT * FROM lab_tests WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        });
    }

    // ------------------------------------------------------------------ the bench

    private static final String ITEM = """
            \nSELECT i.*, t.code AS test_code, t.category, t.specimen, t.container, t.instructions AS test_instructions, t.parameters, t.turnaround_hours, t.needs_setup, o.order_no, o.priority, o.indication, o.instructions, o.ordered_at, o.clinician_name, o.clinician_user_id, o.encounter_id, o.inpatient,
                   p.patient_no, p.full_name AS patient_name, p.sex, p.date_of_birth, s.specimen_no, s.status AS specimen_status, s.collected_at, s.collected_by_name, s.received_at, s.received_by_name, s.reject_reason,
                   r.id AS result_id, r.version_no, r.results, r.abnormal, r.comments, r.interpretation, r.amend_reason, r.entered_by, r.entered_by_name, r.entered_at, r.verified_by_name, r.verified_at,
                   (SELECT c.passed FROM lab_controls c WHERE c.tenant_id = i.tenant_id AND c.test_id = i.test_id ORDER BY c.id DESC LIMIT 1) AS last_control_passed
              FROM lab_items i JOIN lab_tests t ON t.tenant_id = i.tenant_id AND t.id = i.test_id JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id JOIN patients p ON p.tenant_id = i.tenant_id AND p.id = i.patient_id
              LEFT JOIN lab_specimens s ON s.tenant_id = i.tenant_id AND s.id = i.specimen_id LEFT JOIN LATERAL (SELECT * FROM lab_results z WHERE z.tenant_id = i.tenant_id AND z.item_id = i.id ORDER BY z.version_no DESC LIMIT 1) r ON TRUE WHERE i.tenant_id = :tenantId""";

    /** COLLECT, RECEIVE, WORK, VERIFY, DONE or ALL. */
    @Transactional(readOnly = true)
    public List<Row> worklist(String view, String q, LocalDate from, LocalDate to) {
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        return db.list(ITEM + """
                 \nAND CASE :view WHEN 'COLLECT' THEN i.status IN ('ORDERED','AWAITING_COLLECTION','REJECTED_SPECIMEN') WHEN 'RECEIVE' THEN i.status = 'COLLECTED' WHEN 'WORK' THEN i.status IN ('RECEIVED','PROCESSING') WHEN 'VERIFY' THEN i.status IN ('AWAITING_VERIFICATION','VERIFIED') WHEN 'DONE' THEN i.status IN ('RELEASED','CANCELLED')
                     WHEN 'OPEN' THEN i.status NOT IN ('RELEASED','CANCELLED') ELSE TRUE END
                 AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR o.order_no ILIKE :like OR i.test_name ILIKE :like OR s.specimen_no ILIKE :like) AND (CAST(:from AS date) IS NULL OR o.ordered_at >= :from) AND (CAST(:to AS date) IS NULL OR o.ordered_at < CAST(:to AS date) + 1)
                 ORDER BY CASE o.priority WHEN 'STAT' THEN 0 WHEN 'URGENT' THEN 1 ELSE 2 END, CASE WHEN :view IN ('DONE','ALL') THEN -i.id ELSE i.id END LIMIT 300""", map("view", view == null ? "OPEN" : view, "like", like, "from", from, "to", to));
    }

    @Transactional(readOnly = true)
    public Row counts() {
        return db.require("Laboratory", """
                \nSELECT COUNT(*) FILTER (WHERE status IN ('ORDERED','AWAITING_COLLECTION','REJECTED_SPECIMEN')) AS collect, COUNT(*) FILTER (WHERE status = 'COLLECTED') AS receive, COUNT(*) FILTER (WHERE status IN ('RECEIVED','PROCESSING')) AS work, COUNT(*) FILTER (WHERE status IN ('AWAITING_VERIFICATION','VERIFIED')) AS verify,
                       COUNT(*) FILTER (WHERE status = 'RELEASED' AND released_at >= :day) AS released_today FROM lab_items WHERE tenant_id = :tenantId""", map("day", clinic.at(staff.today(), java.time.LocalTime.MIN)));
    }

    @Transactional
    public Row item(long id) {
        Row i = db.require("Test", ITEM + " AND i.id = :id", map("id", id));
        if (!Principals.can("lab.work") && !Principals.can("lab.verify")) clinic.chart(i.lng("patientId"));
        i.put("versions", db.list("SELECT version_no, results, abnormal, comments, interpretation, amend_reason, entered_by_name, entered_at, verified_by_name, verified_at FROM lab_results WHERE tenant_id = :tenantId AND item_id = :id ORDER BY version_no DESC", map("id", id)));
        i.put("history", clinic.events("LAB_ITEM", id));
        i.put("expected", usage.expected(i.lng("testId"), null));
        i.put("used", db.list("SELECT u.usage_no, u.purpose, u.used_by_name, u.created_at, l.product_name, l.quantity, l.unit_code, l.batch_no FROM stock_usages u JOIN stock_usage_lines l ON l.tenant_id = u.tenant_id AND l.usage_id = u.id WHERE u.tenant_id = :tenantId AND u.lab_item_id = :id ORDER BY l.id", map("id", id)));
        return i;
    }

    private Row locked(long id) {
        return db.require("Test", "SELECT i.*, o.clinician_user_id, o.order_no, o.encounter_id, t.parameters FROM lab_items i JOIN clinical_orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id JOIN lab_tests t ON t.tenant_id = i.tenant_id AND t.id = i.test_id WHERE i.tenant_id = :tenantId AND i.id = :id FOR UPDATE OF i", map("id", id));
    }

    private void move(Row item, String to, String action, String note, String... from) {
        if (!List.of(from).contains(item.str("status"))) throw ApiException.conflict("WRONG_STEP", item.str("testName") + " is at the step " + item.str("status").toLowerCase().replace('_', ' ') + ". Refresh and try again.");
        db.update("UPDATE lab_items SET status = :s, status_note = :n, released_at = CASE WHEN :s = 'RELEASED' THEN :now ELSE released_at END, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", to, "n", Clinic.cut(note, 500), "now", Clock.now(), "id", item.lng("id")));
        clinic.event("LAB_ITEM", item.lng("id"), action, item.str("status"), to, note);
        settle(item.lng("orderId"));
    }

    private void settle(long order) {
        List<String> s = db.list("SELECT status FROM lab_items WHERE tenant_id = :tenantId AND order_id = :o", map("o", order)).stream().map(r -> r.str("status")).toList();
        String to = s.stream().allMatch("CANCELLED"::equals) ? "CANCELLED" : s.stream().allMatch(x -> List.of("RELEASED", "CANCELLED").contains(x)) ? "RESULT_AVAILABLE" : s.stream().allMatch(x -> List.of("ORDERED", "AWAITING_COLLECTION").contains(x)) ? "PENDING" : "IN_PROGRESS";
        db.update("UPDATE clinical_orders SET status = :s, completed_at = CASE WHEN :s = 'RESULT_AVAILABLE' THEN :now END, updated_at = :now WHERE tenant_id = :tenantId AND id = :o AND status <> :s AND NOT (status = 'COMPLETED' AND :s = 'RESULT_AVAILABLE')", map("s", to, "now", Clock.now(), "o", order));
        if (List.of("CANCELLED", "RESULT_AVAILABLE").contains(to)) orders.back(orders.order(order).lng("encounterId"));
    }

    /** One specimen can serve several tests of the same request. */
    @Transactional
    public Row collect(List<Long> itemIds, String specimen) {
        List<Row> items = itemIds.stream().distinct().sorted().map(this::locked).toList();
        if (items.isEmpty()) throw ApiException.badRequest("TESTS", "Choose the tests.");
        if (items.stream().map(i -> i.lng("orderId")).distinct().count() > 1) throw ApiException.rule("ONE_REQUEST", "A specimen belongs to one request.");
        String no = numbers.next(DocType.SPECIMEN);
        Instant now = Clock.now();
        long id = db.insert("lab_specimens", map("specimen_no", no, "order_id", items.getFirst().lng("orderId"), "patient_id", items.getFirst().lng("patientId"), "specimen", specimen.trim(), "collected_by", Principals.userIdOrNull(), "collected_by_name", staff.actor(), "collected_at", now, "updated_at", now));
        for (Row i : items) {
            db.update("UPDATE lab_items SET specimen_id = :s WHERE tenant_id = :tenantId AND id = :id", map("s", id, "id", i.lng("id")));
            move(i, "COLLECTED", "COLLECTED", no, "ORDERED", "AWAITING_COLLECTION", "REJECTED_SPECIMEN");
        }
        return db.require("Specimen", "SELECT * FROM lab_specimens WHERE tenant_id = :tenantId AND id = :id", map("id", id));
    }

    @Transactional
    public void receive(long specimenId, boolean accept, String reason) {
        Row s = db.require("Specimen", "SELECT * FROM lab_specimens WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", specimenId));
        if (!"COLLECTED".equals(s.str("status"))) throw ApiException.conflict("ALREADY_DECIDED", "This specimen was already dealt with.");
        if (!accept && (reason == null || reason.trim().length() < 3)) throw ApiException.rule("REASON_REQUIRED", "Say why the specimen cannot be used.");
        db.update("UPDATE lab_specimens SET status = :s, received_by_name = :by, received_at = :now, reject_reason = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", accept ? "RECEIVED" : "REJECTED", "by", staff.actor(), "now", Clock.now(), "r", accept ? null : reason.trim(), "id", specimenId));
        for (Row r : db.list("SELECT id FROM lab_items WHERE tenant_id = :tenantId AND specimen_id = :s AND status = 'COLLECTED' ORDER BY id", map("s", specimenId))) move(locked(r.lng("id")), accept ? "RECEIVED" : "REJECTED_SPECIMEN", accept ? "RECEIVED" : "SPECIMEN_REJECTED", reason, "COLLECTED");
        if (!accept) orders.tell(orders.order(s.lng("orderId")), "WARNING", "A specimen must be taken again");
    }

    @Transactional
    public void start(long itemId) {
        move(locked(itemId), "PROCESSING", "STARTED", null, "RECEIVED");
    }

    @Transactional
    public void cancel(long itemId, String reason) {
        Row i = locked(itemId);
        if (!Principals.can("lab.work")) clinic.chart(i.lng("patientId"));
        if (reason == null || reason.trim().length() < 3) throw ApiException.rule("REASON_REQUIRED", "Give the reason.");
        move(i, "CANCELLED", "CANCELLED", reason.trim(), "ORDERED", "AWAITING_COLLECTION", "REJECTED_SPECIMEN", "COLLECTED", "RECEIVED", "PROCESSING");
    }

    public record ResultForm(@NotEmpty Map<@Size(max = 30) String, @Size(max = 2000) String> values, Boolean abnormal, @Size(max = 1000) String comments, @Size(max = 2000) String interpretation, @Size(max = 500) String amendReason, Long warehouseId, @Size(max = 40) List<UsageService.@Valid UseLine> used) {}

    /** Results as measured, checked against the laboratory's own ranges, with the reagents the scientist confirms were used. */
    @Transactional
    public void enter(long itemId, ResultForm f) {
        Row i = locked(itemId);
        boolean amend = "RELEASED".equals(i.str("status"));
        if (amend && (f.amendReason() == null || f.amendReason().trim().length() < 5)) throw ApiException.rule("REASON_REQUIRED", "Say why a released result is being changed. The first one is kept.");
        List<Map<String, Object>> out = new ArrayList<>();
        boolean abnormal = Boolean.TRUE.equals(f.abnormal());
        for (JsonNode p : (JsonNode) i.get("parameters")) {
            String key = p.get("key").asText(), label = p.get("label").asText(), type = p.path("type").asText("TEXT"), v = Clinic.text(f.values().get(key));
            if (v == null) continue;
            BigDecimal low = number(p, "low"), high = number(p, "high");
            String flag = null;
            if ("NUMBER".equals(type)) {
                BigDecimal n;
                try {
                    n = new BigDecimal(v);
                } catch (NumberFormatException e) {
                    throw ApiException.rule("NUMBER", label + " must be a number.");
                }
                flag = low != null && n.compareTo(low) < 0 ? "LOW" : high != null && n.compareTo(high) > 0 ? "HIGH" : null;
            }
            abnormal |= flag != null;
            out.add(map("key", key, "label", label, "value", v, "unit", p.path("unit").isTextual() ? p.get("unit").asText() : null, "low", low, "high", high, "flag", flag));
        }
        if (out.isEmpty()) throw ApiException.rule("EMPTY_RESULT", "Enter at least one result.");
        Instant now = Clock.now();
        Map<String, Object> c = map("results", SqlRows.json(out), "abnormal", abnormal, "comments", Clinic.text(f.comments()), "interpretation", Clinic.text(f.interpretation()), "entered_by", Principals.userIdOrNull(), "entered_by_name", staff.actor(), "entered_at", now);
        Row last = db.one("SELECT id, version_no, verified_at FROM lab_results WHERE tenant_id = :tenantId AND item_id = :i ORDER BY version_no DESC LIMIT 1", map("i", itemId)).orElse(null);
        if (last != null && last.get("verifiedAt") == null) {
            c.put("id", last.lng("id"));
            db.update("UPDATE lab_results SET results = :results, abnormal = :abnormal, comments = :comments, interpretation = :interpretation, entered_by = :entered_by, entered_by_name = :entered_by_name, entered_at = :entered_at WHERE tenant_id = :tenantId AND id = :id", c);
        } else {
            c.put("item_id", itemId);
            c.put("version_no", last == null ? 1 : last.integer("versionNo") + 1);
            c.put("amend_reason", amend ? f.amendReason().trim() : null);
            db.insert("lab_results", c);
        }
        move(i, "AWAITING_VERIFICATION", amend ? "AMENDED" : "RESULT_ENTERED", f.amendReason(), "RECEIVED", "PROCESSING", "AWAITING_VERIFICATION", "RELEASED");
        if (f.used() != null && !f.used().isEmpty()) consume(itemId, "LAB_TEST", f.warehouseId(), f.used(), null);
        notifications.sendToOthers(NotificationEvent.LAB_TO_VERIFY, abnormal ? "WARNING" : "INFO", "Results to verify", i.str("orderNo") + ", entered by " + staff.actor() + ".", "/hospital/lab?view=VERIFY", null);
    }

    private static BigDecimal number(JsonNode p, String k) {
        return p.path(k).isNumber() ? p.get(k).decimalValue() : null;
    }

    private void consume(long itemId, String purpose, Long warehouse, List<UsageService.UseLine> used, String notes) {
        if (warehouse == null) throw ApiException.rule("STORE", "Choose the laboratory store the items came from.");
        usage.use(new UsageService.UseForm(warehouse, purpose, null, null, itemId, notes, used));
    }

    /** A run that failed or must be repeated. Its reagents are recorded apart from the test's own. */
    @Transactional
    public void repeat(long itemId, boolean failed, String reason, Long warehouseId, List<UsageService.UseLine> used) {
        Row i = locked(itemId);
        if (reason == null || reason.trim().length() < 3) throw ApiException.rule("REASON_REQUIRED", "Say why the test is being repeated.");
        move(i, "PROCESSING", failed ? "TEST_FAILED" : "TEST_REPEATED", reason.trim(), "RECEIVED", "PROCESSING", "AWAITING_VERIFICATION");
        if (used != null && !used.isEmpty()) consume(itemId, failed ? "FAILED_TEST" : "REPEAT_TEST", warehouseId, used, reason.trim());
    }

    /** Released by somebody other than the person who entered it. */
    @Transactional
    public void verify(long itemId, String interpretation) {
        Row i = locked(itemId);
        Row r = db.one("SELECT * FROM lab_results WHERE tenant_id = :tenantId AND item_id = :i ORDER BY version_no DESC LIMIT 1 FOR UPDATE", map("i", itemId)).orElseThrow(() -> ApiException.rule("NO_RESULT", "No result has been entered."));
        if (r.get("verifiedAt") != null) throw ApiException.conflict("ALREADY_VERIFIED", "This result was already released.");
        if (Objects.equals(r.lng("enteredBy"), Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "Somebody other than the person who entered the result must verify it.");
        db.update("UPDATE lab_results SET interpretation = COALESCE(:t, interpretation), verified_by = :u, verified_by_name = :by, verified_at = :now WHERE tenant_id = :tenantId AND id = :id", map("t", Clinic.text(interpretation), "u", Principals.userIdOrNull(), "by", staff.actor(), "now", Clock.now(), "id", r.lng("id")));
        move(i, "RELEASED", "RELEASED", null, "AWAITING_VERIFICATION");
        if (r.integer("versionNo") > 1) db.update("UPDATE clinical_orders SET status = 'RESULT_AVAILABLE', reviewed_at = NULL, reviewed_by_name = NULL, updated_at = :now WHERE tenant_id = :tenantId AND id = :o", map("now", Clock.now(), "o", i.lng("orderId")));
        audit.record("RESULT_RELEASED", "ORDER", i.lng("orderId"), staff.actor() + " released a result on " + i.str("orderNo") + (r.integer("versionNo") > 1 ? " (amended, version " + r.integer("versionNo") + ")" : ""));
        orders.tell(orders.order(i.lng("orderId")), r.bool("abnormal") ? "WARNING" : "SUCCESS", r.integer("versionNo") > 1 ? "A result was corrected" : r.bool("abnormal") ? "A result outside the range is ready" : "A result is ready");
    }

    // ------------------------------------------------------------------ quality control

    public record ControlForm(@NotNull Long testId, @NotBlank @Size(max = 60) String lotNo, @Size(max = 40) String level, @NotBlank @Size(max = 120) String expected, @NotBlank @Size(max = 120) String measured, boolean passed, @Size(max = 500) String actionTaken, Long warehouseId, @Size(max = 40) List<UsageService.@Valid UseLine> used) {}

    @Transactional
    public long control(ControlForm f) {
        Row t = db.require("Test", "SELECT name FROM lab_tests WHERE tenant_id = :tenantId AND id = :id", map("id", f.testId()));
        if (!f.passed() && (f.actionTaken() == null || f.actionTaken().trim().length() < 3)) throw ApiException.rule("ACTION_REQUIRED", "Say what was done about the failed control.");
        long id = db.insert("lab_controls", map("test_id", f.testId(), "lot_no", f.lotNo().trim(), "level", Clinic.text(f.level()), "expected", f.expected().trim(), "measured", f.measured().trim(), "passed", f.passed(), "action_taken", Clinic.text(f.actionTaken()), "run_by", Principals.userIdOrNull(), "run_by_name", staff.actor(), "created_at", Clock.now()));
        if (f.used() != null && !f.used().isEmpty()) {
            if (f.warehouseId() == null) throw ApiException.rule("STORE", "Choose the laboratory store the items came from.");
            usage.use(new UsageService.UseForm(f.warehouseId(), "QUALITY_CONTROL", null, null, null, "Control for " + t.str("name") + ", lot " + f.lotNo().trim(), f.used()));
        }
        return id;
    }

    @Transactional(readOnly = true)
    public List<Row> controls() {
        return db.list("SELECT c.*, t.name AS test_name FROM lab_controls c JOIN lab_tests t ON t.tenant_id = c.tenant_id AND t.id = c.test_id WHERE c.tenant_id = :tenantId ORDER BY c.id DESC LIMIT 200");
    }
}
