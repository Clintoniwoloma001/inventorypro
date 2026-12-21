package com.inventrypro.banking;

import com.inventrypro.accounting.Account;
import com.inventrypro.accounting.AccountRepository;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/** Cash and bank accounts. Each one owns a ledger account under "Cash and Bank". */
@Service
@RequiredArgsConstructor
public class MoneyAccountService {
    private static final String PARENT_CODE = "1100";
    private final AccountRepository accounts;
    private final TenantDb db;

    @Transactional(propagation = Propagation.MANDATORY)
    public long createDefault(String kind, String name, long branchId) {
        return create(kind, name, branchId, null, null, true);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long create(String kind, String name, long branchId, String bankName, String accountNumber, boolean isDefault) {
        Account parent = accounts.findByCode(PARENT_CODE).orElseThrow(() -> ApiException.notFound("Cash and Bank account"));
        if (db.count("SELECT COUNT(*) FROM money_accounts WHERE tenant_id = :tenantId AND name = :n", map("n", name)) > 0) {
            throw ApiException.conflict("NAME_IN_USE", "There is already an account called " + name + ".");
        }
        Account gl = new Account();
        long next = 1101 + db.count("SELECT COUNT(*) FROM money_accounts WHERE tenant_id = :tenantId", map());
        while (accounts.findByCode(String.valueOf(next)).isPresent()) next++;
        gl.setCode(String.valueOf(next));
        gl.setName(name);
        gl.setType("ASSET");
        gl.setNormalBalance("DEBIT");
        gl.setParentId(parent.getId());
        gl.setCashFlowCategory("CASH");
        accounts.save(gl);
        return db.insertDoc("money_accounts", map("branch_id", branchId, "kind", kind, "name", name, "bank_name", bankName,
                "account_number", accountNumber, "gl_account_id", gl.getId(), "is_default", isDefault));
    }

    /** Every cash, bank and card-terminal account with its ledger balance. */
    public List<Row> list() {
        return db.list("""
                SELECT m.id, m.kind, m.name, m.bank_name, m.account_number, m.branch_id, b.name AS branch_name, m.gl_account_id, a.code AS gl_code,
                       m.is_default AS default_account, m.status,
                       COALESCE((SELECT SUM(l.debit - l.credit) FROM journal_lines l WHERE l.tenant_id = m.tenant_id AND l.account_id = m.gl_account_id), 0) AS balance
                  FROM money_accounts m JOIN branches b ON b.tenant_id = m.tenant_id AND b.id = m.branch_id
                  JOIN accounts a ON a.tenant_id = m.tenant_id AND a.id = m.gl_account_id
                 WHERE m.tenant_id = :tenantId ORDER BY m.kind, m.is_default DESC, m.name""");
    }

    /**
     * The account that receives or pays out money. An explicit choice must be active; otherwise the branch's default for
     * the payment method is used: cash for cash, the bank account for transfers, cheques and (without a terminal) cards.
     */
    public Row resolve(Long accountId, String method, long branchId) {
        if (accountId != null) {
            Row a = db.require("Cash or bank account", "SELECT * FROM money_accounts WHERE tenant_id = :tenantId AND id = :id", map("id", accountId));
            if (!"ACTIVE".equals(a.str("status"))) throw ApiException.rule("ACCOUNT_INACTIVE", a.str("name") + " is not active.");
            return a;
        }
        List<String> kinds = switch (method) {
            case "CASH" -> List.of("CASH", "BANK");
            case "CARD" -> List.of("CARD_TERMINAL", "BANK", "CASH");
            default -> List.of("BANK", "CASH");
        };
        for (String kind : kinds) {
            var found = db.one("""
                    SELECT * FROM money_accounts WHERE tenant_id = :tenantId AND status = 'ACTIVE' AND kind = :k
                     ORDER BY branch_id = :b DESC, is_default DESC, id LIMIT 1""", map("k", kind, "b", branchId));
            if (found.isPresent()) return found.get();
        }
        throw ApiException.rule("NO_MONEY_ACCOUNT", "Add a cash or bank account under Accounting before recording payments.");
    }
}
