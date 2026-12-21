package com.inventrypro.accounting;

import com.inventrypro.banking.ExpenseService;
import com.inventrypro.banking.MoneyAccountService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Chart of accounts, journals and statements (Accounting feature), plus expenses and cash/bank accounts, which every plan has.
 */
@RestController
@RequestMapping("/api/accounting")
@RequiredArgsConstructor
public class AccountingController {
    private final LedgerService ledger;
    private final ExpenseService expenses;
    private final MoneyAccountService moneyAccounts;
    private final PeriodService periods;
    private final OrgSettings settings;
    private final Idempotency idempotency;

    @GetMapping("/accounts")
    @Can({"accounting.view", "expenses.create", "expenses.view"})
    List<Row> accounts(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ledger.accounts(asOf == null ? settings.today() : asOf);
    }

    @PostMapping("/accounts")
    @Can("accounting.accounts")
    @RequiresFeature(Feature.ACCOUNTING)
    Row createAccount(@Valid @RequestBody LedgerService.AccountForm f) {
        return ledger.createAccount(f);
    }

    @GetMapping("/accounts/{id}/ledger")
    @Can("accounting.view")
    @RequiresFeature(Feature.ACCOUNTING)
    PageResult accountLedger(@PathVariable long id, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return ledger.ledger(id, from, to, page, size);
    }

    @GetMapping("/journals")
    @Can("accounting.view")
    @RequiresFeature(Feature.ACCOUNTING)
    PageResult journals(@RequestParam(required = false) String q, @RequestParam(required = false) Long accountId, @RequestParam(required = false) String source,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return ledger.journals(q, accountId, from, to, source, page, size);
    }

    @GetMapping("/journals/{id}")
    @Can("accounting.view")
    @RequiresFeature(Feature.ACCOUNTING)
    Row journal(@PathVariable long id) {
        return ledger.journal(id);
    }

    @PostMapping("/journals")
    @Can("accounting.journal")
    @RequiresFeature(Feature.ACCOUNTING)
    DocRef postJournal(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LedgerService.JournalRequest r) {
        return idempotency.run("MANUAL_JOURNAL", key, r, DocRef.class, () -> ledger.postManual(r));
    }

    @PostMapping("/journals/{id}/reverse")
    @Can("accounting.reverse")
    @RequiresFeature(Feature.ACCOUNTING)
    DocRef reverse(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LedgerService.Reason r) {
        return idempotency.run("JOURNAL_REVERSAL", key, Map.of("id", id, "reason", r.reason()), DocRef.class, () -> ledger.reverse(id, r.reason()));
    }

    @GetMapping("/trial-balance")
    @Can({"accounting.view", "reports.accounting"})
    @RequiresFeature(Feature.ACCOUNTING)
    Map<String, Object> trialBalance(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ledger.trialBalance(asOf == null ? settings.today() : asOf);
    }

    @GetMapping("/profit-and-loss")
    @Can({"accounting.view", "reports.accounting", "dashboard.financial"})
    Map<String, Object> profitAndLoss(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate today = settings.today();
        return ledger.profitAndLoss(from == null ? today.withDayOfMonth(1) : from, to == null ? today : to);
    }

    @GetMapping("/balance-sheet")
    @Can({"accounting.view", "reports.accounting"})
    @RequiresFeature(Feature.ACCOUNTING)
    Map<String, Object> balanceSheet(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ledger.balanceSheet(asOf == null ? settings.today() : asOf);
    }

    @GetMapping("/periods")
    @Can("accounting.view")
    @RequiresFeature(Feature.ACCOUNTING)
    List<Row> periods() {
        return periods.list();
    }

    @GetMapping("/money-accounts")
    @Can({"banking.view", "sales.create", "receipts.create", "supplier_payments.create", "expenses.create"})
    List<Row> moneyAccounts() {
        return moneyAccounts.list();
    }

    @PostMapping("/money-accounts")
    @Can("banking.manage")
    Row createMoneyAccount(@Valid @RequestBody ExpenseService.MoneyAccountForm f) {
        return expenses.createMoneyAccount(f);
    }

    @GetMapping("/expenses")
    @Can("expenses.view")
    PageResult expenses(@RequestParam(required = false) String q, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return expenses.list(q, from, to, page, size);
    }

    @PostMapping("/expenses")
    @Can("expenses.create")
    DocRef createExpense(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ExpenseService.ExpenseRequest r) {
        return idempotency.run("EXPENSE", key, r, DocRef.class, () -> expenses.create(r));
    }

    @PostMapping("/expenses/{id}/reverse")
    @Can("accounting.reverse")
    DocRef reverseExpense(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody LedgerService.Reason r) {
        return idempotency.run("EXPENSE_REVERSAL", key, Map.of("id", id, "reason", r.reason()), DocRef.class, () -> expenses.reverse(id, r.reason()));
    }
}
