package org.remus.giteabot.util;

import java.util.Locale;
import java.util.regex.Pattern;

/** Character-level helpers for text that is cut down to a budget or flattened for display. */
public final class TextSupport {

    /** The single-character ellipsis most truncating callers append. */
    public static final String ELLIPSIS = "…";

    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");

    private TextSupport() {
    }

    /**
     * Cuts to at most {@code maxChars} characters without leaving half of a surrogate pair behind.
     *
     * <p>{@code substring} counts Java chars, so it can end between a high and a low surrogate; the
     * lone half then shows up as a replacement character wherever the text lands. A cut that would
     * end on a high surrogate stops one char earlier, so the result stays within the cap and remains
     * well-formed. A budget of zero or less yields the empty string.</p>
     */
    public static String cutAtCodePoint(String value, int maxChars) {
        if (value == null || maxChars <= 0) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(maxChars - 1)) ? maxChars - 1 : maxChars;
        return value.substring(0, end);
    }

    /** {@link #truncate(String, int, String)} without a marker: a plain cut, for bounded columns. */
    public static String truncate(String value, int maxChars) {
        return truncate(value, maxChars, "");
    }

    /** {@link #truncate(String, int, String)} with {@link #ELLIPSIS} as the marker. */
    public static String abbreviate(String value, int maxChars) {
        return truncate(value, maxChars, ELLIPSIS);
    }

    /**
     * Keeps {@code value} as is when it has at most {@code maxChars} characters; otherwise cuts it to
     * {@code maxChars} (see {@link #cutAtCodePoint}) and appends {@code suffix}, so the result can be
     * longer than {@code maxChars} by the suffix. {@code null} stays {@code null}.
     */
    public static String truncate(String value, int maxChars, String suffix) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return cutAtCodePoint(value, maxChars) + suffix;
    }

    /**
     * Like {@link #truncate}, but the suffix counts against the budget: the result never has more
     * than {@code maxChars} characters, for values that land in a bounded column or field.
     */
    public static String fitWithin(String value, int maxChars, String suffix) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return cutAtCodePoint(value, maxChars - suffix.length()) + suffix;
    }

    /** Folds every whitespace run (line breaks included) into one space and strips the ends; {@code null} is "". */
    public static String collapseWhitespace(String value) {
        return value == null ? "" : WHITESPACE_RUN.matcher(value).replaceAll(" ").strip();
    }

    /** True for {@code null} and for strings of only whitespace. */
    public static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** {@code value} in lower case (root locale), or {@code null} for {@code null}. */
    public static String lowerOrNull(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    /** {@code value}, or "" for {@code null}. */
    public static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** {@code value} stripped, or {@code null} for {@code null} and for strings of only whitespace. */
    public static String blankToNull(String value) {
        return isBlank(value) ? null : value.strip();
    }

    /** The first line of {@code value} that is not blank, stripped; {@code null} when there is none. */
    public static String firstLine(String value) {
        return value == null ? null : value.lines().filter(line -> !line.isBlank()).map(String::strip)
                .findFirst().orElse(null);
    }
}
