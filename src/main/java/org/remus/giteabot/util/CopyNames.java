package org.remus.giteabot.util;

import java.util.function.Predicate;

/** Names for copies of admin entries whose name column is unique. */
public final class CopyNames {

    /** The length of the {@code name} columns the copies are stored in. */
    public static final int MAX_LENGTH = 255;

    private static final String PREFIX = "Copy of ";

    private CopyNames() {
    }

    /**
     * Returns the first free name of {@code "Copy of <base>"}, {@code "Copy of <base> (2)"},
     * {@code "Copy of <base> (3)"}, … that fits {@link #MAX_LENGTH}.
     *
     * <p>The base name is shortened, never the prefix or the counter, so copies of a long name
     * still save and stay distinguishable. {@code taken} is asked once per candidate.</p>
     */
    public static String unique(String base, Predicate<String> taken) {
        String name = base == null ? "" : base;
        String candidate = fit(name, "");
        int suffix = 2;
        while (taken.test(candidate)) {
            candidate = fit(name, " (" + suffix + ")");
            suffix++;
        }
        return candidate;
    }

    private static String fit(String base, String suffix) {
        int budget = MAX_LENGTH - PREFIX.length() - suffix.length();
        return PREFIX + TextSupport.cutAtCodePoint(base, budget) + suffix;
    }
}
