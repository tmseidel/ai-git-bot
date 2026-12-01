package org.remus.giteabot.util;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Number checks and conversions for values that arrive as text or as untyped JSON/map values. */
public final class NumberSupport {

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private NumberSupport() {
    }

    /** True for anything {@link Integer#parseInt} accepts, including a sign. */
    public static boolean isInteger(String value) {
        try {
            Integer.parseInt(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** True for a non-empty run of ASCII digits (no sign, any length). */
    public static boolean isDigits(String value) {
        return value != null && DIGITS.matcher(value).matches();
    }

    /** The value of a {@link Number} as {@code long}; {@code null} for anything else (including numeric strings). */
    public static Long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    /** {@code value} as an {@link Integer} when it is a {@link Number} ({@code intValue()}), else {@code null}. */
    public static Integer toInteger(Object value) {
        return value instanceof Number n ? n.intValue() : null;
    }

    /**
     * The value of a {@link Number}, or of its trimmed string form when that parses as an int;
     * {@code fallback} for {@code null}, unparseable values and numbers that are not a whole value
     * in int range ({@code 2.9}, {@code 3_000_000_000L}) — never a truncated or wrapped value.
     */
    public static int toInt(Object value, int fallback) {
        if (value instanceof Number n) {
            try {
                return new BigDecimal(n.toString()).intValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                // fraction, out of int range, NaN or infinity
                return fallback;
            }
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.toString().trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
