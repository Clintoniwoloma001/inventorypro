package com.inventrypro.tenancy;

import java.util.function.Supplier;

/**
 * The tenant for the current unit of work. It is set from the authenticated session by the security filter, or
 * explicitly by trusted platform code (registration, scheduled jobs). It is never read from request input.
 */
public final class TenantContext {
    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private TenantContext() {}

    public static Long get() {
        return CURRENT.get();
    }

    public static long require() {
        Long id = CURRENT.get();
        if (id == null) throw new IllegalStateException("No tenant in context");
        return id;
    }

    public static void set(Long tenantId) {
        if (tenantId == null) CURRENT.remove();
        else CURRENT.set(tenantId);
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** Must wrap the start of the transaction, because Hibernate binds the tenant when the session opens. */
    public static <T> T callAs(long tenantId, Supplier<T> work) {
        Long previous = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            return work.get();
        } finally {
            set(previous);
        }
    }

    public static void runAs(long tenantId, Runnable work) {
        callAs(tenantId, () -> {
            work.run();
            return null;
        });
    }
}
