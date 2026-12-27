package com.inventrypro.inventory;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.audit.LossPrevention;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.inventrypro.audit.LossPrevention.naira;
import static com.inventrypro.common.SqlRows.map;

/**
 * Moving stock from the owner's warehouse to the shops.
 * <ul>
 *   <li>A shop asks for stock (REQUESTED). Shop staff never see the warehouse's stock.</li>
 *   <li>The owner sends goods to one or more shops at once, one transfer per shop (IN_TRANSIT): the stock leaves the
 *       warehouse and is held as goods in transit.</li>
 *   <li>The shop's manager confirms what arrived (RECEIVED): it enters the shop's stock. Anything missing is written off
 *       as stock loss and the owner is alerted.</li>
 * </ul>
 * This is separate from re-ordering from suppliers.
 */
@Service
@RequiredArgsConstructor
public class TransferService {
    /** Goods missing on arrival worth at least this much are a critical alert. */
    static final BigDecimal CRITICAL_SHORTAGE = new BigDecimal("20000");

    private final TenantDb db;
    private final OrgSettings settings;
    private final StockLedger ledger;
    private final PostingService posting;
    private final Numbers numbers;
    private final NotificationService notifications;
    private final AuditService audit;
    private final LossPrevention flags;

    public record Line(@NotNull Long productId, @NotNull @DecimalMin("0") BigDecimal quantity) {}

    /** What one shop gets. */
    public record ShopLines(@NotNull Long shopId, @NotEmpty @Size(max = 300) @Valid List<Line> lines) {}

    public record Dispatch(@NotNull Long fromWarehouseId, LocalDate date, @Size(max = 500) String notes, @NotEmpty @Size(max = 50) @Valid List<ShopLines> shops) {}

    public record Request(@NotNull Long shopId, @Size(max = 500) String notes, @NotEmpty @Size(max = 300) @Valid List<Line> lines) {}

    public record SendRequested(@NotNull Long fromWarehouseId, LocalDate date, @Size(max = 500) String notes, @NotEmpty @Size(max = 300) @Valid List<Line> lines) {}

    public record ReceivedLine(@NotNull Long lineId, @NotNull @DecimalMin("0") BigDecimal receivedQuantity) {}

    public record Receipt(@NotEmpty @Size(max = 300) @Valid List<ReceivedLine> lines, @Size(max = 500) String notes) {}

    public record Levels(@DecimalMin("0") BigDecimal level, @DecimalMin("0") BigDecimal quantity) {}

    public record Dispatched(List<DocRef> transfers) {}

    // ------------------------------------------------------------------ owner: the warehouse

    private static void requireOwner() {
        if (!Locations.seesWarehouses() || !Principals.can("warehouse.manage")) {
            throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner works with the warehouse.");
        }
    }

    private Row warehouse(long id) {
        requireOwner();
        Row w = settings.tradingWarehouse(id);
        if (!Locations.WAREHOUSE.equals(w.str("kind"))) throw ApiException.rule("NOT_A_WAREHOUSE", w.str("name") + " is a shop, not a warehouse.");
        return w;
    }

