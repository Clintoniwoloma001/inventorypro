package com.inventrypro.common;

/** What a posting endpoint returns, and what an idempotent replay returns again. */
public record DocRef(long id, String number) {}
