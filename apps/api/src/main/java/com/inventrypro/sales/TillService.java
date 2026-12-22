package com.inventrypro.sales;

import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.inventrypro.audit.LossPrevention.naira;
import static com.inventrypro.common.SqlRows.map;

/**
 * Tills and cash-ups. A cashier opens a till with the cash in the drawer (the float) and closes it by counting the cash
 * without being shown what the system expects (a blind count). Expected cash = float + cash sales + cash customer
 * payments − cash paid out (supplier payments and expenses paid from a cash account) by that person in that branch while
 * the till was open. A shortage or surplus alerts the owner. Taking cash with no till open opens one automatically, so
 * no cash escapes a count.
 */
@Service
@RequiredArgsConstructor
public class TillService {
    /** A shortage at least this large, or 2% of the expected cash, is critical. */
    static final BigDecimal CRITICAL_SHORTAGE = new BigDecimal("5000");
    /** Removing items worth this much from a cart in one go is flagged. */
    static final BigDecimal LARGE_VOID = new BigDecimal("20000");
    /** This many removals by one person in a day is flagged once. */
    static final int VOIDS_PER_DAY = 5;

    private final TenantDb db;
    private final OrgSettings settings;
    private final AuditService audit;
    private final LossPrevention flags;
    private final NotificationService notifications;

    public record Figures(BigDecimal cashSales, BigDecimal cashReceived, BigDecimal paidOut, BigDecimal cancelledCash, BigDecimal expected) {}

    /** The signed-in person's open till in the branch, with what they have taken so far. Expected cash only for managers. */
    @Transactional(readOnly = true)
    public Row current(long branchId) {
        Principals.requireBranch(branchId);
        Row t = db.one("""
                SELECT t.id, t.branch_id, b.name AS branch_name, t.opened_at, t.opening_float, t.auto_opened FROM till_sessions t
                  JOIN branches b ON b.tenant_id = t.tenant_id AND b.id = t.branch_id
                 WHERE t.tenant_id = :tenantId AND t.user_id = :u AND t.branch_id = :b AND t.status = 'OPEN'""",
                map("u", Principals.userIdOrNull(), "b", branchId)).orElse(null);
        if (t == null) return new Row().with("open", false);
        Figures f = figures(t.lng("id"));
        t.put("open", true);
        t.put("cashSales", f.cashSales());
        if (Principals.can("sales.view_all")) t.put("expectedCash", f.expected());
        return t;
    }

    @Transactional
    public long open(long branchId, BigDecimal openingFloat) {
        settings.requireTradingBranch(branchId);
        Long user = Principals.userIdOrNull();
        if (user == null) throw ApiException.forbidden("NOT_PERMITTED", "Only staff accounts have tills.");
        if (db.count("SELECT COUNT(*) FROM till_sessions WHERE tenant_id = :tenantId AND user_id = :u AND branch_id = :b AND status = 'OPEN'", map("u", user, "b", branchId)) > 0) {
            throw ApiException.rule("TILL_OPEN", "Your till is already open in this branch. Close it before opening a new one.");
        }
        BigDecimal f = Money.of(openingFloat == null ? BigDecimal.ZERO : openingFloat);
        long id = db.insert("till_sessions", map("branch_id", branchId, "user_id", user, "status", "OPEN", "opened_at", Clock.now(), "opening_float", f, "auto_opened", false));
        audit.record("TILL_OPENED", "TILL", id, "Opened a till with a float of " + naira(f), branchId, null);
        return id;
    }

    /** Called before cash is recorded: makes sure it lands in an open till. */
    public void ensureOpen(long branchId) {
        Long user = Principals.userIdOrNull();
        if (user == null) return;
        if (db.count("SELECT COUNT(*) FROM till_sessions WHERE tenant_id = :tenantId AND user_id = :u AND branch_id = :b AND status = 'OPEN'", map("u", user, "b", branchId)) > 0) return;
        long id = db.insert("till_sessions", map("branch_id", branchId, "user_id", user, "status", "OPEN", "opened_at", Clock.now().minusMillis(1),
                "opening_float", BigDecimal.ZERO, "auto_opened", true));
        audit.record("TILL_OPENED", "TILL", id, "Till opened automatically (no float counted) because cash was taken with no till open", branchId, null);
    }

