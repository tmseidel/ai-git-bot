package org.remus.giteabot.util;

import java.util.regex.Pattern;

/** Checks whether a string is a number, for arguments that arrive as text. */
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
}
