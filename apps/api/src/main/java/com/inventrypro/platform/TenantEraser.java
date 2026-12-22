package com.inventrypro.platform;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.files.FileStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Permanently deletes a business: every row that carries its tenant_id, then its uploaded files. It cannot be undone, so
 * the administrator types the business's name. The platform audit log keeps who deleted what, when and why.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TenantEraser {
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AuditService audit;
    private final FileStorage files;

    public void erase(long id, String confirmName, String reason) {
        List<String> keys = tx.execute(s -> {
            Map<String, Object> p = map("id", id);
            Row t = jdbc.query("SELECT name, status, created_at FROM tenants WHERE id = :id FOR UPDATE", p, SqlRows.MAPPER).stream()
                    .findFirst().orElseThrow(() -> ApiException.notFound("Business"));
            if (!t.str("name").trim().equals(confirmName.trim())) {
                throw ApiException.badRequest("NAME_MISMATCH", "Type the business name exactly as shown: " + t.str("name"));
            }
            Row kept = jdbc.query("""
                    SELECT (SELECT email FROM users WHERE tenant_id = :id AND is_owner ORDER BY id LIMIT 1) AS owner_email,
                           (SELECT COUNT(*) FROM users WHERE tenant_id = :id) AS users, (SELECT COUNT(*) FROM customers WHERE tenant_id = :id) AS customers,
                           (SELECT COUNT(*) FROM products WHERE tenant_id = :id) AS products, (SELECT COUNT(*) FROM sales WHERE tenant_id = :id) AS sales,
                           (SELECT COALESCE(SUM(amount), 0) FROM payment_transactions WHERE tenant_id = :id AND status = 'SUCCESS' AND NOT test_mode) AS subscription_paid""",
                    p, SqlRows.MAPPER).getFirst();
            kept.with("name", t.str("name")).with("createdAt", String.valueOf(t.get("createdAt"))).with("reason", reason.trim());
            List<String> stored = jdbc.queryForList("SELECT storage_key FROM stored_files WHERE tenant_id = :id", p, String.class);

            jdbc.queryForObject("SELECT set_config('inventrypro.erase_tenant', CAST(:id AS text), true)", p, String.class);
            jdbc.getJdbcOperations().execute("SET CONSTRAINTS ALL DEFERRED");
            // Read from the database, so a table added later is never left behind.
            List<String> tables = jdbc.queryForList("""
                    SELECT quote_ident(c.table_name) FROM information_schema.columns c
                      JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE'
                     WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id' AND c.table_name <> 'platform_audit_logs'
                     ORDER BY c.table_name""", Map.of(), String.class);
            for (String table : tables) jdbc.update("DELETE FROM " + table + " WHERE tenant_id = :id", p);
            jdbc.update("DELETE FROM tenants WHERE id = :id", p);
            audit.platform("TENANT_DELETED", id, "TENANT", id, "Permanently deleted business " + t.str("name") + " (#" + id + ", owner "
                    + kept.str("ownerEmail") + "): " + reason.trim(), kept);
            return stored;
        });
        // Only once the records are really gone. A file that cannot be removed is logged, not a reason to fail.
        for (String key : keys == null ? List.<String>of() : keys) {
            try {
                files.delete(key);
            } catch (RuntimeException e) {
                log.warn("Could not delete file {} of deleted business {}", key, id, e);
            }
        }
    }
}
