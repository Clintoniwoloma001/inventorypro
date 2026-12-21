package com.inventrypro.files;

/**
 * Where file bytes live. Chosen by {@code app.storage.provider}: {@code local} (a folder, by default a Docker volume) or
 * {@code s3} (any S3-compatible bucket). Keys are always created by {@link StoredFileService} and start with the business's
 * folder; nothing outside the store is ever read or written.
 */
public interface FileStorage {
    void put(String key, byte[] bytes, String contentType);

    byte[] get(String key);

    void delete(String key);
}
