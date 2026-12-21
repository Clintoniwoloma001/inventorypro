package com.inventrypro.billing;

/** Countable plan limits. -1 means unlimited. */
public enum Limit {
    MAX_BRANCHES("branches"), MAX_USERS("users");

    public final String noun;

    Limit(String noun) {
        this.noun = noun;
    }
}
