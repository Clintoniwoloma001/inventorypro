package com.inventrypro.files;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files in the database, for servers that lose their disk on restart (Vercel). Letterheads and payment pictures are few and
 * at most a few megabytes; a business storing many more should move to a bucket ({@code s3}).
 */
@Component
@ConditionalOnProperty(name = "app.storage.provider", havingValue = "database")
@RequiredArgsConstructor
public class DatabaseFileStorage implements FileStorage {
    private static final Pattern OWNER = Pattern.compile("^tenants/(\\d+)/.+");
    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        Matcher m = OWNER.matcher(key);
        if (!m.matches()) throw new IllegalArgumentException("Invalid storage key");
        jdbc.update("INSERT INTO stored_file_contents (storage_key, tenant_id, content) VALUES (:k, :t, :c) ON CONFLICT (storage_key) DO UPDATE SET content = :c",
                Map.of("k", key, "t", Long.valueOf(m.group(1)), "c", bytes));
    }

    @Override
    public byte[] get(String key) {
        return jdbc.queryForList("SELECT content FROM stored_file_contents WHERE storage_key = :k", Map.of("k", key), byte[].class).stream()
                .findFirst().orElseThrow(MissingFile::new);
    }

    @Override
    public void delete(String key) {
        jdbc.update("DELETE FROM stored_file_contents WHERE storage_key = :k", Map.of("k", key));
    }
}
