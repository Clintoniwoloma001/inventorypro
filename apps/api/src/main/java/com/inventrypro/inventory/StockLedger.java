package com.inventrypro.inventory;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Money;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * The single writer of stock. Every change appends a movement and then sets the balance to the figures on that movement;
 * a database trigger rejects any other way of changing a balance.
 *
 * <p>Valuation is perpetual weighted average, held per product per warehouse. The movement value is rounded once to kobo
 * and that same figure is what callers post to the ledger, so inventory in the general ledger always equals the sum of
 * stock values. Issuing the last unit takes out the entire remaining value, leaving no rounding residue.
 */
@Service
@RequiredArgsConstructor
public class StockLedger {
    private final TenantDb db;
    private final NotificationService notifications;

    public record Source(String type, long id, Long lineId, String number) {}

    public record Entered(Long unitId, BigDecimal quantity) {}

    public record Key(long productId, long warehouseId) {}

    /**
     * Takes every balance row a document will touch, in one fixed order, before any other work. This serialises competing
     * sales of the same item and avoids deadlocks between documents that list the same items in a different order.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(Collection<Key> keys) {
        keys.stream().distinct().sorted(Comparator.comparingLong(Key::productId).thenComparingLong(Key::warehouseId)).forEach(k -> balance(k.productId, k.warehouseId));
    }

    private Row balance(long productId, long warehouseId) {
        String sql = """
                SELECT b.*, p.name AS product_name, p.reorder_level, p.warehouse_reorder_level, p.track_batch, p.track_serial, u.code AS unit_code, w.branch_id,
                       w.name AS warehouse_name, w.kind AS warehouse_kind
                  FROM stock_balances b JOIN products p ON p.tenant_id = b.tenant_id AND p.id = b.product_id
                  JOIN units u ON u.tenant_id = p.tenant_id AND u.id = p.base_unit_id
                  JOIN warehouses w ON w.tenant_id = b.tenant_id AND w.id = b.warehouse_id
                 WHERE b.tenant_id = :tenantId AND b.product_id = :p AND b.warehouse_id = :w FOR UPDATE OF b""";
        Map<String, Object> key = map("p", productId, "w", warehouseId);
        return db.one(sql, key).orElseGet(() -> {
            db.update("INSERT INTO stock_balances (tenant_id, product_id, warehouse_id, updated_at) VALUES (:tenantId, :p, :w, :now) ON CONFLICT DO NOTHING",
                    map("p", productId, "w", warehouseId, "now", Clock.now()));
            return db.require("Stock record", sql, key);
        });
    }

    /** Adds stock at a known total value. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long receive(String type, long productId, long warehouseId, BigDecimal quantity, BigDecimal value, LocalDate date, Source src,
                        Entered entered, String batchNo, String notes) {
        if (quantity.signum() <= 0 || value.signum() < 0) throw new IllegalArgumentException("Receipt needs a positive quantity and a non-negative value");
        Row b = balance(productId, warehouseId);
        requireBatch(b, batchNo);
        return write(type, b, quantity, Money.of(value), date, src, entered, batchNo, notes);
    }

    /** Removes stock at weighted average cost and returns the cost taken out. Fails if it is not available. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal issue(String type, long productId, long warehouseId, BigDecimal quantity, LocalDate date, Source src,
                            Entered entered, String batchNo, String notes) {
        if (quantity.signum() <= 0) throw new IllegalArgumentException("Issue needs a positive quantity");
        Row b = balance(productId, warehouseId);
        requireBatch(b, batchNo);
        BigDecimal available = b.dec("quantity").subtract(b.dec("reservedQuantity"));
        if (available.compareTo(quantity) < 0) throw insufficient(b, available, quantity);
        if (batchNo != null && batchQuantity(productId, warehouseId, batchNo).compareTo(quantity) < 0) {
            throw ApiException.rule("INSUFFICIENT_STOCK", "Batch " + batchNo + " of " + b.str("productName") + " does not have enough stock.");
        }
        BigDecimal value = Money.share(b.dec("totalValue"), quantity, b.dec("quantity"));
        write(type, b, quantity.negate(), value.negate(), date, src, entered, batchNo, notes);
        warnIfLow(b, quantity);
        return value;
    }

    /** Gives stock held at no cost its value: the same quantity out at nothing and in again at {@code value}, so the quantity never changes and nobody is told it ran out. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void value(long productId, long warehouseId, BigDecimal quantity, BigDecimal value, LocalDate date, Source out, Source in, String batchNo, String notes) {
        if (quantity.signum() <= 0 || value.signum() < 0) throw new IllegalArgumentException("Valuing needs a positive quantity and a non-negative value");
        write("ADJUSTMENT_OUT", balance(productId, warehouseId), quantity.negate(), Money.ZERO, date, out, null, batchNo, notes);
        write("ADJUSTMENT_IN", balance(productId, warehouseId), quantity, Money.of(value), date, in, null, batchNo, notes);
    }

    private static ApiException insufficient(Row b, BigDecimal available, BigDecimal wanted) {
        return ApiException.rule("INSUFFICIENT_STOCK", "Only " + plain(available) + " " + b.str("unitCode") + " of " + b.str("productName")
                        + " available in " + b.str("warehouseName") + "; " + plain(wanted) + " requested.",
                map("productId", b.lng("productId"), "available", available, "requested", wanted));
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private long write(String type, Row b, BigDecimal quantity, BigDecimal value, LocalDate date, Source src, Entered entered, String batchNo, String notes) {
        BigDecimal q = b.dec("quantity").add(quantity);
        BigDecimal v = b.dec("totalValue").add(value);
        long id = db.insert("stock_movements", map("movement_type", type, "product_id", b.lng("productId"), "warehouse_id", b.lng("warehouseId"),
                "branch_id", b.lng("branchId"), "movement_date", date, "quantity", quantity, "value", value, "unit_cost", Money.unitCost(value.abs(), quantity.abs()),
                "balance_quantity", q, "balance_value", v, "entered_unit_id", entered == null ? null : entered.unitId(),
                "entered_quantity", entered == null ? null : entered.quantity(), "batch_no", batchNo, "source_type", src.type(), "source_id", src.id(),
                "source_line_id", src.lineId(), "source_number", src.number(), "notes", notes, "created_by", Principals.userIdOrNull(), "created_at", Clock.now()));
        db.update("UPDATE stock_balances SET quantity = :q, total_value = :v, last_movement_id = :m, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("q", q, "v", v, "m", id, "now", Clock.now(), "id", b.lng("id")));
        return id;
    }

    private void warnIfLow(Row b, BigDecimal issued) {
        BigDecimal before = b.dec("quantity");
        BigDecimal after = before.subtract(issued);
        if (Locations.WAREHOUSE.equals(b.str("warehouseKind"))) {
            // The warehouse has its own level, and only the owner hears about it.
            BigDecimal level = b.get("warehouseReorderLevel") == null ? BigDecimal.ZERO : b.dec("warehouseReorderLevel");
            boolean emptied = after.signum() <= 0 && before.signum() > 0;
            boolean crossed = level.signum() > 0 && before.compareTo(level) > 0 && after.compareTo(level) <= 0;
            if (emptied || crossed) {
                notifications.send(NotificationEvent.WAREHOUSE_LOW, emptied ? "CRITICAL" : "WARNING",
                        b.str("productName") + (emptied ? " is finished in " : " is low in ") + b.str("warehouseName"),
                        emptied ? "None left to send to the shops. Order more from the supplier."
                                : plain(after) + " " + b.str("unitCode") + " left. The warehouse reorder level is " + plain(level) + ".",
                        "/app/warehouse", null, b.lng("branchId"));
            }
            return;
        }
        BigDecimal reorder = b.dec("reorderLevel");
        if (after.signum() <= 0 && before.signum() > 0) {
            notifications.send(NotificationEvent.OUT_OF_STOCK, "CRITICAL", b.str("productName") + " is out of stock",
                    "The last " + b.str("unitCode") + " in " + b.str("warehouseName") + " has been issued. Re-order it to keep selling.",
                    "/app/stock?filter=out", null, b.lng("branchId"));
        } else if (reorder.signum() > 0 && before.compareTo(reorder) > 0 && after.compareTo(reorder) <= 0) {
            notifications.send(NotificationEvent.LOW_STOCK, "WARNING", b.str("productName") + " is running low",
                    plain(after) + " " + b.str("unitCode") + " left in " + b.str("warehouseName") + ". The reorder level is " + plain(reorder) + ".",
                    "/app/stock?filter=low", null, b.lng("branchId"));
        }
    }

    // ------------------------------------------------------------------ reservations

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(long productId, long warehouseId, BigDecimal quantity) {
        Row b = balance(productId, warehouseId);
        BigDecimal available = b.dec("quantity").subtract(b.dec("reservedQuantity"));
        if (available.compareTo(quantity) < 0) throw insufficient(b, available, quantity);
        db.update("UPDATE stock_balances SET reserved_quantity = reserved_quantity + :q, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("q", quantity, "now", Clock.now(), "id", b.lng("id")));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void release(long productId, long warehouseId, BigDecimal quantity) {
        Row b = balance(productId, warehouseId);
        db.update("UPDATE stock_balances SET reserved_quantity = GREATEST(reserved_quantity - :q, 0), updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("q", quantity, "now", Clock.now(), "id", b.lng("id")));
    }

    // ------------------------------------------------------------------ batches and serial numbers

    private static void requireBatch(Row b, String batchNo) {
        if (b.bool("trackBatch") && (batchNo == null || batchNo.isBlank())) throw ApiException.rule("BATCH_REQUIRED", "Enter the batch number for " + b.str("productName") + ".");
        if (!b.bool("trackBatch") && batchNo != null) throw ApiException.rule("BATCH_NOT_TRACKED", b.str("productName") + " is not tracked by batch.");
    }

    public BigDecimal batchQuantity(long productId, long warehouseId, String batchNo) {
        return db.decimal("SELECT COALESCE(SUM(quantity), 0) FROM stock_movements WHERE tenant_id = :tenantId AND product_id = :p AND warehouse_id = :w AND batch_no = :b",
                map("p", productId, "w", warehouseId, "b", batchNo));
    }

    /**
     * Adds to each row what its item's batches say about expiry: {@code nextExpiry} and {@code daysLeft} of the first batch still in date, {@code expiredQuantity}
     * and {@code expiredOn} of what has expired and is still held, and {@code undated} where a batch has no date. A batch can be used on its expiry date, not after.
     */
    public void expiry(java.util.Collection<Row> rows, String productKey, Collection<Long> stores, LocalDate today) {
        List<Long> ids = rows.stream().map(r -> r.lng(productKey)).filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || (stores != null && stores.isEmpty())) return;
        var p = map("ids", ids, "today", today);
        if (stores != null) p.put("stores", stores);
        java.util.Map<Long, Row> found = new java.util.HashMap<>();
        db.list("SELECT h.product_id, MIN(x.expiry_date) FILTER (WHERE x.expiry_date >= :today) AS next_expiry, MAX(x.expiry_date) FILTER (WHERE x.expiry_date < :today) AS expired_on,"
                + " COALESCE(SUM(h.quantity) FILTER (WHERE x.expiry_date < :today), 0) AS expired_quantity, BOOL_OR(x.expiry_date IS NULL) AS undated FROM ("
                + "SELECT m.product_id, m.warehouse_id, m.batch_no, SUM(m.quantity) AS quantity FROM stock_movements m JOIN warehouses w ON w.tenant_id = m.tenant_id AND w.id = m.warehouse_id"
                + " WHERE m.tenant_id = :tenantId AND m.product_id IN (:ids) AND m.batch_no IS NOT NULL" + (stores == null ? com.inventrypro.common.BranchScope.clause("w.branch_id") : " AND m.warehouse_id IN (:stores)")
                + " GROUP BY m.product_id, m.warehouse_id, m.batch_no HAVING SUM(m.quantity) > 0) h LEFT JOIN product_batches x ON x.tenant_id = :tenantId AND x.product_id = h.product_id AND x.batch_no = h.batch_no GROUP BY h.product_id",
                stores == null ? com.inventrypro.common.BranchScope.params(p) : p).forEach(r -> found.put(r.lng("productId"), r));
        for (Row r : rows) {
            Row e = r.lng(productKey) == null ? null : found.get(r.lng(productKey));
            LocalDate next = e == null ? null : e.date("nextExpiry");
            r.with("nextExpiry", next).with("daysLeft", next == null ? null : java.time.temporal.ChronoUnit.DAYS.between(today, next)).with("expiredOn", e == null ? null : e.date("expiredOn"))
                    .with("expiredQuantity", e == null ? BigDecimal.ZERO : e.dec("expiredQuantity")).with("undated", e != null && e.bool("undated"));
        }
    }

    public void registerBatch(long productId, String batchNo, LocalDate expiry) {
        if (batchNo == null) return;
        db.update("""
                INSERT INTO product_batches (tenant_id, product_id, batch_no, expiry_date, created_at) VALUES (:tenantId, :p, :b, :e, :now)
                ON CONFLICT (tenant_id, product_id, batch_no) DO UPDATE SET expiry_date = COALESCE(:e, product_batches.expiry_date)""", map("p", productId, "b", batchNo, "e", expiry, "now", Clock.now()));
    }

    /** One serial per unit, no blanks and no repeats. Untracked products must not send any. */
    public static List<String> checkSerials(String product, boolean tracked, BigDecimal baseQuantity, List<String> serials) {
        List<String> s = serials == null ? List.of() : serials.stream().map(String::trim).filter(x -> !x.isEmpty()).toList();
        if (!tracked) {
            if (!s.isEmpty()) throw ApiException.rule("SERIAL_NOT_TRACKED", product + " is not tracked by serial number.");
            return s;
        }
        if (baseQuantity.compareTo(BigDecimal.valueOf(s.size())) != 0) {
            throw ApiException.rule("SERIALS_REQUIRED", product + " needs " + plain(baseQuantity) + " serial numbers; " + s.size() + " given.");
        }
        if (new HashSet<>(s).size() != s.size()) throw ApiException.rule("DUPLICATE_SERIAL", product + " has the same serial number entered twice.");
        return s;
    }

    public void receiveSerials(long productId, long warehouseId, List<String> serials, String reference) {
        for (String s : serials) {
            int n = db.update("""
                    INSERT INTO product_serials (tenant_id, product_id, serial_no, status, warehouse_id, received_ref, created_at, updated_at)
                    VALUES (:tenantId, :p, :s, 'IN_STOCK', :w, :r, :now, :now)
                    ON CONFLICT (tenant_id, product_id, serial_no) DO UPDATE SET warehouse_id = :w, received_ref = :r, updated_at = :now, status = 'IN_STOCK'
                     WHERE product_serials.status NOT IN ('IN_STOCK', 'SOLD')""",
                    map("p", productId, "s", s, "w", warehouseId, "r", reference, "now", Clock.now()));
            if (n == 0) throw ApiException.conflict("DUPLICATE_SERIAL", "Serial number " + s + " is already on record for this product.");
        }
    }

    /** Moves specific serials from one state to another; each must currently be where the caller says it is. */
    public void moveSerials(long productId, List<String> serials, String fromStatus, Long fromWarehouse, String toStatus, Long toWarehouse, Long saleLineId, String reference) {
        for (String s : serials) {
            int n = db.update("""
                    UPDATE product_serials SET status = :to, warehouse_id = :tw, sale_line_id = :line, issued_ref = :ref, updated_at = :now
                     WHERE tenant_id = :tenantId AND product_id = :p AND serial_no = :s AND status = :from AND (CAST(:fw AS bigint) IS NULL OR warehouse_id = :fw)""",
                    map("to", toStatus, "tw", toWarehouse, "line", saleLineId, "ref", reference, "now", Clock.now(), "p", productId, "s", s, "from", fromStatus, "fw", fromWarehouse));
            if (n != 1) throw ApiException.rule("SERIAL_UNAVAILABLE", "Serial number " + s + " is not available for this transaction.");
        }
    }
}
