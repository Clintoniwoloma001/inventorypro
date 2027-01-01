package com.inventrypro.parties;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Customers and suppliers, with balances and statements from the receivable and payable sub-ledger. */
@Service
@RequiredArgsConstructor
public class PartyService {
    private final TenantDb db;
    private final Numbers numbers;
    private final OrgSettings settings;
    private final AuditService audit;
    private final com.inventrypro.audit.LossPrevention flags;

    public record CustomerForm(@NotBlank @Size(max = 160) String name, Long categoryId, @Size(max = 120) String contactPerson,
                               @Email @Size(max = 190) String email, @Size(max = 40) String phone, @Size(max = 255) String addressLine,
                               @Size(max = 80) String city, @Size(max = 80) String state, @Size(max = 60) String taxIdentificationNumber,
                               @DecimalMin("0") BigDecimal creditLimit, @Min(0) @Max(365) Integer paymentTermsDays,
                               @Pattern(regexp = "ACTIVE|INACTIVE") String status, @Size(max = 1000) String notes,
                               @Min(0) @Max(12) Integer birthMonth, @Min(0) @Max(31) Integer birthDay, Boolean greetingsOptOut) {}

    public record SupplierForm(@NotBlank @Size(max = 160) String name, @Size(max = 120) String contactPerson, @Email @Size(max = 190) String email,
                               @Size(max = 40) String phone, @Size(max = 255) String addressLine, @Size(max = 80) String city, @Size(max = 80) String state,
                               @Size(max = 60) String taxIdentificationNumber, boolean vatRegistered, @Min(0) @Max(365) Integer paymentTermsDays,
                               @Size(max = 120) String bankName, @Size(max = 160) String bankAccountName, @Size(max = 40) String bankAccountNumber,
                               @Pattern(regexp = "ACTIVE|INACTIVE") String status, @Size(max = 1000) String notes) {}

    // ------------------------------------------------------------------ customers

    @Transactional(readOnly = true)
    public PageResult customers(String q, String status, boolean owing, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        String balance = "COALESCE((SELECT SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END) FROM open_items o WHERE o.tenant_id = c.tenant_id AND o.customer_id = c.id), 0)";
        String where = """
                FROM customers c LEFT JOIN customer_categories cc ON cc.tenant_id = c.tenant_id AND cc.id = c.category_id
                 WHERE c.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR c.name ILIKE :like OR c.code ILIKE :like OR c.phone ILIKE :like OR c.email ILIKE :like)
                   AND (CAST(:status AS text) IS NULL OR c.status = :status)""" + (owing ? " AND " + balance + " > 0" : "");
        PageResult r = db.page("""
                c.id, c.code, c.name, c.category_id, cc.name AS category_name, cc.price_tier, c.contact_person, c.email, c.phone, c.address_line, c.city, c.state,
                c.tax_identification_number, c.credit_limit, c.payment_terms_days, c.status, c.notes, c.created_at, c.birth_month, c.birth_day, c.greetings_opt_out,
                """ + balance + "\n" + """
                 AS balance,
                COALESCE((SELECT SUM(o.open_amount) FROM open_items o WHERE o.tenant_id = c.tenant_id AND o.customer_id = c.id AND o.side = 'CHARGE' AND o.due_date < :today), 0) AS overdue,
                (SELECT MAX(s.sale_date) FROM sales s WHERE s.tenant_id = c.tenant_id AND s.customer_id = c.id AND s.status = 'COMPLETED') AS last_sale""",
                where, "c.name", map("like", like, "status", blank(status) ? null : status, "today", settings.today()), page, size);
        if (!Principals.can("customers.balances")) r.items().forEach(i -> { i.remove("balance"); i.remove("overdue"); });
        return r;
    }

