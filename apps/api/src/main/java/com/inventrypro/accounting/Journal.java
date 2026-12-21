package com.inventrypro.accounting;

import com.inventrypro.common.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** A journal being prepared for posting. Zero amounts are dropped, so callers can state every possible line. */
public final class Journal {
    public enum Type { STANDARD, OPENING, ADJUSTING, REVERSAL, CLOSING }

    record Line(Long accountId, SystemAccount system, long branchId, BigDecimal debit, BigDecimal credit, String description, String partyType, Long partyId) {}

    final LocalDate date;
    final Type type;
    final String sourceType;
    final long sourceId;
    final String event;
    final String number;
    final String memo;
    final List<Line> lines = new ArrayList<>();
    Long reversalOf;
    private String partyType;
    private Long partyId;

    private Journal(LocalDate date, Type type, String sourceType, long sourceId, String event, String number, String memo) {
        this.date = date;
        this.type = type;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.event = event;
        this.number = number;
        this.memo = memo;
    }

    /** (sourceType, sourceId, event) identifies the business event; posting the same one twice is rejected by the database. */
    public static Journal of(LocalDate date, String sourceType, long sourceId, String event, String number, String memo) {
        return new Journal(date, Type.STANDARD, sourceType, sourceId, event, number, memo);
    }

    public static Journal of(Type type, LocalDate date, String sourceType, long sourceId, String event, String number, String memo) {
        return new Journal(date, type, sourceType, sourceId, event, number, memo);
    }

    /** Applies to the lines added after this call. */
    public Journal party(String type, Long id) {
        partyType = id == null ? null : type;
        partyId = id;
        return this;
    }

    public Journal dr(SystemAccount a, long branch, BigDecimal amount, String description) {
        return add(null, a, branch, amount, description);
    }

    public Journal cr(SystemAccount a, long branch, BigDecimal amount, String description) {
        return add(null, a, branch, amount.negate(), description);
    }

    public Journal dr(long account, long branch, BigDecimal amount, String description) {
        return add(account, null, branch, amount, description);
    }

    public Journal cr(long account, long branch, BigDecimal amount, String description) {
        return add(account, null, branch, amount.negate(), description);
    }

    /** Positive is a debit, negative is a credit. Amounts must already be rounded; a hidden fraction is a bug. */
    private Journal add(Long account, SystemAccount system, long branch, BigDecimal signed, String description) {
        if (!Money.eq(signed, Money.of(signed))) throw new IllegalArgumentException("Unrounded journal amount " + signed);
        if (signed.signum() != 0) {
            lines.add(new Line(account, system, branch, Money.of(signed.max(BigDecimal.ZERO)), Money.of(signed.negate().max(BigDecimal.ZERO)),
                    description, partyType, partyId));
        }
        return this;
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }
}