    /** Every product the business keeps in stock, whether or not this warehouse has held it yet, with its reorder level, what the shops hold, what is on the way out and on order. */
    @Transactional(readOnly = true)
    public Map<String, Object> stock(long warehouseId, String q) {
        Row w = warehouse(warehouseId);
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        List<Row> rows = db.list("""
                SELECT p.id AS product_id, p.sku, p.name, u.code AS unit_code, COALESCE(b.quantity, 0) AS quantity, COALESCE(b.total_value, 0) AS value,
                       COALESCE(p.warehouse_reorder_level, 0) AS reorder_level, COALESCE(p.warehouse_reorder_quantity, 0) AS reorder_quantity,
                       p.reorder_level AS shop_reorder_level, p.purchase_price, b.id IS NOT NULL AS held_before,
                       (SELECT COALESCE(SUM(sb.quantity), 0) FROM stock_balances sb JOIN warehouses sw ON sw.tenant_id = sb.tenant_id AND sw.id = sb.warehouse_id
                         WHERE sb.tenant_id = p.tenant_id AND sb.product_id = p.id AND sw.kind = 'SHOP') AS in_shops,
                       (SELECT COALESCE(SUM(l.quantity), 0) FROM stock_transfer_lines l JOIN stock_transfers t ON t.tenant_id = l.tenant_id AND t.id = l.transfer_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND t.from_warehouse_id = :w AND t.status = 'IN_TRANSIT') AS in_transit,
                       (SELECT COALESCE(SUM(l.base_quantity - l.received_quantity), 0) FROM purchase_order_lines l JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.order_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND o.warehouse_id = :w AND o.status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED')) AS on_order,
                       (SELECT MAX(m.movement_date) FROM stock_movements m WHERE m.tenant_id = p.tenant_id AND m.product_id = p.id AND m.warehouse_id = :w AND m.quantity > 0) AS last_received_on
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN stock_balances b ON b.tenant_id = p.tenant_id AND b.product_id = p.id AND b.warehouse_id = :w
                 WHERE p.tenant_id = :tenantId AND p.deleted_at IS NULL AND p.is_stocked AND p.status = 'ACTIVE'
                   AND (CAST(:like AS text) IS NULL OR p.name ILIKE :like OR p.sku ILIKE :like OR p.barcode = :q)
                 ORDER BY p.name LIMIT 5000""", map("w", warehouseId, "like", like, "q", q == null ? null : q.trim()));
        int low = 0, out = 0, held = 0;
        BigDecimal units = Money.ZERO, value = Money.ZERO;
        for (Row r : rows) {
            BigDecimal qty = r.dec("quantity"), level = r.dec("reorderLevel");
            // Never held here and no level set: listed so it can be found and ordered, but nothing has run out.
            boolean waiting = !r.bool("heldBefore") && level.signum() == 0;
            r.remove("heldBefore");
            String status = waiting ? "NONE" : qty.signum() <= 0 ? "OUT" : level.signum() > 0 && qty.compareTo(level) <= 0 ? "LOW" : "OK";
            r.put("status", status);
            if (qty.signum() > 0) held++;
            if ("OUT".equals(status)) out++;
            if ("LOW".equals(status)) low++;
            units = units.add(qty.max(BigDecimal.ZERO));
            value = value.add(r.dec("value"));
        }
        return map("warehouse", w, "items", rows, "summary", map("products", rows.size(), "held", held, "units", units, "value", value, "low", low, "out", out));
    }

    /**
     * Shops at or below their reorder level for products this warehouse holds: one row per shop and product, with a
     * suggested quantity. The screen lets the owner pick shops and quantities.
     */
    @Transactional(readOnly = true)
    public List<Row> refill(long warehouseId, boolean all) {
        warehouse(warehouseId);
        List<Row> rows = db.list("""
                SELECT w.id AS shop_id, w.name AS shop_name, w.branch_id, br.name AS branch_name, p.id AS product_id, p.sku, p.name, u.code AS unit_code,
                       u.allows_fraction, p.reorder_level, p.reorder_quantity, COALESCE(sb.quantity, 0) AS shop_quantity, wb.quantity AS warehouse_quantity,
                       (SELECT COALESCE(SUM(l.quantity), 0) FROM stock_transfer_lines l JOIN stock_transfers t ON t.tenant_id = l.tenant_id AND t.id = l.transfer_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND t.to_warehouse_id = w.id AND t.status = 'IN_TRANSIT') AS incoming,
                       (SELECT COALESCE(SUM(l.quantity), 0) FROM stock_transfer_lines l JOIN stock_transfers t ON t.tenant_id = l.tenant_id AND t.id = l.transfer_id
                         WHERE l.tenant_id = p.tenant_id AND l.product_id = p.id AND t.to_warehouse_id = w.id AND t.status = 'REQUESTED') AS requested
                  FROM warehouses w JOIN branches br ON br.tenant_id = w.tenant_id AND br.id = w.branch_id
                  JOIN stock_balances wb ON wb.tenant_id = w.tenant_id AND wb.warehouse_id = :w AND wb.quantity > 0
                  JOIN products p ON p.tenant_id = wb.tenant_id AND p.id = wb.product_id
                  JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  LEFT JOIN stock_balances sb ON sb.tenant_id = w.tenant_id AND sb.warehouse_id = w.id AND sb.product_id = p.id
                 WHERE w.tenant_id = :tenantId AND w.kind = 'SHOP' AND w.status = 'ACTIVE' AND br.status = 'ACTIVE'
                   AND p.deleted_at IS NULL AND p.status = 'ACTIVE' AND p.is_stocked AND NOT p.track_serial AND NOT p.track_batch
                   AND (:all OR (p.reorder_level > 0 AND COALESCE(sb.quantity, 0) <= p.reorder_level))
                 ORDER BY p.name, br.is_head_office DESC, w.name LIMIT 3000""", map("w", warehouseId, "all", all));
        for (Row r : rows) {
            BigDecimal level = r.dec("reorderLevel"), qty = r.dec("shopQuantity");
            BigDecimal target = r.dec("reorderQuantity").signum() > 0 ? r.dec("reorderQuantity") : level.multiply(BigDecimal.TWO).subtract(qty).max(level);
            BigDecimal suggested = level.signum() > 0 && qty.compareTo(level) <= 0 ? target.subtract(r.dec("incoming")).max(BigDecimal.ZERO) : BigDecimal.ZERO;
            r.put("suggestedQuantity", suggested.setScale(0, java.math.RoundingMode.CEILING));
        }
        return rows;
    }