    /** Closes a till with the counted cash. The cashier closes their own; a manager of the branch can close anyone's. */
    @Transactional
    public Row close(long id, BigDecimal counted, String notes) {
        Row t = db.require("Till", """
                SELECT t.id, t.branch_id, t.user_id, t.status, t.opened_at, t.opening_float, u.full_name FROM till_sessions t
                  JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.user_id
                 WHERE t.tenant_id = :tenantId AND t.id = :id FOR UPDATE OF t""", map("id", id));
        Principals.requireBranch(t.lng("branchId"));
        boolean mine = Objects.equals(t.lng("userId"), Principals.userIdOrNull());
        if (!mine && !Principals.can("sales.view_all")) throw ApiException.forbidden("NOT_PERMITTED", "Only a manager can close someone else's till.");
        if (!"OPEN".equals(t.str("status"))) throw ApiException.rule("TILL_CLOSED", "That till is already closed.");
        BigDecimal count = Money.of(counted);
        if (count.signum() < 0) throw ApiException.rule("COUNT_NEGATIVE", "The cash counted cannot be negative.");
        Figures f = figures(id);
        BigDecimal variance = count.subtract(f.expected());
        db.update("""
                UPDATE till_sessions SET status = 'CLOSED', closed_at = :now, closed_by = :me, cash_sales = :s, cash_received = :r, cash_paid_out = :o,
                       cancelled_cash = :c, expected_cash = :e, counted_cash = :n, variance = :v, notes = :notes
                 WHERE tenant_id = :tenantId AND id = :id""",
                map("now", Clock.now(), "me", Principals.userIdOrNull(), "s", f.cashSales(), "r", f.cashReceived(), "o", f.paidOut(), "c", f.cancelledCash(),
                        "e", f.expected(), "n", count, "v", variance, "notes", notes == null || notes.isBlank() ? null : notes.trim(), "id", id));
        long branch = t.lng("branchId");
        String who = t.str("fullName");
        String by = mine ? "" : " (closed by " + Principals.require().name() + ")";
        Map<String, Object> details = map("float", t.dec("openingFloat"), "cashSales", f.cashSales(), "cashReceived", f.cashReceived(),
                "paidOut", f.paidOut(), "cancelledCash", f.cancelledCash(), "expected", f.expected(), "counted", count, "variance", variance);
        audit.record("TILL_CLOSED", "TILL", id, who + "'s till closed: expected " + naira(f.expected()) + ", counted " + naira(count)
                + (variance.signum() == 0 ? ", balanced" : variance.signum() < 0 ? ", short by " + naira(variance.negate()) : ", over by " + naira(variance)) + by, branch, details);
        if (variance.signum() < 0) {
            BigDecimal shortBy = variance.negate();
            boolean critical = shortBy.compareTo(CRITICAL_SHORTAGE) >= 0
                    || (f.expected().signum() > 0 && shortBy.multiply(new BigDecimal("50")).compareTo(f.expected()) >= 0);
            flags.flag("TILL_SHORT", critical ? "CRITICAL" : "WARNING", who + "'s till is short by " + naira(shortBy),
                    "Expected " + naira(f.expected()) + " in cash, counted " + naira(count) + by + ".", "/app/reports?section=tills", branch, "TILL", id, details);
        } else if (variance.signum() > 0) {
            flags.flag("TILL_OVER", "WARNING", who + "'s till has " + naira(variance) + " more than expected",
                    "Expected " + naira(f.expected()) + ", counted " + naira(count) + ". A sale may not have been recorded." + by, "/app/reports?section=tills", branch, "TILL", id, details);
        } else {
            notifications.sendToOthers(NotificationEvent.LOSS_PREVENTION, "SUCCESS", who + "'s till balanced", "Counted " + naira(count) + ", exactly as expected.",
                    "/app/reports?section=tills", branch);
        }
        return new Row().with("id", id).with("expectedCash", f.expected()).with("countedCash", count).with("variance", variance)
                .with("cashSales", f.cashSales()).with("cashReceived", f.cashReceived()).with("paidOut", f.paidOut()).with("openingFloat", t.dec("openingFloat"));
    }

