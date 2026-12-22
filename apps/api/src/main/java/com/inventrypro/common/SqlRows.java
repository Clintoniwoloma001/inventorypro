package com.inventrypro.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.postgresql.util.PGobject;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.JdbcUtils;

import java.sql.ResultSetMetaData;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

/** Shared conversions between SQL values and the Java types used by the application. */
public final class SqlRows {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public static final RowMapper<Row> MAPPER = (rs, n) -> {
        ResultSetMetaData md = rs.getMetaData();
        Row row = new Row();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            String key = JdbcUtils.convertUnderscoreNameToPropertyName(JdbcUtils.lookupColumnName(md, i));
            Object v = rs.getObject(i);
            if (v instanceof LocalDateTime t) v = t.toInstant(ZoneOffset.UTC);
            else if (v instanceof java.sql.Timestamp t) v = t.toLocalDateTime().toInstant(ZoneOffset.UTC);
            else if (v instanceof java.sql.Date d) v = d.toLocalDate();
            else if (v instanceof PGobject pg && pg.getType() != null && pg.getType().startsWith("json")) v = pg.getValue() == null ? null : parse(pg.getValue());
            row.put(key, v);
        }
        return row;
    };

    private SqlRows() {}

    static Object parse(String s) {
        try {
            return JSON.readTree(s);
        } catch (JsonProcessingException e) {
            return s;
        }
    }

    /** A value for a jsonb column. */
    public static PGobject json(Object o) {
        if (o == null) return null;
        try {
            return jsonb(JSON.writeValueAsString(o));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Already-serialised JSON text, for a jsonb column. */
    public static PGobject jsonb(String text) {
        if (text == null) return null;
        try {
            PGobject pg = new PGobject();
            pg.setType("jsonb");
            pg.setValue(text);
            return pg;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Object bind(Object v) {
        if (v instanceof Enum<?> e) return e.name();
        if (v instanceof Instant i) return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
        return v;
    }

    public static Map<String, Object> bind(Map<String, ?> params) {
        Map<String, Object> out = new HashMap<>();
        params.forEach((k, v) -> out.put(k, bind(v)));
        return out;
    }

    /** Alternating key, value arguments; unlike Map.of this allows nulls. */
    public static Map<String, Object> map(Object... kv) {
        if (kv.length % 2 != 0) throw new IllegalArgumentException("Odd number of arguments");
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    public static LocalDate orToday(LocalDate d, String zone) {
        return d != null ? d : Clock.today(zone);
    }
}
