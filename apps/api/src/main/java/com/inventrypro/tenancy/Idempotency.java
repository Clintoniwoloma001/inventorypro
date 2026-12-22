package com.inventrypro.tenancy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.security.Tokens;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

import static com.inventrypro.common.SqlRows.map;

/**
 * Runs a financial operation at most once per (tenant, operation, key).
 *
 * <p>The key row is written in the same transaction as the operation. A concurrent duplicate blocks on that row and then
 * replays the stored result; if the first attempt rolled back, its key disappears with it and the retry runs normally.
 * MySQL deadlocks roll back the whole transaction, so retrying them here is safe.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class Idempotency {
    private static final int ATTEMPTS = 4;
    private final TenantDb db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public <T> T run(String operation, String key, Object request, Class<T> resultType, Supplier<T> work) {
        if (key == null || key.length() < 8 || key.length() > 100) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Send an Idempotency-Key header of 8 to 100 characters.");
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(s -> once(operation, key, request, resultType, work));
            } catch (PessimisticLockingFailureException e) {
                if (attempt == ATTEMPTS) throw e;
                log.info("Lock conflict in {}, attempt {}", operation, attempt);
                pause(attempt);
            }
        }
    }

    private <T> T once(String operation, String key, Object request, Class<T> type, Supplier<T> work) {
        String hash = Tokens.sha256(write(request));
        var id = map("op", operation, "k", key);
        int inserted = db.update("""
                INSERT INTO idempotency_keys (tenant_id, operation, idem_key, request_hash, created_at)
                VALUES (:tenantId, :op, :k, :hash, :now) ON CONFLICT DO NOTHING""", map("op", operation, "k", key, "hash", hash, "now", Clock.now()));
        if (inserted == 0) {
            Row prior = db.require("Request", """
                    SELECT request_hash, response_body FROM idempotency_keys
                     WHERE tenant_id = :tenantId AND operation = :op AND idem_key = :k FOR SHARE""", id);
            if (!hash.equals(prior.str("requestHash"))) {
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This request key was already used for different details.");
            }
            return read(prior.str("responseBody"), type);
        }
        T result = work.get();
        db.update("UPDATE idempotency_keys SET response_body = :body WHERE tenant_id = :tenantId AND operation = :op AND idem_key = :k",
                map("body", write(result), "op", operation, "k", key));
        return result;
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(40L * attempt + (long) (Math.random() * 60));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T read(String s, Class<T> type) {
        try {
            return json.readValue(s, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