    @Transactional(readOnly = true)
    public Row customer(long id) {
        Row c = db.require("Customer", """
                SELECT c.*, cc.name AS category_name, cc.price_tier FROM customers c LEFT JOIN customer_categories cc ON cc.tenant_id = c.tenant_id AND cc.id = c.category_id
                 WHERE c.tenant_id = :tenantId AND c.id = :id""", map("id", id));
        if (Principals.can("customers.balances")) {
            c.with("balance", db.decimal("SELECT COALESCE(SUM(CASE WHEN side = 'CHARGE' THEN open_amount ELSE -open_amount END), 0) FROM open_items WHERE tenant_id = :tenantId AND customer_id = :id", map("id", id)));
            c.with("openItems", db.list("""
                    SELECT id, side, doc_type, doc_id, doc_number, doc_date, due_date, amount, open_amount, memo, due_date < :today AND side = 'CHARGE' AS overdue
                      FROM open_items WHERE tenant_id = :tenantId AND customer_id = :id AND open_amount > 0 ORDER BY due_date, id""", map("id", id, "today", settings.today())));
            c.with("payments", db.list("""
                    SELECT p.id, p.payment_no, p.kind, p.method, p.amount, p.payment_date, p.reference, p.status FROM payments p
                     WHERE p.tenant_id = :tenantId AND p.customer_id = :id ORDER BY p.id DESC LIMIT 20""", map("id", id)));
        }
        c.with("sales", db.list("""
                SELECT s.id, s.invoice_no, s.sale_date, s.due_date, s.total, s.status, s.credit_amount FROM sales s
                 WHERE s.tenant_id = :tenantId AND s.customer_id = :id ORDER BY s.id DESC LIMIT 20""", map("id", id)));
        return c;
    }

    @Transactional
    public Row saveCustomer(Long id, CustomerForm f) {
        if (f.categoryId() != null) db.require("Customer category", "SELECT id FROM customer_categories WHERE tenant_id = :tenantId AND id = :id", map("id", f.categoryId()));
        Map<String, Object> cols = map("name", f.name().trim(), "category_id", f.categoryId(), "contact_person", f.contactPerson(), "email", blankToNull(f.email()),
                "phone", f.phone(), "address_line", f.addressLine(), "city", f.city(), "state", f.state(), "tax_identification_number", f.taxIdentificationNumber(),
                "status", f.status() == null ? "ACTIVE" : f.status(), "notes", f.notes());
        // Left out means unchanged (an older screen that does not know them); 0 clears the birthday.
        if (f.birthMonth() != null && f.birthDay() != null) {
            boolean none = f.birthMonth() == 0 && f.birthDay() == 0;
            if (!none && (f.birthMonth() == 0 || f.birthDay() == 0 || f.birthDay() > java.time.Month.of(f.birthMonth()).maxLength())) {
                throw ApiException.badRequest("BIRTHDAY", "Choose both the day and the month of the birthday.");
            }
            cols.put("birth_month", none ? null : f.birthMonth());
            cols.put("birth_day", none ? null : f.birthDay());
        }
        if (f.greetingsOptOut() != null) cols.put("greetings_opt_out", f.greetingsOptOut());
        boolean credit = Principals.isSystem() || Principals.can("customers.credit_manage");
        if (id == null) {
            cols.put("code", numbers.next(DocType.CUSTOMER));
            cols.put("credit_limit", credit && f.creditLimit() != null ? f.creditLimit() : BigDecimal.ZERO);
            cols.put("payment_terms_days", credit && f.paymentTermsDays() != null ? f.paymentTermsDays() : 0);
            id = db.insertDoc("customers", cols);
            audit.record("CUSTOMER_CREATED", "CUSTOMER", id, "Added customer " + f.name().trim());
        } else {
            Row old = db.require("Customer", "SELECT credit_limit, payment_terms_days FROM customers WHERE tenant_id = :tenantId AND id = :id", map("id", id));
            BigDecimal newLimit = f.creditLimit() == null ? BigDecimal.ZERO : f.creditLimit();
            if (credit) {
                cols.put("credit_limit", newLimit);
                cols.put("payment_terms_days", f.paymentTermsDays() == null ? 0 : f.paymentTermsDays());
            }
            update("customers", id, cols, "Customer");
            boolean raised = credit && newLimit.compareTo(old.dec("creditLimit")) > 0;
            audit.record("CUSTOMER_UPDATED", "CUSTOMER", id, "Updated customer " + f.name().trim()
                    + (credit && newLimit.compareTo(old.dec("creditLimit")) != 0 ? ": credit limit " + com.inventrypro.audit.LossPrevention.naira(old.dec("creditLimit"))
                    + " → " + com.inventrypro.audit.LossPrevention.naira(newLimit) : ""), null,
                    credit ? map("creditLimitBefore", old.dec("creditLimit"), "creditLimitAfter", newLimit) : null);
            if (raised) {
                flags.flag("CREDIT_LIMIT_RAISED", "WARNING", Principals.current().map(p -> p.name()).orElse("Someone") + " raised " + f.name().trim() + "'s credit limit",
                        com.inventrypro.audit.LossPrevention.naira(old.dec("creditLimit")) + " → " + com.inventrypro.audit.LossPrevention.naira(newLimit)
                                + ". Goods can now leave on credit up to the new limit.", "/app/customers?id=" + id, null, "CUSTOMER", id, null);
            }
        }
        return customer(id);
    }

