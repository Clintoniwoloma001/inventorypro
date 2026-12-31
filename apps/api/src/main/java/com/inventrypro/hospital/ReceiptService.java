package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.purchasing.GoodsReceived;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A second person confirms that goods arrived: a delivery from a supplier, a move between stores, or items issued to a
 * department. Whoever recorded the hand-over cannot confirm it. A shortage changes no stock by itself; it raises a loss alert
 * so that somebody looks into it and records what really happened.
 */
@Service
@RequiredArgsConstructor
public class ReceiptService {
    private static final String DOCUMENTS = """
            (SELECT 'DEPARTMENT' AS type, d.id, d.dispense_no AS number, w.name AS from_name, d.department_name AS to_name, d.branch_id, d.given_by_user_id AS giver_id, d.given_by_name AS giver_name, d.received_by_name AS taker_name,
                    d.received_by_employee_id AS employee_id, d.department_id, d.created_at
               FROM dispensings d JOIN warehouses w ON w.tenant_id = d.tenant_id AND w.id = d.warehouse_id WHERE d.tenant_id = :tenantId AND d.kind = 'DEPARTMENT'
             UNION ALL
             SELECT 'SUPPLIER', g.id, g.grn_no, s.name, w.name, g.branch_id, g.created_by, COALESCE(u.full_name, 'InventryPro'), NULL, NULL, NULL, g.created_at
               FROM goods_receipts g JOIN suppliers s ON s.tenant_id = g.tenant_id AND s.id = g.supplier_id JOIN warehouses w ON w.tenant_id = g.tenant_id AND w.id = g.warehouse_id
               LEFT JOIN users u ON u.tenant_id = g.tenant_id AND u.id = g.created_by WHERE g.tenant_id = :tenantId
             UNION ALL
             SELECT 'TRANSFER', t.id, t.transfer_no, f.name, w.name, t.to_branch_id, t.dispatched_by, COALESCE(u.full_name, 'InventryPro'), NULL, NULL, w.department_id, t.created_at
               FROM stock_transfers t JOIN warehouses f ON f.tenant_id = t.tenant_id AND f.id = t.from_warehouse_id JOIN warehouses w ON w.tenant_id = t.tenant_id AND w.id = t.to_warehouse_id
               LEFT JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.dispatched_by WHERE t.tenant_id = :tenantId AND t.status = 'RECEIVED')""";
    /** Who may confirm: for a department, whoever collected the items, its head or its staff; otherwise people who keep stock. */
    private static final String MINE = """
            (x.giver_id IS DISTINCT FROM :me AND (:admin OR CASE WHEN x.type = 'DEPARTMENT' THEN x.employee_id = :emp OR x.department_id IN (:deps) WHEN x.type = 'TRANSFER' THEN :keeper OR x.department_id IN (:deps) ELSE :keeper END))""";
    private static final Map<String, String> LINES = Map.of(
            "DEPARTMENT", "SELECT l.id, l.product_name AS name, l.unit_code, l.batch_no, l.quantity FROM dispensing_lines l WHERE l.tenant_id = :tenantId AND l.dispensing_id = :id ORDER BY l.line_no",
            "SUPPLIER", """
                    SELECT l.id, p.name, u.code AS unit_code, l.batch_no, l.base_quantity AS quantity FROM goods_receipt_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                      JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id WHERE l.tenant_id = :tenantId AND l.receipt_id = :id ORDER BY l.id""",
            "TRANSFER", """
                    SELECT l.id, p.name, u.code AS unit_code, l.batch_no, l.base_quantity AS quantity FROM stock_transfer_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                      JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id WHERE l.tenant_id = :tenantId AND l.transfer_id = :id ORDER BY l.line_no""");

    private final TenantDb db;
    private final Staff staff;
    private final OrgSettings settings;
    private final AuditService audit;
    private final LossPrevention flags;
    private final NotificationService notifications;

    public record Counted(@NotNull Long lineId, @NotNull @DecimalMin("0") BigDecimal received) {}

    /** {@code lines} names only what was short; everything else arrived in full. */
    public record Confirmation(@Size(max = 200) List<@Valid Counted> lines, @Size(max = 500) String notes) {}

    private Map<String, Object> reader(Map<String, Object> p) {
        Row me = staff.me().orElse(null);
        List<Long> deps = new ArrayList<>(List.of(0L));
        if (me != null && "ACTIVE".equals(me.str("status"))) {
            if (me.lng("departmentId") != null) deps.add(me.lng("departmentId"));
            db.list("SELECT id FROM departments WHERE tenant_id = :tenantId AND head_employee_id = :e", map("e", me.lng("id"))).forEach(d -> deps.add(d.lng("id")));
        }
        p.putAll(map("me", Principals.userIdOrNull() == null ? 0L : Principals.userIdOrNull(), "emp", me == null ? 0L : me.lng("id"), "deps", deps, "admin", Principals.can("org.manage"),
                "keeper", Principals.can("purchases.receive") || Principals.can("hospital.stock.manage"),
                "wide", Principals.can("org.manage") || Principals.can("audit.view") || Principals.can("hospital.stock.manage")));
        return BranchScope.params(p);
    }