    @Transactional
    public void setLevels(long productId, Levels l) {
        requireOwner();
        Row p = db.require("Product", "SELECT name, warehouse_reorder_level, warehouse_reorder_quantity FROM products WHERE tenant_id = :tenantId AND id = :id AND deleted_at IS NULL",
                map("id", productId));
        db.update("UPDATE products SET warehouse_reorder_level = :l, warehouse_reorder_quantity = :q, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("l", l.level(), "q", l.quantity(), "now", Clock.now(), "id", productId));
        audit.record("WAREHOUSE_LEVEL_SET", "PRODUCT", productId, "Set the warehouse reorder level of " + p.str("name") + " to "
                + (l.level() == null ? "none" : l.level().stripTrailingZeros().toPlainString()), null,
                map("before", map("level", p.get("warehouseReorderLevel"), "quantity", p.get("warehouseReorderQuantity")), "after", map("level", l.level(), "quantity", l.quantity())));
    }

    /** Sends goods from a warehouse to one or more shops: one transfer per shop. */
    @Transactional
    public Dispatched dispatch(Dispatch r) {
        Row from = warehouse(r.fromWarehouseId());
        LocalDate date = settings.postingDate(r.date());
        Map<Long, Row> shops = new LinkedHashMap<>();
        Map<Long, Map<Long, BigDecimal>> plan = new LinkedHashMap<>();
        for (ShopLines s : r.shops()) {
            Row shop = settings.shop(s.shopId());
            shops.put(s.shopId(), shop);
            Map<Long, BigDecimal> lines = plan.computeIfAbsent(s.shopId(), k -> new LinkedHashMap<>());
            s.lines().forEach(l -> lines.merge(l.productId(), Money.qty(l.quantity()), BigDecimal::add));
            lines.values().removeIf(q -> q.signum() <= 0);
        }
        plan.values().removeIf(Map::isEmpty);
        if (plan.isEmpty()) throw ApiException.rule("NOTHING_TO_SEND", "Enter a quantity for at least one shop.");
        Map<Long, Row> products = products(plan.values().stream().flatMap(m -> m.keySet().stream()).distinct().toList());
        // Stock rows first, then document numbers.
        ledger.lock(products.keySet().stream().map(p -> new StockLedger.Key(p, r.fromWarehouseId())).toList());
        List<DocRef> out = new ArrayList<>();
        for (var e : plan.entrySet()) {
            Row shop = shops.get(e.getKey());
            String no = numbers.next(DocType.TRANSFER);
            long id = db.insertDoc("stock_transfers", map("transfer_no", no, "from_warehouse_id", r.fromWarehouseId(), "to_warehouse_id", e.getKey(),
                    "from_branch_id", from.lng("branchId"), "to_branch_id", shop.lng("branchId"), "status", "IN_TRANSIT", "dispatched_on", date,
                    "dispatched_by", Principals.userIdOrNull(), "dispatched_at", Clock.now(), "notes", r.notes()));
            int n = 1;
            for (var l : e.getValue().entrySet()) {
                Row p = products.get(l.getKey());
                db.insert("stock_transfer_lines", map("transfer_id", id, "line_no", n++, "product_id", l.getKey(), "unit_id", p.lng("baseUnitId"),
                        "quantity", l.getValue(), "base_quantity", l.getValue(), "value", 0));
            }
            send(id, no, from, shop, date);
            out.add(new DocRef(id, no));
        }
        return new Dispatched(out);
    }

    /** A shop asks the warehouse for stock. The owner decides what to send. */
    @Transactional
    public DocRef request(Request r) {
        Row shop = settings.shop(r.shopId());
        Row from = db.one("""
                SELECT w.id, w.name, w.branch_id FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE w.tenant_id = :tenantId AND w.kind = 'WAREHOUSE' AND w.status = 'ACTIVE' AND b.status = 'ACTIVE' ORDER BY w.id LIMIT 1""", map())
                .orElseThrow(() -> ApiException.rule("NO_WAREHOUSE", "This business has no warehouse to ask. Re-order from a supplier instead."));
        Map<Long, BigDecimal> lines = new LinkedHashMap<>();
        r.lines().forEach(l -> lines.merge(l.productId(), Money.qty(l.quantity()), BigDecimal::add));
        lines.values().removeIf(q -> q.signum() <= 0);
        if (lines.isEmpty()) throw ApiException.rule("NOTHING_TO_SEND", "Enter how many you need of at least one product.");
        Map<Long, Row> products = products(List.copyOf(lines.keySet()));
        String no = numbers.next(DocType.TRANSFER);
        long id = db.insertDoc("stock_transfers", map("transfer_no", no, "from_warehouse_id", from.lng("id"), "to_warehouse_id", r.shopId(),
                "from_branch_id", from.lng("branchId"), "to_branch_id", shop.lng("branchId"), "status", "REQUESTED", "requested_by", Principals.userIdOrNull(),
                "requested_at", Clock.now(), "notes", r.notes()));
        int n = 1;
        for (var l : lines.entrySet()) {
            db.insert("stock_transfer_lines", map("transfer_id", id, "line_no", n++, "product_id", l.getKey(), "unit_id", products.get(l.getKey()).lng("baseUnitId"),
                    "quantity", l.getValue(), "base_quantity", l.getValue(), "requested_quantity", l.getValue(), "value", 0));
        }
        String items = summary(lines, products);
        audit.record("TRANSFER_REQUESTED", "TRANSFER", id, shop.str("name") + " asked the warehouse for " + items + " (" + no + ")", shop.lng("branchId"), null);
        notifications.send(NotificationEvent.TRANSFER_REQUESTED, "WARNING", shop.str("name") + " asks the warehouse for stock",
                Principals.require().name() + " asked for " + items + ".", "/app/warehouse?tab=transfers&id=" + id, null, null);
        return new DocRef(id, no);
    }

    /** The owner sends what a shop asked for, changing quantities if needed. */
    @Transactional
    public DocRef sendRequested(long id, SendRequested r) {
        Row from = warehouse(r.fromWarehouseId());
        Row t = lockTransfer(id);
        if (!"REQUESTED".equals(t.str("status"))) throw ApiException.conflict("NOT_REQUESTED", t.str("transferNo") + " has already been sent or withdrawn.");
        Row shop = settings.shop(t.lng("toWarehouseId"));
        LocalDate date = settings.postingDate(r.date());
        Map<Long, BigDecimal> lines = new LinkedHashMap<>();
        r.lines().forEach(l -> lines.merge(l.productId(), Money.qty(l.quantity()), BigDecimal::add));
        lines.values().removeIf(q -> q.signum() <= 0);
        if (lines.isEmpty()) throw ApiException.rule("NOTHING_TO_SEND", "Enter a quantity to send, or withdraw the request.");
        Map<Long, Row> products = products(List.copyOf(lines.keySet()));
        ledger.lock(products.keySet().stream().map(p -> new StockLedger.Key(p, r.fromWarehouseId())).toList());
        Map<Long, BigDecimal> asked = db.list("SELECT product_id, requested_quantity FROM stock_transfer_lines WHERE tenant_id = :tenantId AND transfer_id = :id", map("id", id))
                .stream().collect(Collectors.toMap(x -> x.lng("productId"), x -> x.dec("requestedQuantity") == null ? BigDecimal.ZERO : x.dec("requestedQuantity"), BigDecimal::add));
        db.update("DELETE FROM stock_transfer_lines WHERE tenant_id = :tenantId AND transfer_id = :id", map("id", id));
        int n = 1;
        for (var l : lines.entrySet()) {
            db.insert("stock_transfer_lines", map("transfer_id", id, "line_no", n++, "product_id", l.getKey(), "unit_id", products.get(l.getKey()).lng("baseUnitId"),
                    "quantity", l.getValue(), "base_quantity", l.getValue(), "requested_quantity", asked.get(l.getKey()), "value", 0));
        }
        db.update("""
                UPDATE stock_transfers SET status = 'IN_TRANSIT', from_warehouse_id = :w, from_branch_id = :b, dispatched_on = :d, dispatched_by = :me,
                       dispatched_at = :now, notes = COALESCE(:notes, notes), updated_at = :now WHERE tenant_id = :tenantId AND id = :id""",
                map("w", r.fromWarehouseId(), "b", from.lng("branchId"), "d", date, "me", Principals.userIdOrNull(), "now", Clock.now(), "notes", r.notes(), "id", id));
        send(id, t.str("transferNo"), from, shop, date);
        return new DocRef(id, t.str("transferNo"));
    }

    /** Takes the goods out of the warehouse into goods in transit, and tells the shop they are coming. */
    private void send(long id, String no, Row from, Row shop, LocalDate date) {
        List<Row> lines = db.list("""
                SELECT l.id, l.product_id, l.quantity, p.name FROM stock_transfer_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                 WHERE l.tenant_id = :tenantId AND l.transfer_id = :id ORDER BY l.line_no""", map("id", id));
        BigDecimal total = Money.ZERO;
        Map<Long, BigDecimal> qty = new LinkedHashMap<>();
        Map<Long, Row> names = new LinkedHashMap<>();
        for (Row l : lines) {
            BigDecimal value = ledger.issue("TRANSFER_OUT", l.lng("productId"), from.lng("id"), l.dec("quantity"), date,
                    new StockLedger.Source("TRANSFER", id, l.lng("id"), no), null, null, "To " + shop.str("name"));
            db.update("UPDATE stock_transfer_lines SET value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", value, "id", l.lng("id")));
            total = total.add(value);
            qty.put(l.lng("productId"), l.dec("quantity"));
            names.put(l.lng("productId"), l);
        }
        db.update("UPDATE stock_transfers SET total_value = :v WHERE tenant_id = :tenantId AND id = :id", map("v", total, "id", id));
        Journal j = Journal.of(date, "TRANSFER", id, "DISPATCHED", no, "Stock sent from " + from.str("name") + " to " + shop.str("name") + " (" + no + ")")
                .dr(SystemAccount.INVENTORY_IN_TRANSIT, from.lng("branchId"), total, "Goods in transit to " + shop.str("name"))
                .cr(SystemAccount.INVENTORY, from.lng("branchId"), total, "Stock sent to " + shop.str("name"));
        if (!j.isEmpty()) posting.post(j);
        String items = summary(qty, names);
        audit.record("TRANSFER_DISPATCHED", "TRANSFER", id, "Sent " + items + " from " + from.str("name") + " to " + shop.str("name") + " (" + no + ")",
                shop.lng("branchId"), map("value", total));
        notifications.sendToOthers(NotificationEvent.TRANSFER_DISPATCHED, "INFO", "Stock on its way to " + shop.str("name"),
                items + " from the warehouse (" + no + "). Check it when it arrives and confirm receipt.", "/app/stock?tab=transfers&id=" + id, shop.lng("branchId"));
    }

