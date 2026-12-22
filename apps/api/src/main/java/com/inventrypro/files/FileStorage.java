package com.inventrypro.files;

/**
 * Where file bytes live. Chosen by {@code app.storage.provider}: {@code local} (a folder, by default a Docker volume),
 * {@code database} (a table, for servers without a permanent disk) or {@code s3} (any S3-compatible bucket). Keys are always created by {@link StoredFileService} and start with the business's
 * folder; nothing outside the store is ever read or written.
 */
public interface FileStorage {
    /** The record is there but its bytes are not, for example after a server without a permanent disk restarted. */
    class MissingFile extends com.inventrypro.common.ApiException {
        public MissingFile() {
            super(org.springframework.http.HttpStatus.NOT_FOUND, "FILE_MISSING", "This file is no longer stored. Upload it again.", java.util.Map.of());
        }
    }

    void put(String key, byte[] bytes, String contentType);

    byte[] get(String key);

    void delete(String key);
}
