package com.inventrypro.hospital.management;

import com.inventrypro.common.Clock;
import com.inventrypro.tenancy.TenantDb;
import java.util.LinkedHashMap;
import java.util.Map;

/** Updates the named columns of one of the hospital's own rows. Column names come from the code, never from a request. */
final class Tables {
    private Tables() {}

    static void update(TenantDb db, String table, long id, Map<String, Object> columns) {
        Map<String, Object> p = new LinkedHashMap<>(columns);
        StringBuilder set = new StringBuilder();
        columns.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
        p.put("rowId", id);
        p.put("rowNow", Clock.now());
        db.updateOne("UPDATE " + table + " SET " + set + "updated_at = :rowNow WHERE tenant_id = :tenantId AND id = :rowId", p, "NOT_FOUND", "The record was not found.");
    }
}
