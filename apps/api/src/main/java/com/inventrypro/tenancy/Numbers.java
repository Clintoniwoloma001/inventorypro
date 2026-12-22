package com.inventrypro.tenancy;

import com.inventrypro.common.DocType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.inventrypro.common.SqlRows.map;

/** Gap-controlled document numbering. The row lock is held until commit, so two documents can never share a number. */
@Component
@RequiredArgsConstructor
public class Numbers {
    private final TenantDb db;

    public String next(DocType type) {
        db.update("INSERT INTO document_sequences (tenant_id, doc_type, prefix, next_value) VALUES (:tenantId, :t, :p, 1) ON CONFLICT DO NOTHING",
                map("t", type, "p", type.prefix));
        var row = db.require("Sequence", "SELECT prefix, next_value FROM document_sequences WHERE tenant_id = :tenantId AND doc_type = :t FOR UPDATE",
                map("t", type));
        db.update("UPDATE document_sequences SET next_value = next_value + 1 WHERE tenant_id = :tenantId AND doc_type = :t", map("t", type));
        return "%s-%06d".formatted(row.str("prefix"), row.lng("nextValue"));
    }
}
