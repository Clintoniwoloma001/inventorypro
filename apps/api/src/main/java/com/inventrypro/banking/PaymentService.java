package com.inventrypro.banking;

import com.inventrypro.accounting.Journal;
import com.inventrypro.accounting.OpenItems;
import com.inventrypro.accounting.PostingService;
import com.inventrypro.accounting.SystemAccount;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.DocType;
import com.inventrypro.common.Money;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.notification.NotificationEvent;
import com.inventrypro.notification.NotificationService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/** Money received from customers and paid to suppliers, matched to the invoices and bills it settles. */
@Service
@RequiredArgsConstructor
public class PaymentService {
    private final TenantDb db;
    private final OrgSettings settings;
    private final PostingService posting;
    private final OpenItems openItems;
    private final Numbers numbers;
    private final MoneyAccountService moneyAccounts;
    private final NotificationService notifications;
    private final AuditService audit;
    private final com.inventrypro.sales.TillService tills;

    public record Allocation(@NotNull Long itemId, @NotNull @DecimalMin("0.01") BigDecimal amount) {}

    /**
     * With {@code documentId} (a sale or a supplier bill) the payment goes to that document first; with allocations it goes
     * where the user said; otherwise it settles the oldest due documents. Anything left over stays on account as credit.
     */
    public record PaymentRequest(Long partyId, @NotNull @DecimalMin("0.01") BigDecimal amount,
                                 @NotNull @Pattern(regexp = "CASH|BANK_TRANSFER|CARD|CHEQUE") String method, Long moneyAccountId, LocalDate date,
                                 @Size(max = 100) String reference, @Size(max = 500) String notes, Long documentId,
                                 @Size(max = 100) List<@Valid Allocation> allocations) {}

    @Transactional
    public DocRef receiveFromCustomer(PaymentRequest r) {
        return record(OpenItems.Party.CUSTOMER, r);
    }

    @Transactional
    public DocRef payToSupplier(PaymentRequest r) {
        return record(OpenItems.Party.SUPPLIER, r);
    }

    private DocRef record(OpenItems.Party party, PaymentRequest r) {
        boolean customer = party == OpenItems.Party.CUSTOMER;
        LocalDate date = settings.postingDate(r.date());
        if (r.partyId() == null) throw ApiException.badRequest("PARTY_REQUIRED", customer ? "Choose the customer." : "Choose the supplier.");
        Row p = openItems.lockParty(party, r.partyId());
        BigDecimal amount = Money.of(r.amount());
        String docType = customer ? "SALE" : "SUPPLIER_BILL";
        Row target = r.documentId() == null ? null : openItems.find(party, docType, r.documentId());
        if (r.documentId() != null && target == null) throw ApiException.rule("NOTHING_OWED", "That document has nothing left to pay.");
        long branch = target != null ? target.lng("branchId") : settings.defaultBranchId();
        Row account = moneyAccounts.resolve(r.moneyAccountId(), r.method(), branch);
        settings.requireTradingBranch(account.lng("branchId"));
        // Cash taken from a customer goes into the person's till, so it is counted at cash-up.
        if (customer && "CASH".equals(r.method())) tills.ensureOpen(account.lng("branchId"));
        String no = numbers.next(DocType.PAYMENT);
        long id = db.insertDoc("payments", map("payment_no", no, "direction", customer ? "IN" : "OUT", "kind", customer ? "CUSTOMER_RECEIPT" : "SUPPLIER_PAYMENT",
                "branch_id", account.lng("branchId"), party.column, r.partyId(), "sale_id", customer && target != null ? r.documentId() : null,
                "source_id", !customer && target != null ? r.documentId() : null, "money_account_id", account.lng("id"), "method", r.method(),
                "amount", amount, "payment_date", date, "reference", r.reference(), "notes", r.notes(), "status", "POSTED"));
        long payBranch = account.lng("branchId");
        Journal j = Journal.of(date, "PAYMENT", id, "POSTED", no, (customer ? "Payment from " : "Payment to ") + p.str("name"));
        if (customer) {
            j.dr(account.lng("glAccountId"), payBranch, amount, r.method().replace('_', ' ').toLowerCase() + " received")
                    .party("CUSTOMER", r.partyId()).cr(SystemAccount.ACCOUNTS_RECEIVABLE, payBranch, amount, "Customer payment " + no);
        } else {
            j.party("SUPPLIER", r.partyId()).dr(SystemAccount.ACCOUNTS_PAYABLE, payBranch, amount, "Supplier payment " + no)
                    .party(null, null).cr(account.lng("glAccountId"), payBranch, amount, r.method().replace('_', ' ').toLowerCase() + " paid");
        }
        posting.post(j);
        long settlement = openItems.add(party, r.partyId(), payBranch, OpenItems.Side.SETTLEMENT, "PAYMENT", id, no, date, date, amount,
                (customer ? "Receipt " : "Payment ") + no);
        List<OpenItems.Allocation> chosen = null;
        if (target != null) {
            BigDecimal first = amount.min(target.dec("openAmount"));
            if (first.signum() > 0) openItems.allocate(target.lng("id"), settlement, first, date);
            BigDecimal rest = amount.subtract(first);
            if (rest.signum() > 0) openItems.settle(party, r.partyId(), settlement, rest, null, date);
        } else {
            if (r.allocations() != null && !r.allocations().isEmpty()) {
                chosen = r.allocations().stream().map(a -> new OpenItems.Allocation(a.itemId(), a.amount())).toList();
            }
            openItems.settle(party, r.partyId(), settlement, amount, chosen, date);
        }
        if (customer) {
            notifications.sendToOthers(NotificationEvent.CUSTOMER_PAYMENT, "SUCCESS", "Payment received from " + p.str("name"),
                    amount + " by " + r.method().replace('_', ' ').toLowerCase() + " (" + no + ").", "/app/customers?id=" + r.partyId(), payBranch);
        }
        audit.record(customer ? "CUSTOMER_PAYMENT" : "SUPPLIER_PAYMENT", "PAYMENT", id,
                (customer ? "Received " : "Paid ") + amount + (customer ? " from " : " to ") + p.str("name") + " (" + no + ")", payBranch, null);
        return new DocRef(id, no);
    }

    @Transactional(readOnly = true)
    public PageResult list(String kind, Long customerId, Long supplierId, int page, int size) {
        return db.page("""
                p.id, p.payment_no, p.direction, p.kind, p.method, p.amount, p.payment_date, p.reference, p.notes, p.status, m.name AS account_name,
                COALESCE(c.name, s.name) AS party_name, p.customer_id, p.supplier_id, p.sale_id, u.full_name AS created_by_name""", """
                FROM payments p LEFT JOIN money_accounts m ON m.tenant_id = p.tenant_id AND m.id = p.money_account_id
                  LEFT JOIN customers c ON c.tenant_id = p.tenant_id AND c.id = p.customer_id
                  LEFT JOIN suppliers s ON s.tenant_id = p.tenant_id AND s.id = p.supplier_id
                  LEFT JOIN users u ON u.tenant_id = p.tenant_id AND u.id = p.created_by
                 WHERE p.tenant_id = :tenantId AND (CAST(:kind AS text) IS NULL OR p.kind = :kind) AND (CAST(:c AS bigint) IS NULL OR p.customer_id = :c) AND (CAST(:s AS bigint) IS NULL OR p.supplier_id = :s)""",
                "p.id DESC", map("kind", kind, "c", customerId, "s", supplierId), page, size);
    }
}