    // ------------------------------------------------------------------ shop: confirming receipt

    /** The shop confirms what arrived. Anything missing is written off as stock loss and the owner is alerted. */
    @Transactional
    public DocRef receive(long id, Receipt r) {
        Row t = lockTransfer(id);
        if (!"IN_TRANSIT".equals(t.str("status"))) {
            throw ApiException.conflict("NOT_IN_TRANSIT", "REQUESTED".equals(t.str("status")) ? t.str("transferNo") + " has not been sent yet."
                    : t.str("transferNo") + " has already been " + t.str("status").toLowerCase().replace('_', ' ') + ".");
        }
        Row shop = settings.shop(t.lng("toWarehouseId"));
        LocalDate date = settings.postingDate(null);
        List<Row> lines = db.list("""
                SELECT l.id, l.product_id, l.quantity, l.value, p.name, u.code AS unit_code FROM stock_transfer_lines l
                  JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE l.tenant_id = :tenantId AND l.transfer_id = :id ORDER BY l.line_no""", map("id", id));
        Map<Long, BigDecimal> got = r.lines().stream().collect(Collectors.toMap(ReceivedLine::lineId, x -> Money.qty(x.receivedQuantity()), (a, b) -> b));
        for (Row l : lines) {
            BigDecimal q = got.get(l.lng("id"));
            if (q == null) throw ApiException.rule("RECEIPT_INCOMPLETE", "Enter how many " + l.str("name") + " arrived (0 if none).");
            if (q.compareTo(l.dec("quantity")) > 0) {
                throw ApiException.rule("MORE_THAN_SENT", "Only " + plain(l.dec("quantity")) + " " + l.str("unitCode") + " of " + l.str("name") + " were sent.");
            }
        }
        ledger.lock(lines.stream().map(l -> new StockLedger.Key(l.lng("productId"), shop.lng("id"))).toList());
        BigDecimal sent = Money.ZERO, received = Money.ZERO;
        List<String> missing = new ArrayList<>();
        for (Row l : lines) {
            BigDecimal q = got.get(l.lng("id"));
            BigDecimal value = q.signum() == 0 ? Money.ZERO : Money.share(l.dec("value"), q, l.dec("quantity"));
            if (q.signum() > 0) {
                ledger.receive("TRANSFER_IN", l.lng("productId"), shop.lng("id"), q, value, date, new StockLedger.Source("TRANSFER", id, l.lng("id"), t.str("transferNo")),
                        null, null, "From " + t.str("fromName"));
            }
            db.update("UPDATE stock_transfer_lines SET received_quantity = :q, received_value = :v WHERE tenant_id = :tenantId AND id = :id",
                    map("q", q, "v", value, "id", l.lng("id")));
            sent = sent.add(l.dec("value"));
            received = received.add(value);
            if (q.compareTo(l.dec("quantity")) < 0) missing.add(plain(l.dec("quantity").subtract(q)) + " " + l.str("unitCode") + " " + l.str("name"));
        }
        BigDecimal shortage = sent.subtract(received);
        Journal j = Journal.of(date, "TRANSFER", id, "RECEIVED", t.str("transferNo"), "Stock received at " + shop.str("name") + " (" + t.str("transferNo") + ")")
                .dr(SystemAccount.INVENTORY, shop.lng("branchId"), received, "Stock received from " + t.str("fromName"))
                .dr(SystemAccount.STOCK_LOSS, shop.lng("branchId"), shortage, "Goods missing on arrival")
                .cr(SystemAccount.INVENTORY_IN_TRANSIT, t.lng("fromBranchId"), sent, "Goods in transit received");
        if (!j.isEmpty()) posting.post(j);
        String notes = r.notes() == null || r.notes().isBlank() ? null : r.notes().trim();
        db.update("""
                UPDATE stock_transfers SET status = 'RECEIVED', received_on = :d, received_at = :now, received_by = :me, received_value = :rv, shortage_value = :sv,
                       receipt_notes = :notes, updated_at = :now WHERE tenant_id = :tenantId AND id = :id""",
                map("d", date, "now", Clock.now(), "me", Principals.userIdOrNull(), "rv", received, "sv", shortage, "notes", notes, "id", id));
        String who = Principals.require().name();
        audit.record("TRANSFER_RECEIVED", "TRANSFER", id, who + " confirmed " + t.str("transferNo") + " at " + shop.str("name")
                + (missing.isEmpty() ? ": everything arrived" : ": missing " + String.join(", ", missing)), shop.lng("branchId"),
                map("sentValue", sent, "receivedValue", received, "shortageValue", shortage, "missing", missing, "notes", notes));
        if (missing.isEmpty()) {
            notifications.sendToOthers(NotificationEvent.TRANSFER_RECEIVED, "SUCCESS", shop.str("name") + " received " + t.str("transferNo"),
                    who + " confirmed that everything arrived.", "/app/warehouse?tab=transfers&id=" + id, shop.lng("branchId"));
        } else {
            flags.flag("TRANSFER_SHORT", shortage.compareTo(CRITICAL_SHORTAGE) >= 0 ? "CRITICAL" : "WARNING",
                    t.str("transferNo") + " arrived at " + shop.str("name") + " with goods missing",
                    "Missing: " + String.join(", ", missing) + " (" + naira(shortage) + " at cost). Confirmed by " + who + (notes == null ? "." : ": “" + notes + "”"),
                    "/app/warehouse?tab=transfers&id=" + id, shop.lng("branchId"), "TRANSFER", id, map("shortageValue", shortage, "missing", missing));
        }
        return new DocRef(id, t.str("transferNo"));
    }

