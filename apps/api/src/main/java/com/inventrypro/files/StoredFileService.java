package com.inventrypro.files;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static com.inventrypro.common.SqlRows.map;

/**
 * A business's files: the bytes in {@link FileStorage} under {@code tenants/<business>/<category>/}, the record in
 * {@code stored_files}. Every lookup is by the signed-in business, so one business can never read another's files.
 */
@Service
@RequiredArgsConstructor
public class StoredFileService {
    private final TenantDb db;
    private final FileStorage storage;
    private final com.inventrypro.billing.EntitlementService entitlements;

    public record Stored(long id, String key, String contentType, long sizeBytes, String sha256) {}

    public Stored save(String category, String originalName, String contentType, String extension, byte[] bytes) {
        entitlements.requireStorage(bytes.length);
        String key = "tenants/" + TenantContext.require() + "/" + category.toLowerCase() + "/" + UUID.randomUUID() + "." + extension;
        storage.put(key, bytes, contentType);
        String sha = sha256(bytes);
        long id = db.insert("stored_files", map("category", category, "storage_key", key, "original_name", originalName == null ? "upload" : clip(originalName),
                "content_type", contentType, "size_bytes", (long) bytes.length, "sha256", sha, "created_by", Principals.userIdOrNull(),
                "created_at", Clock.now(), "updated_at", Clock.now()));
        return new Stored(id, key, contentType, bytes.length, sha);
    }

    /** The file's record, if it belongs to this business, has this category and has not been deleted. */
    public Row find(long id, String category) {
        return db.one("""
                SELECT id, storage_key, original_name, content_type, size_bytes, sha256, created_at FROM stored_files
                 WHERE tenant_id = :tenantId AND id = :id AND category = :c AND deleted_at IS NULL""", map("id", id, "c", category))
                .orElseThrow(() -> ApiException.notFound("File"));
    }

    public byte[] read(long id, String category) {
        return storage.get(find(id, category).str("storageKey"));
    }

    /** Marks the file deleted and removes its bytes. */
    public void delete(long id) {
        db.one("SELECT storage_key FROM stored_files WHERE tenant_id = :tenantId AND id = :id AND deleted_at IS NULL", map("id", id)).ifPresent(f -> {
            db.update("UPDATE stored_files SET deleted_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", id));
            storage.delete(f.str("storageKey"));
        });
    }

    private static String clip(String s) {
        String name = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