    Figures figures(long tillId) {
        Row t = db.require("Till", "SELECT user_id, branch_id, opened_at, closed_at, opening_float FROM till_sessions WHERE tenant_id = :tenantId AND id = :id", map("id", tillId));
        Instant end = t.instant("closedAt") == null ? Clock.now() : t.instant("closedAt");
        Map<String, Object> p = map("u", t.lng("userId"), "b", t.lng("branchId"), "from", t.instant("openedAt"), "to", end);
        Row in = db.require("Cash", """
                SELECT COALESCE(SUM(CASE WHEN y.kind = 'SALE_TENDER' AND y.status = 'POSTED' THEN y.amount ELSE 0 END), 0) AS sales,
                       COALESCE(SUM(CASE WHEN y.kind <> 'SALE_TENDER' AND y.status = 'POSTED' THEN y.amount ELSE 0 END), 0) AS received,
                       COALESCE(SUM(CASE WHEN y.kind = 'SALE_TENDER' AND y.status = 'REVERSED' THEN y.amount ELSE 0 END), 0) AS cancelled
                  FROM payments y WHERE y.tenant_id = :tenantId AND y.direction = 'IN' AND y.method = 'CASH' AND y.created_by = :u
                   AND y.branch_id = :b AND y.created_at >= :from AND y.created_at <= :to""", p);
        BigDecimal out = db.decimal("""
                SELECT COALESCE(SUM(y.amount), 0) FROM payments y WHERE y.tenant_id = :tenantId AND y.direction = 'OUT' AND y.method = 'CASH' AND y.status = 'POSTED'
                   AND y.created_by = :u AND y.branch_id = :b AND y.created_at >= :from AND y.created_at <= :to""", p)
                .add(db.decimal("""
                SELECT COALESCE(SUM(e.total), 0) FROM expenses e JOIN money_accounts m ON m.tenant_id = e.tenant_id AND m.id = e.money_account_id
                 WHERE e.tenant_id = :tenantId AND m.kind = 'CASH' AND e.status = 'POSTED' AND e.created_by = :u AND e.branch_id = :b
                   AND e.created_at >= :from AND e.created_at <= :to""", p));
        BigDecimal expected = t.dec("openingFloat").add(in.dec("sales")).add(in.dec("received")).subtract(out);
        return new Figures(in.dec("sales"), in.dec("received"), out, in.dec("cancelled"), expected.setScale(2, RoundingMode.HALF_UP));
    }

    @Transactional(readOnly = true)
    public PageResult list(LocalDate from, LocalDate to, Long branchId, Long userId, String status, int page, int size) {
        if (branchId != null) Principals.requireBranch(branchId);
        Long me = Principals.userIdOrNull();
        boolean all = Principals.can("sales.view_all");
        PageResult r = db.page("""
                t.id, t.branch_id, b.name AS branch_name, t.user_id, u.full_name, t.status, t.opened_at, t.opening_float, t.auto_opened, t.closed_at,
                c.full_name AS closed_by_name, t.cash_sales, t.cash_received, t.cash_paid_out, t.cancelled_cash, t.expected_cash, t.counted_cash, t.variance, t.notes""", """
                FROM till_sessions t JOIN branches b ON b.tenant_id = t.tenant_id AND b.id = t.branch_id
                  JOIN users u ON u.tenant_id = t.tenant_id AND u.id = t.user_id
                  LEFT JOIN users c ON c.tenant_id = t.tenant_id AND c.id = t.closed_by
                 WHERE t.tenant_id = :tenantId AND (t.status = 'OPEN' OR (t.opened_at < (CAST(:to AS date) + 1) AND COALESCE(t.closed_at, t.opened_at) >= :from))
                   AND (CAST(:b AS bigint) IS NULL OR t.branch_id = :b) AND (CAST(:u AS bigint) IS NULL OR t.user_id = :u) AND (CAST(:status AS text) IS NULL OR t.status = :status)
                   AND (:all OR t.user_id = :me)""" + BranchScope.clause("t.branch_id"),
                "t.status = 'OPEN' DESC, t.opened_at DESC",
                BranchScope.params(map("from", from, "to", to, "b", branchId, "u", userId, "status", status, "all", all, "me", me)), page, size);
        // Open tills show their running figures to managers; the cashier never sees what is expected before counting.
        for (Row x : r.items()) {
            if ("OPEN".equals(x.str("status")) && all) {
                Figures f = figures(x.lng("id"));
                x.put("cashSales", f.cashSales());
                x.put("cashReceived", f.cashReceived());
                x.put("cashPaidOut", f.paidOut());
                x.put("expectedCash", f.expected());
            }
            if (!all) List.of("expectedCash", "variance").forEach(k -> { if ("OPEN".equals(x.str("status"))) x.remove(k); });
        }
        return r;
    }

