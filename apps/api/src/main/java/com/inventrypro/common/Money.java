package com.inventrypro.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Decimal rules for the whole platform: money 2 dp, quantities 4 dp, unit costs 6 dp, HALF_UP. */
public final class Money {
    public static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private Money() {}

    public static BigDecimal of(BigDecimal v) {
        return v == null ? ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal qty(BigDecimal v) {
        return v == null ? BigDecimal.ZERO.setScale(4) : v.setScale(4, RoundingMode.HALF_UP);
    }

    public static BigDecimal times(BigDecimal a, BigDecimal b) {
        return of(a.multiply(b));
    }

    public static BigDecimal unitCost(BigDecimal value, BigDecimal quantity) {
        return quantity.signum() == 0 ? BigDecimal.ZERO.setScale(6) : value.divide(quantity, 6, RoundingMode.HALF_UP);
    }

    /** value x part / whole, rounded once at the end. */
    public static BigDecimal share(BigDecimal value, BigDecimal part, BigDecimal whole) {
        return part.compareTo(whole) == 0 ? of(value) : value.multiply(part).divide(whole, 2, RoundingMode.HALF_UP);
    }

    public static BigDecimal percent(BigDecimal amount, BigDecimal percent) {
        return amount.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    /** Strips tax out of a tax-inclusive amount, returning the net. */
    public static BigDecimal netOfInclusive(BigDecimal gross, BigDecimal percent) {
        return gross.multiply(HUNDRED).divide(HUNDRED.add(percent), 2, RoundingMode.HALF_UP);
    }

    public static boolean positive(BigDecimal v) {
        return v != null && v.signum() > 0;
    }

    public static boolean isZero(BigDecimal v) {
        return v == null || v.signum() == 0;
    }

    public static boolean eq(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) == 0;
    }

    public static boolean whole(BigDecimal v) {
        return v.stripTrailingZeros().scale() <= 0;
    }
}