    private static final String JOINED = "\nFROM " + DOCUMENTS + " x LEFT JOIN receipt_confirmations c ON c.tenant_id = :tenantId AND c.document_type = x.type AND c.document_id = x.id";

    @Transactional(readOnly = true)
    public PageResult list(String status, int page, int size) {
        return db.page("x.type, x.id, x.number, x.from_name, x.to_name, x.giver_name, x.taker_name, x.created_at, c.id IS NOT NULL AS confirmed, c.complete, c.confirmed_by_name, c.confirmed_at, " + MINE + " AS mine",
                JOINED + "\nWHERE (:wide OR " + MINE + " OR x.giver_id = :me) AND (CAST(:s AS text) IS NULL OR (:s = 'WAITING' AND c.id IS NULL) OR (:s = 'CONFIRMED' AND c.id IS NOT NULL) OR (:s = 'SHORT' AND NOT c.complete))" + BranchScope.clause("x.branch_id"),
                "x.created_at DESC, x.id DESC", reader(map("s", status == null || status.isBlank() ? null : status)), page, size);
    }

    /** How many wait for the reader. */
    @Transactional(readOnly = true)
    public long waiting() {
        return db.count("SELECT COUNT(*)" + JOINED + "\nWHERE c.id IS NULL AND " + MINE + BranchScope.clause("x.branch_id"), reader(map()));
    }

    @Transactional(readOnly = true)
    public Row get(String type, long id) {
        Row r = db.require("Delivery", "SELECT x.*, c.complete, c.shortages, c.notes AS confirm_notes, c.confirmed_by_name, c.confirmed_at, " + MINE + " AS mine" + JOINED
                + "\nWHERE x.type = :type AND x.id = :id AND (:wide OR " + MINE + " OR x.giver_id = :me)" + BranchScope.clause("x.branch_id"), reader(map("type", type, "id", id)));
        r.put("lines", db.list(LINES.get(type), map("id", id)));
        return r;
    }

    @Transactional
    public Row confirm(String type, long id, Confirmation f) {
        Row r = get(type, id);
        if (r.get("confirmedAt") != null) throw ApiException.conflict("ALREADY_CONFIRMED", r.str("confirmedByName") + " has already confirmed this.");
        if (r.lng("giverId") != null && r.lng("giverId").equals(Principals.userIdOrNull())) throw ApiException.rule("SAME_PERSON", "You recorded this yourself. Somebody else must confirm that it arrived.");
        if (!r.bool("mine")) throw ApiException.forbidden("NOT_PERMITTED", "DEPARTMENT".equals(type) ? "Only " + r.str("toName") + " can confirm this." : "Only people who keep stock can confirm this.");
        @SuppressWarnings("unchecked") List<Row> lines = (List<Row>) r.get("lines");
        List<Map<String, Object>> shorts = new ArrayList<>();
        List<String> what = new ArrayList<>();
        for (Counted c : f.lines() == null ? List.<Counted>of() : f.lines()) {
            Row l = lines.stream().filter(x -> x.lng("id").equals(c.lineId())).findFirst().orElseThrow(() -> ApiException.notFound("Item"));
            int d = c.received().compareTo(l.dec("quantity"));
            if (d > 0) throw ApiException.rule("OVER_RECEIVED", "Only " + StoreService.plain(l.dec("quantity")) + " " + l.str("unitCode") + " of " + l.str("name") + " were recorded.");
            if (d == 0) continue;
            shorts.add(map("lineId", l.lng("id"), "name", l.str("name"), "unitCode", l.str("unitCode"), "sent", l.dec("quantity"), "received", c.received()));
            what.add(StoreService.plain(c.received()) + " of " + StoreService.plain(l.dec("quantity")) + " " + l.str("unitCode") + " " + l.str("name"));
        }
        if (!shorts.isEmpty() && (f.notes() == null || f.notes().trim().length() < 5)) throw ApiException.rule("REASON_REQUIRED", "Say what happened to the missing items.");
        String who = staff.actor();
        if (db.update("""
                INSERT INTO receipt_confirmations (tenant_id, document_type, document_id, document_no, complete, shortages, notes, confirmed_by_user_id, confirmed_by_name, confirmed_at)
                VALUES (:tenantId, :type, :id, :no, :ok, :short, :notes, :u, :who, :now) ON CONFLICT DO NOTHING""",
                map("type", type, "id", id, "no", r.str("number"), "ok", shorts.isEmpty(), "short", shorts.isEmpty() ? null : SqlRows.json(shorts), "notes", f.notes(), "u", Principals.userIdOrNull(), "who", who, "now", Clock.now())) == 0) {
            throw ApiException.conflict("ALREADY_CONFIRMED", "Somebody else has just confirmed this.");
        }
        String link = link(type, id), about = r.str("number") + " from " + r.str("fromName") + " to " + r.str("toName");
        audit.record("RECEIPT_CONFIRMED", "RECEIPT", id, who + (shorts.isEmpty() ? " confirmed receiving " : " received less than recorded on ") + about + (shorts.isEmpty() ? "" : ": " + String.join(", ", what) + ". " + f.notes().trim()), r.lng("branchId"), null);
        if (!shorts.isEmpty()) {
            flags.flag("RECEIPT_SHORT", "CRITICAL", "Goods missing on " + r.str("number"), "Received " + String.join(", ", what) + ", handed over by " + r.str("giverName") + ". " + f.notes().trim(), link, r.lng("branchId"), "RECEIPT", id, null);
        }
        if (r.lng("giverId") != null) {
            notifications.sendTo(List.of(r.lng("giverId")), NotificationEvent.RECEIPT_CONFIRMED, shorts.isEmpty() ? "SUCCESS" : "WARNING", who + (shorts.isEmpty() ? " confirmed " : " reported goods missing on ") + r.str("number"),
                    shorts.isEmpty() ? "Everything on " + about + " arrived." : "Received " + String.join(", ", what) + ".", link, null);
        }
        return get(type, id);
    }