    // ------------------------------------------------------------------ cart removals and reprints

    public record VoidLine(Long productId, @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 180) String name,
                           @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.DecimalMin("0") BigDecimal quantity,
                           @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.DecimalMin("0") BigDecimal unitPrice) {}

    /** Items taken off a cart before payment. Logged every time; large or frequent removals alert the owner. */
    @Transactional
    public void voided(long warehouseId, boolean cleared, List<VoidLine> lines) {
        Row w = settings.shop(warehouseId);
        long branch = w.lng("branchId");
        BigDecimal value = lines.stream().map(l -> Money.times(Money.of(l.unitPrice()), Money.qty(l.quantity()))).reduce(Money.ZERO, BigDecimal::add);
        String items = String.join(", ", lines.stream().limit(5).map(l -> Money.qty(l.quantity()).stripTrailingZeros().toPlainString() + " × " + l.name()).toList())
                + (lines.size() > 5 ? " and " + (lines.size() - 5) + " more" : "");
        String who = Principals.require().name();
        audit.record(cleared ? "CART_CLEARED" : "CART_ITEM_REMOVED", "SALE", null,
                (cleared ? "Cleared a cart worth " : "Removed from the cart before payment, worth ") + naira(value) + ": " + items, branch,
                map("value", value, "cleared", cleared, "lines", lines));
        if (value.compareTo(LARGE_VOID) >= 0) {
            flags.flag("LARGE_VOID", "WARNING", who + (cleared ? " cleared a cart worth " : " removed items worth ") + naira(value) + " before payment",
                    items + " at " + w.str("branchName") + ".", "/app/activity?userId=" + Principals.userIdOrNull(), branch, "SALE", null, map("value", value));
        }
        long today = db.count("""
                SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :tenantId AND user_id = :u AND action IN ('CART_CLEARED', 'CART_ITEM_REMOVED') AND created_at >= :since""",
                map("u", Principals.userIdOrNull(), "since", settings.today().atStartOfDay()));
        if (today == VOIDS_PER_DAY) {
            flags.flagOnce("voids:" + Principals.userIdOrNull() + ":" + settings.today(), "MANY_VOIDS", "WARNING", who + " has removed items from carts " + today + " times today",
                    "Frequent removals before payment can hide sales taken in cash. Check their activity.", "/app/activity?userId=" + Principals.userIdOrNull(),
                    branch, "SALE", null, map("count", today));
        }
    }

    /** A receipt or invoice printed again after the sale. A receipt reprinted more than once alerts the owner. */
    @Transactional
    public void printed(long saleId, String kind) {
        Row s = db.require("Sale", "SELECT id, invoice_no, branch_id, total, created_at, created_by, status FROM sales WHERE tenant_id = :tenantId AND id = :id", map("id", saleId));
        Principals.requireBranch(s.lng("branchId"));
        String what = "INVOICE".equals(kind) ? "invoice" : "receipt";
        // The first print right after checkout is not a reprint.
        if (Objects.equals(s.lng("createdBy"), Principals.userIdOrNull()) && s.instant("createdAt").isAfter(Clock.now().minusSeconds(120))) return;
        long before = db.count("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :tenantId AND action = 'RECEIPT_REPRINTED' AND entity_type = 'SALE' AND entity_id = :id",
                map("id", String.valueOf(saleId)));
        audit.record("RECEIPT_REPRINTED", "SALE", saleId, "Printed the " + what + " for " + s.str("invoiceNo") + " (" + naira(s.dec("total")) + ") again"
                + ("CANCELLED".equals(s.str("status")) ? " after it was cancelled" : ""), s.lng("branchId"), map("kind", kind, "times", before + 1));
        if ("CANCELLED".equals(s.str("status")) || before >= 1) {
            flags.flag("REPRINT", "WARNING", Principals.require().name() + " reprinted the " + what + " for " + s.str("invoiceNo")
                            + ("CANCELLED".equals(s.str("status")) ? " (a cancelled sale)" : " " + (before + 1) + " times"),
                    "A reprinted receipt can be handed to another customer while their cash is kept.", "/app/sales/" + saleId, s.lng("branchId"), "SALE", saleId, null);
        }
    }
}
