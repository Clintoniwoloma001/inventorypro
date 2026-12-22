package com.inventrypro.tenancy;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.Principals;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The only route to hand-written SQL on tenant data.
 *
 * <p>Every statement must reference {@code :tenantId}; the value always comes from {@link TenantContext} and callers
 * cannot supply it. Statements without it are rejected before reaching the database. Inserts are stamped automatically.
 */
@Component
@RequiredArgsConstructor
public class TenantDb {
    private static final int MAX_PAGE = 200;

    private final NamedParameterJdbcTemplate jdbc;
    private final EntityManager em;

    public List<Row> list(String sql, Map<String, ?> params) {
        return jdbc.query(sql, prepare(sql, params), SqlRows.MAPPER);
    }

    public List<Row> list(String sql) {
        return list(sql, Map.of());
    }

    public Optional<Row> one(String sql, Map<String, ?> params) {
        return list(sql, params).stream().findFirst();
    }

    public Row require(String what, String sql, Map<String, ?> params) {
        return one(sql, params).orElseThrow(() -> ApiException.notFound(what));
    }

    public BigDecimal decimal(String sql, Map<String, ?> params) {
        BigDecimal v = jdbc.queryForObject(sql, prepare(sql, params), BigDecimal.class);
        return v == null ? BigDecimal.ZERO : v;
    }

    public long count(String sql, Map<String, ?> params) {
        Long v = jdbc.queryForObject(sql, prepare(sql, params), Long.class);
        return v == null ? 0 : v;
    }

    public PageResult page(String select, String fromWhere, String orderBy, Map<String, ?> params, int page, int size) {
        int s = Math.min(Math.max(size, 1), MAX_PAGE);
        int p = Math.max(page, 0);
        long total = count("SELECT COUNT(*) " + fromWhere, params);
        Map<String, Object> all = new LinkedHashMap<>(params);
        all.put("limit", s);
        all.put("offset", (long) p * s);
        List<Row> items = total == 0 ? List.of()
                : list("SELECT " + select + " " + fromWhere + " ORDER BY " + orderBy + " LIMIT :limit OFFSET :offset", all);
        return new PageResult(items, total, p, s);
    }

    public int update(String sql, Map<String, ?> params) {
        return jdbc.update(sql, prepare(sql, params));
    }

    /** Updates exactly one row or fails; used for guarded state changes such as "... AND status = 'DRAFT'". */
    public void updateOne(String sql, Map<String, ?> params, String code, String message) {
        if (update(sql, params) != 1) throw ApiException.conflict(code, message);
    }

    /** Inserts a row stamped with the current tenant and returns its id. */
    public long insert(String table, Map<String, ?> columns) {
        if (columns.containsKey("tenant_id")) throw new IllegalArgumentException("tenant_id is set from context");
        Map<String, Object> all = new LinkedHashMap<>(columns);
        all.put("tenant_id", TenantContext.require());
        String cols = String.join(", ", all.keySet());
        String vals = all.keySet().stream().map(c -> ":" + c).collect(Collectors.joining(", "));
        flush();
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("INSERT INTO " + table + " (" + cols + ") VALUES (" + vals + ")",
                new MapSqlParameterSource(SqlRows.bind(all)), keys);
        // PostgreSQL returns the whole inserted row as "generated keys"; tables without an id column give 0.
        if (keys.getKeyList().isEmpty()) return 0;
        Object id = keys.getKeyList().getFirst().get("id");
        return id instanceof Number n ? n.longValue() : 0;
    }

    /** Insert for business documents, adding created_by / created_at / updated_at. */
    public long insertDoc(String table, Map<String, ?> columns) {
        Map<String, Object> all = new LinkedHashMap<>(columns);
        all.put("created_by", Principals.userIdOrNull());
        all.put("created_at", Clock.now());
        all.put("updated_at", Clock.now());
        return insert(table, all);
    }

    private MapSqlParameterSource prepare(String sql, Map<String, ?> params) {
        if (!sql.contains(":tenantId")) throw new IllegalStateException("SQL is not tenant scoped: " + sql);
        if (params.containsKey("tenantId")) throw new IllegalStateException("tenantId is set from context");
        flush();
        MapSqlParameterSource source = new MapSqlParameterSource(SqlRows.bind(params));
        source.addValue("tenantId", TenantContext.require());
        return source;
    }

    /** Pending entity changes must be visible to SQL in the same transaction. */
    private void flush() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            em.flush();
        }
    }
}
