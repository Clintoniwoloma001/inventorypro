package com.inventrypro.common;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/** Time helper. Timestamps are UTC with microsecond precision, matching DATETIME(6). */
public final class Clock {
    private static final ThreadLocal<Duration> SHIFT = new ThreadLocal<>();

    private Clock() {}

    public static Instant now() {
        Duration d = SHIFT.get();
        return (d == null ? Instant.now() : Instant.now().plus(d)).truncatedTo(ChronoUnit.MICROS);
    }

    public static LocalDate today(String zone) {
        return LocalDate.ofInstant(now(), ZoneId.of(zone));
    }

    /** Runs work on this thread as though it were an earlier time. Only the demo hospital uses it, to have a past to look at. */
    public static void earlier(Instant when, Runnable work) {
        if (when.isAfter(Instant.now())) throw new IllegalArgumentException("Only an earlier time");
        SHIFT.set(Duration.between(Instant.now(), when));
        try {
            work.run();
        } finally {
            SHIFT.remove();
        }
    }

    public static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
