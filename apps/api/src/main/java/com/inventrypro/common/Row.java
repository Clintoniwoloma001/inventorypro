package com.inventrypro.common;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;

/** One result row with camelCase keys. Serialises directly to JSON for read endpoints. */
public class Row extends LinkedHashMap<String, Object> {

    public Long lng(String k) {
        Object v = get(k);
        return v == null ? null : ((Number) v).longValue();
    }

    public int integer(String k) {
        Object v = get(k);
        return v == null ? 0 : ((Number) v).intValue();
    }

    public BigDecimal dec(String k) {
        Object v = get(k);
        if (v == null) return BigDecimal.ZERO;
        return v instanceof BigDecimal b ? b : new BigDecimal(v.toString());
    }

    public String str(String k) {
        Object v = get(k);
        return v == null ? null : v.toString();
    }

    public boolean bool(String k) {
        Object v = get(k);
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    public LocalDate date(String k) {
        return (LocalDate) get(k);
    }

    public Instant instant(String k) {
        return (Instant) get(k);
    }

    public Row with(String k, Object v) {
        put(k, v);
        return this;
    }
}
