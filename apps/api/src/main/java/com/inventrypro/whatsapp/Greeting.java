package com.inventrypro.whatsapp;

import java.time.LocalDate;
import java.time.MonthDay;

/** The greetings a business can turn on, with their day and a message to start from. */
public enum Greeting {
    BIRTHDAY("Birthday", "Happy birthday, {name}! 🎂 Everyone at {business} wishes you good health, joy and a wonderful year ahead. Thank you for being our customer.", null),
    NEW_MONTH("Happy new month", "Happy new month, {name}! May {month} bring you good news and good business. Thank you for choosing {business}.", null),
    NEW_YEAR("New Year", "Happy New Year, {name}! 🎉 Thank you for your support last year. All of us at {business} wish you a prosperous new year.", MonthDay.of(1, 1)),
    VALENTINE("Valentine's Day", "Happy Valentine's Day, {name}! ❤️ With love and thanks from all of us at {business}.", MonthDay.of(2, 14)),
    EASTER("Easter", "Happy Easter, {name}! May this season bring you peace, hope and joy. From all of us at {business}.", null),
    EID_FITR("Eid al-Fitr (Sallah)", "Eid Mubarak, {name}! 🌙 May your prayers be accepted and your home be filled with joy. From all of us at {business}.", null),
    EID_ADHA("Eid al-Adha (Sallah)", "Eid Mubarak, {name}! 🌙 Wishing you and your family a blessed Eid al-Adha. From all of us at {business}.", null),
    INDEPENDENCE("Independence Day", "Happy Independence Day, {name}! 🇳🇬 Thank you for building with us. From all of us at {business}.", MonthDay.of(10, 1)),
    CHRISTMAS("Christmas", "Merry Christmas, {name}! 🎄 Thank you for your support this year. {business} wishes you and your family a joyful season.", MonthDay.of(12, 25)),
    CUSTOM("Your own day", "Hello {name}, ", null);

    final String label;
    final String message;
    private final MonthDay fixed;

    Greeting(String label, String message, MonthDay fixed) {
        this.label = label;
        this.message = message;
        this.fixed = fixed;
    }

    /** Eid follows the moon and is announced each year, so the business enters the date, as it does for its own days. */
    boolean needsDate() {
        return this == EID_FITR || this == EID_ADHA || this == CUSTOM;
    }

    /** Whether it goes out on this day. A birthday is each customer's own, so it is always looked up. */
    boolean on(LocalDate day, LocalDate chosen) {
        if (this == BIRTHDAY) return true;
        if (needsDate()) return day.equals(chosen);
        if (this == NEW_MONTH) return day.getDayOfMonth() == 1;
        if (this == EASTER) return day.equals(easter(day.getYear()));
        return MonthDay.from(day).equals(fixed);
    }

    /** The next day it goes out, counting today; null for birthdays and for a date that is missing or past. */
    LocalDate next(LocalDate today, LocalDate chosen) {
        if (this == BIRTHDAY) return null;
        if (needsDate()) return chosen == null || chosen.isBefore(today) ? null : chosen;
        if (this == NEW_MONTH) return today.getDayOfMonth() == 1 ? today : today.withDayOfMonth(1).plusMonths(1);
        LocalDate d = this == EASTER ? easter(today.getYear()) : fixed.atYear(today.getYear());
        return !d.isBefore(today) ? d : this == EASTER ? easter(today.getYear() + 1) : fixed.atYear(today.getYear() + 1);
    }

    /** Western Easter Sunday (the anonymous Gregorian algorithm). */
    static LocalDate easter(int y) {
        int a = y % 19, b = y / 100, c = y % 100, d = b / 4, e = b % 4, f = (b + 8) / 25, g = (b - f + 1) / 3, h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7, m = (a + 11 * h + 22 * l) / 451, n = h + l - 7 * m + 114;
        return LocalDate.of(y, n / 31, n % 31 + 1);
    }
}