    /**
     * Withdraws a request (the owner, or whoever asked), or calls back goods still in transit (the owner): they return to
     * the warehouse at the cost they left at.
     */
    @Transactional
    public DocRef cancel(long id, String reason) {
        Row t = lockTransfer(id);
        boolean owner = Locations.seesWarehouses() && Principals.can("warehouse.manage");
        String status = t.str("status");
        if ("REQUESTED".equals(status)) {
            if (!owner && !Objects.equals(t.lng("requestedBy"), Principals.userIdOrNull())) {
                throw ApiException.forbidden("NOT_PERMITTED", "Only the owner or the person who asked can withdraw this request.");
            }
        } else if ("IN_TRANSIT".equals(status)) {
            if (!owner) throw ApiException.forbidden("WAREHOUSE_OWNER_ONLY", "Only the business owner can call back goods in transit.");
            Row from = settings.tradingWarehouse(t.lng("fromWarehouseId"));
            LocalDate date = settings.postingDate(null);
            List<Row> lines = db.list("SELECT id, product_id, quantity, value FROM stock_transfer_lines WHERE tenant_id = :tenantId AND transfer_id = :id ORDER BY line_no", map("id", id));
            ledger.lock(lines.stream().map(l -> new StockLedger.Key(l.lng("productId"), from.lng("id"))).toList());
            BigDecimal total = Money.ZERO;
            for (Row l : lines) {
                ledger.receive("TRANSFER_IN", l.lng("productId"), from.lng("id"), l.dec("quantity"), l.dec("value"), date,
                        new StockLedger.Source("TRANSFER", id, l.lng("id"), t.str("transferNo")), null, null, "Returned: " + t.str("transferNo") + " called back");
                total = total.add(l.dec("value"));
            }
            Journal j = Journal.of(date, "TRANSFER", id, "RETURNED", t.str("transferNo"), "Transfer " + t.str("transferNo") + " called back")
                    .dr(SystemAccount.INVENTORY, from.lng("branchId"), total, "Stock returned to " + from.str("name"))
                    .cr(SystemAccount.INVENTORY_IN_TRANSIT, t.lng("fromBranchId"), total, "Goods in transit called back");
            if (!j.isEmpty()) posting.post(j);
        } else {
            throw ApiException.conflict("TRANSFER_CLOSED", t.str("transferNo") + " is already " + status.toLowerCase() + ".");
        }
        db.update("UPDATE stock_transfers SET status = 'CANCELLED', cancelled_by = :me, cancelled_at = :now, receipt_notes = :r, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("me", Principals.userIdOrNull(), "now", Clock.now(), "r", reason, "id", id));
        audit.record("TRANSFER_CANCELLED", "TRANSFER", id, ("REQUESTED".equals(status) ? "Withdrew request " : "Called back ") + t.str("transferNo") + " to " + t.str("toName")
                + (reason == null || reason.isBlank() ? "" : ": " + reason), t.lng("toBranchId"), null);
        return new DocRef(id, t.str("transferNo"));
    }

    // ------------------------------------------------------------------ reading

    /** The owner sees every transfer; others see the transfers to the shops of their branches. */
    @Transactional(readOnly = true)
    public PageResult list(String status, Long shopId, int page, int size) {
        boolean owner = Locations.seesWarehouses();
        PageResult r = db.page("""
                t.id, t.transfer_no, t.status, t.from_warehouse_id, fw.name AS from_name, t.to_warehouse_id, tw.name AS to_name, t.to_branch_id, tb.name AS to_branch_name,
                t.requested_at, rq.full_name AS requested_by_name, t.dispatched_on, t.dispatched_at, ds.full_name AS dispatched_by_name, t.received_on, t.received_at,
                rc.full_name AS received_by_name, t.total_value, t.received_value, t.shortage_value, t.notes, t.receipt_notes,
                (SELECT COUNT(*) FROM stock_transfer_lines l WHERE l.tenant_id = t.tenant_id AND l.transfer_id = t.id) AS line_count,
                (SELECT COALESCE(SUM(l.quantity), 0) FROM stock_transfer_lines l WHERE l.tenant_id = t.tenant_id AND l.transfer_id = t.id) AS units""", """
                FROM stock_transfers t JOIN warehouses fw ON fw.tenant_id = t.tenant_id AND fw.id = t.from_warehouse_id
                  JOIN warehouses tw ON tw.tenant_id = t.tenant_id AND tw.id = t.to_warehouse_id
                  JOIN branches tb ON tb.tenant_id = t.tenant_id AND tb.id = t.to_branch_id
                  LEFT JOIN users rq ON rq.tenant_id = t.tenant_id AND rq.id = t.requested_by
                  LEFT JOIN users ds ON ds.tenant_id = t.tenant_id AND ds.id = t.dispatched_by
                  LEFT JOIN users rc ON rc.tenant_id = t.tenant_id AND rc.id = t.received_by
                 WHERE t.tenant_id = :tenantId AND (CAST(:status AS text) IS NULL OR t.status = :status) AND (CAST(:shop AS bigint) IS NULL OR t.to_warehouse_id = :shop)"""
                        + (owner ? "" : " AND tw.kind = 'SHOP'") + BranchScope.clause("t.to_branch_id"),
                "CASE t.status WHEN 'REQUESTED' THEN 1 WHEN 'IN_TRANSIT' THEN 2 WHEN 'RECEIVED' THEN 3 WHEN 'CANCELLED' THEN 4 ELSE 5 END, t.id DESC",
                BranchScope.params(map("status", status == null || status.isBlank() ? null : status, "shop", shopId)), page, size);
        if (!Principals.can("products.view_cost")) r.items().forEach(TransferService::hideValues);
        return r;
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        Row t = db.require("Transfer", """
                SELECT t.*, fw.name AS from_name, tw.name AS to_name, tw.kind AS to_kind, tb.name AS to_branch_name, rq.full_name AS requested_by_name,
                       ds.full_name AS dispatched_by_name, rc.full_name AS received_by_name
                  FROM stock_transfers t JOIN warehouses fw ON fw.tenant_id = t.tenant_id AND fw.id = t.from_warehouse_id
                  JOIN warehouses tw ON tw.tenant_id = t.tenant_id AND tw.id = t.to_warehouse_id
                  JOIN branches tb ON tb.tenant_id = t.tenant_id AND tb.id = t.to_branch_id
                  LEFT JOIN users rq ON rq.tenant_id = t.tenant_id AND rq.id = t.requested_by
                  LEFT JOIN users ds ON ds.tenant_id = t.tenant_id AND ds.id = t.dispatched_by
                  LEFT JOIN users rc ON rc.tenant_id = t.tenant_id AND rc.id = t.received_by
                 WHERE t.tenant_id = :tenantId AND t.id = :id""", map("id", id));
        if (!Locations.seesWarehouses() && !Locations.SHOP.equals(t.str("toKind"))) throw ApiException.notFound("Transfer");
        Principals.requireBranch(t.lng("toBranchId"));
        t.put("lines", db.list("""
                SELECT l.id, l.line_no, l.product_id, p.name, p.sku, p.barcode, u.code AS unit_code, u.allows_fraction, l.requested_quantity, l.quantity,
                       l.received_quantity, l.value, l.received_value
                  FROM stock_transfer_lines l JOIN products p ON p.tenant_id = l.tenant_id AND p.id = l.product_id
                  JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE l.tenant_id = :tenantId AND l.transfer_id = :id ORDER BY l.line_no""", map("id", id)));
        if (!Principals.can("products.view_cost")) {
            hideValues(t);
            ((List<?>) t.get("lines")).forEach(l -> hideValues((Row) l));
        }
        return t;
    }

    private static void hideValues(Row r) {
        r.remove("totalValue");
        r.remove("receivedValue");
        r.remove("shortageValue");
        r.remove("value");
    }

    // ------------------------------------------------------------------ helpers

    private Row lockTransfer(long id) {
        Row t = db.require("Transfer", """
                SELECT t.id, t.transfer_no, t.status, t.from_warehouse_id, t.to_warehouse_id, t.from_branch_id, t.to_branch_id, t.requested_by,
                       fw.name AS from_name, tw.name AS to_name, tw.kind AS to_kind
                  FROM stock_transfers t JOIN warehouses fw ON fw.tenant_id = t.tenant_id AND fw.id = t.from_warehouse_id
                  JOIN warehouses tw ON tw.tenant_id = t.tenant_id AND tw.id = t.to_warehouse_id
                 WHERE t.tenant_id = :tenantId AND t.id = :id FOR UPDATE OF t""", map("id", id));
        if (!Locations.seesWarehouses() && !Locations.SHOP.equals(t.str("toKind"))) throw ApiException.notFound("Transfer");
        Principals.requireBranch(t.lng("toBranchId"));
        return t;
    }

    private Map<Long, Row> products(List<Long> ids) {
        Map<Long, Row> found = db.list("""
                SELECT p.id, p.name, p.base_unit_id, p.is_stocked, p.status, p.track_serial, p.track_batch, u.allows_fraction, u.code AS unit_code
                  FROM products p JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                 WHERE p.tenant_id = :tenantId AND p.id IN (:ids) AND p.deleted_at IS NULL""", map("ids", ids))
                .stream().collect(Collectors.toMap(x -> x.lng("id"), Function.identity()));
        for (Long id : ids) {
            Row p = found.get(id);
            if (p == null) throw ApiException.notFound("Product");
            if (!p.bool("isStocked")) throw ApiException.rule("NOT_STOCKED", p.str("name") + " is not a stocked item.");
            if (p.bool("trackSerial") || p.bool("trackBatch")) {
                throw ApiException.rule("TRACKED_PRODUCT", p.str("name") + " needs serial or batch numbers, which transfers do not take yet.");
            }
        }
        return found;
    }

    private static String summary(Map<Long, BigDecimal> lines, Map<Long, Row> products) {
        List<String> parts = lines.entrySet().stream().limit(4).map(e -> plain(e.getValue()) + " × " + products.get(e.getKey()).str("name")).toList();
        return String.join(", ", parts) + (lines.size() > 4 ? " and " + (lines.size() - 4) + " more" : "");
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
