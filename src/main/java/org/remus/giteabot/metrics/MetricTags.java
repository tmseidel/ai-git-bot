package org.remus.giteabot.metrics;

import java.util.Locale;

/** Normalisation of Micrometer tag values, so a tag never carries {@code null} or mixed-case variants. */
public final class MetricTags {

    /** The tag value for a missing or blank input. */
    public static final String UNKNOWN = "unknown";

    private MetricTags() {
    }

    /** Trimmed and lower-cased; {@link #UNKNOWN} for {@code null} or blank values. */
    public static String normalise(String value) {
        if (value == null || value.isBlank()) {
            return UNKNOWN;
        }
        return value.trim().toLowerCase(Locale.ROOT);
    }
}
