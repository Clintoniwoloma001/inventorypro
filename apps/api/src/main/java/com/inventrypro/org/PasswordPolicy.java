package com.inventrypro.org;

import com.inventrypro.common.ApiException;

import java.util.Locale;
import java.util.Set;

/** Length over composition rules, plus a block on the most guessable choices. */
public final class PasswordPolicy {
    private static final Set<String> COMMON = Set.of("password", "password1", "password12", "password123", "1234567890", "12345678910",
            "qwertyuiop", "letmein123", "welcome123", "admin12345", "inventrypro", "iloveyou12", "abcd123456");

    private PasswordPolicy() {}

    public static void check(String password, String email) {
        String p = password == null ? "" : password;
        if (p.length() < 10) throw weak("Use at least 10 characters.");
        if (p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) throw weak("Use at most 72 characters.");
        String lower = p.toLowerCase(Locale.ROOT);
        String local = email == null ? "" : email.toLowerCase(Locale.ROOT).split("@")[0];
        if (COMMON.contains(lower) || p.chars().distinct().count() < 5) throw weak("That password is too easy to guess.");
        if (local.length() >= 4 && lower.contains(local)) throw weak("Do not use your email address in your password.");
    }

    private static ApiException weak(String message) {
        return ApiException.badRequest("WEAK_PASSWORD", message);
    }
}