    @Transactional(readOnly = true)
    public List<Row> customerCategories() {
        return db.list("SELECT id, name, price_tier FROM customer_categories WHERE tenant_id = :tenantId ORDER BY name");
    }

    // ------------------------------------------------------------------ suppliers

    @Transactional(readOnly = true)
    public PageResult suppliers(String q, String status, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        PageResult r = db.page("""
                s.id, s.code, s.name, s.contact_person, s.email, s.phone, s.address_line, s.city, s.state, s.tax_identification_number, s.vat_registered,
                s.payment_terms_days, s.bank_name, s.bank_account_name, s.bank_account_number, s.status, s.notes, s.created_at,
                COALESCE((SELECT SUM(CASE WHEN o.side = 'CHARGE' THEN o.open_amount ELSE -o.open_amount END) FROM open_items o WHERE o.tenant_id = s.tenant_id AND o.supplier_id = s.id), 0) AS balance,
                COALESCE((SELECT SUM(o.open_amount) FROM open_items o WHERE o.tenant_id = s.tenant_id AND o.supplier_id = s.id AND o.side = 'CHARGE' AND o.due_date <= :soon), 0) AS due_soon,
                (SELECT COUNT(*) FROM purchase_orders po WHERE po.tenant_id = s.tenant_id AND po.supplier_id = s.id AND po.status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED')) AS open_orders""", """
                FROM suppliers s WHERE s.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR s.name ILIKE :like OR s.code ILIKE :like OR s.phone ILIKE :like OR s.email ILIKE :like)
                   AND (CAST(:status AS text) IS NULL OR s.status = :status)""", "s.name",
                map("like", like, "status", blank(status) ? null : status, "soon", settings.today().plusDays(7)), page, size);
        return r;
    }

    @Transactional(readOnly = true)
    public Row supplier(long id) {
        Row s = db.require("Supplier", "SELECT * FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        s.with("balance", db.decimal("SELECT COALESCE(SUM(CASE WHEN side = 'CHARGE' THEN open_amount ELSE -open_amount END), 0) FROM open_items WHERE tenant_id = :tenantId AND supplier_id = :id", map("id", id)));
        s.with("openItems", db.list("""
                SELECT id, side, doc_type, doc_id, doc_number, doc_date, due_date, amount, open_amount, memo, due_date < :today AND side = 'CHARGE' AS overdue
                  FROM open_items WHERE tenant_id = :tenantId AND supplier_id = :id AND open_amount > 0 ORDER BY due_date, id""", map("id", id, "today", settings.today())));
        s.with("orders", db.list("""
                SELECT id, order_no, order_date, expected_date, status, total FROM purchase_orders WHERE tenant_id = :tenantId AND supplier_id = :id ORDER BY id DESC LIMIT 20""", map("id", id)));
        s.with("payments", db.list("""
                SELECT id, payment_no, method, amount, payment_date, reference, status FROM payments WHERE tenant_id = :tenantId AND supplier_id = :id ORDER BY id DESC LIMIT 20""", map("id", id)));
        return s;
    }

    @Transactional
    public Row saveSupplier(Long id, SupplierForm f) {
        Map<String, Object> cols = map("name", f.name().trim(), "contact_person", f.contactPerson(), "email", blankToNull(f.email()), "phone", f.phone(),
                "address_line", f.addressLine(), "city", f.city(), "state", f.state(), "tax_identification_number", f.taxIdentificationNumber(),
                "vat_registered", f.vatRegistered(), "payment_terms_days", f.paymentTermsDays() == null ? 30 : f.paymentTermsDays(), "bank_name", f.bankName(),
                "bank_account_name", f.bankAccountName(), "bank_account_number", f.bankAccountNumber(), "status", f.status() == null ? "ACTIVE" : f.status(), "notes", f.notes());
        if (id == null) {
            cols.put("code", numbers.next(DocType.SUPPLIER));
            id = db.insertDoc("suppliers", cols);
            audit.record("SUPPLIER_CREATED", "SUPPLIER", id, "Added supplier " + f.name().trim());
        } else {
            update("suppliers", id, cols, "Supplier");
            audit.record("SUPPLIER_UPDATED", "SUPPLIER", id, "Updated supplier " + f.name().trim());
        }
        return supplier(id);
    }

    private void update(String table, long id, Map<String, Object> cols, String what) {
        StringBuilder set = new StringBuilder();
        cols.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        cols.put("id", id);
        cols.put("now", Clock.now());
        if (db.update("UPDATE " + table + " SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", cols) != 1) throw ApiException.notFound(what);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
