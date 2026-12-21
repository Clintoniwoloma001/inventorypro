package com.inventrypro.billing;

import com.inventrypro.common.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;

public enum BillingCycle {
    MONTHLY, ANNUAL,
    /** Granted by a platform administrator: no periods, no invoices, nothing to renew. */
    LIFETIME;

    /** Calendar-aware: one month after 31 January is the last day of February. */
    public Instant advance(Instant from) {
        if (this == LIFETIME) throw new IllegalStateException("A lifetime subscription has no billing period");
        var t = from.atZone(ZoneOffset.UTC);
        return (this == ANNUAL ? t.plusYears(1) : t.plusMonths(1)).toInstant();
    }

    public BigDecimal monthlyEquivalent(BigDecimal price) {
        return switch (this) {
            case LIFETIME -> Money.ZERO;
            case ANNUAL -> price.divide(new BigDecimal(12), 2, RoundingMode.HALF_UP);
            case MONTHLY -> price;
        };
    }

    public boolean purchasable() {
        return this != LIFETIME;
    }
}
