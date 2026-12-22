package com.inventrypro.whatsapp;

/** Turns phone numbers as people type them into the international digits WhatsApp uses (no + or spaces). */
public final class PhoneNumbers {
    private PhoneNumbers() {}

    /**
     * {@code 0803 123 4567} with country code 234 becomes {@code 2348031234567}; {@code +44 7700 900123} becomes
     * {@code 447700900123}. Returns null when the result cannot be a WhatsApp number (8 to 15 digits).
     */
    public static String normalise(String raw, String countryCode) {
        if (raw == null) return null;
        String s = raw.trim();
        boolean international = s.startsWith("+");
        String d = s.replaceAll("[^0-9]", "");
        if (d.isEmpty()) return null;
        String cc = countryCode == null || countryCode.isBlank() ? "234" : countryCode.replaceAll("[^0-9]", "");
        if (!international) {
            if (d.startsWith("00")) d = d.substring(2);
            else if (d.startsWith("0")) d = cc + d.substring(1);
            else if (!d.startsWith(cc) && d.length() <= 10) d = cc + d;
        }
        return d.length() >= 8 && d.length() <= 15 ? d : null;
    }
}