    private static String link(String type, long id) {
        return "/hospital/receipts?open=" + type + "-" + id;
    }

    // ------------------------------------------------------------------ telling people

    @EventListener
    void delivered(GoodsReceived g) {
        if (settings.hospital()) ask("SUPPLIER", g.receiptId(), null);
    }

    /** Asks the people who can confirm. {@code dedupe} is null for the first request. */
    void ask(String type, long id, String dedupe) {
        Row r = db.require("Delivery", "SELECT x.* FROM " + DOCUMENTS + " x WHERE x.type = :type AND x.id = :id", map("type", type, "id", id));
        List<Long> people = "DEPARTMENT".equals(type)
                ? ids("""
                    SELECT DISTINCT u.id FROM employees e JOIN users u ON u.tenant_id = e.tenant_id AND u.id = e.user_id AND u.status = 'ACTIVE' LEFT JOIN departments d ON d.tenant_id = e.tenant_id AND d.id = :dep
                     WHERE e.tenant_id = :tenantId AND e.status = 'ACTIVE' AND (e.id = :emp OR e.id = d.head_employee_id) AND u.id IS DISTINCT FROM :giver""", r)
                : ids("""
                    SELECT u.id FROM users u WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND NOT u.is_owner AND u.id IS DISTINCT FROM :giver
                       AND EXISTS (SELECT 1 FROM user_roles ur JOIN role_permissions rp ON rp.tenant_id = ur.tenant_id AND rp.role_id = ur.role_id
                             WHERE ur.tenant_id = u.tenant_id AND ur.user_id = u.id AND rp.permission_code IN ('purchases.receive', 'hospital.stock.manage'))
                       AND (u.all_branches OR EXISTS (SELECT 1 FROM user_branches b WHERE b.tenant_id = u.tenant_id AND b.user_id = u.id AND b.branch_id = :branch))""", r);
        // Nobody else can: the owner is asked, so goods never go unchecked because a role is empty.
        if (people.isEmpty()) people = ids("SELECT u.id FROM users u WHERE u.tenant_id = :tenantId AND u.status = 'ACTIVE' AND u.is_owner AND u.id IS DISTINCT FROM :giver", r);
        notifications.sendTo(people, NotificationEvent.RECEIPT_TO_CONFIRM, dedupe == null ? "INFO" : "WARNING", (dedupe == null ? "Confirm you received " : "Still not confirmed: ") + r.str("number"),
                r.str("giverName") + " recorded goods from " + r.str("fromName") + " to " + r.str("toName") + ". Count them and confirm, or report what is missing.", link(type, id), dedupe);
    }

    private List<Long> ids(String sql, Row r) {
        return db.list(sql, map("giver", r.lng("giverId") == null ? 0L : r.lng("giverId"), "emp", r.lng("employeeId"), "dep", r.lng("departmentId"), "branch", r.lng("branchId"))).stream().map(x -> x.lng("id")).toList();
    }

    /** One reminder for whatever has waited a day. */
    @Transactional
    public void remind() {
        for (Row r : db.list("SELECT x.type, x.id" + JOINED + "\nWHERE c.id IS NULL AND x.created_at BETWEEN :old AND :due ORDER BY x.created_at LIMIT 200",
                map("due", Clock.now().minus(Duration.ofDays(1)), "old", Clock.now().minus(Duration.ofDays(14))))) {
            ask(r.str("type"), r.lng("id"), "receipt:" + r.str("type") + ":" + r.lng("id"));
        }
    }
}
