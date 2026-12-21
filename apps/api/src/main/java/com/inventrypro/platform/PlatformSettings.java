package com.inventrypro.platform;

import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Non-secret, admin-editable platform settings. Secrets stay in environment variables. */
@Component
@RequiredArgsConstructor
public class PlatformSettings {
    private final NamedParameterJdbcTemplate jdbc;

    public String get(String key, String fallback) {
        return jdbc.queryForList("SELECT setting_value FROM platform_settings WHERE setting_key = :k", Map.of("k", key), String.class)
                .stream().findFirst().orElse(fallback);
    }

    public int integer(String key, int fallback) {
        try {
            return Integer.parseInt(get(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public List<Row> all() {
        return jdbc.query("SELECT setting_key, setting_value, description, updated_at FROM platform_settings ORDER BY setting_key", SqlRows.MAPPER);
    }

    public boolean set(String key, String value, Long adminId) {
        return jdbc.update("UPDATE platform_settings SET setting_value = :v, updated_by = :a, updated_at = :now WHERE setting_key = :k",
                SqlRows.bind(map("v", value, "a", adminId, "now", Clock.now(), "k", key))) == 1;
    }
}
