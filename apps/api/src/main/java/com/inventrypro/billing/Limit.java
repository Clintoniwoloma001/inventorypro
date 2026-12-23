package com.inventrypro.billing;

/** Countable plan limits. -1 means unlimited. */
public enum Limit {
    MAX_BRANCHES("branches", 0), MAX_USERS("users", 0),
    /** Plans that say nothing about storage do not limit it. */
    MAX_STORAGE_MB("MB of file storage", -1);

    public final String noun;
    public final long whenUnset;

    Limit(String noun, long whenUnset) {
        this.noun = noun;
        this.whenUnset = whenUnset;
    }
}
