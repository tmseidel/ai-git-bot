package org.remus.giteabot.util;

import static org.assertj.core.api.Assertions.assertThat;

/** Assertions for prompts that quote untrusted text with {@link DataFences}. */
public final class DataFenceAssertions {

    private DataFenceAssertions() {
    }

    /**
     * Asserts that the line holding {@code needle} lies inside a data fence: an opening fence line
     * (three or more backticks plus an optional language) not yet closed by the same backticks,
     * longer than any backtick run on that line.
     */
    public static void assertInsideFence(String text, String needle) {
        int at = text.indexOf(needle);
        assertThat(at).as("kickoff contains %s", needle).isGreaterThanOrEqualTo(0);
        String open = null;
        for (String line : text.substring(0, text.lastIndexOf('\n', at) + 1).split("\n")) {
            if (open == null && line.matches("`{3,}\\w*")) {
                open = line.replaceAll("\\w+$", "");
            } else if (open != null && line.equals(open)) {
                open = null;
            }
        }
        assertThat(open).as("%s must be inside a data fence", needle).isNotNull();
        int end = text.indexOf('\n', at);
        String needleLine = text.substring(text.lastIndexOf('\n', at) + 1, end < 0 ? text.length() : end);
        assertThat(open.length()).isGreaterThan(longestBacktickRun(needleLine));
    }

    private static int longestBacktickRun(String s) {
        int longest = 0;
        int current = 0;
        for (char c : s.toCharArray()) {
            current = c == '`' ? current + 1 : 0;
            longest = Math.max(longest, current);
        }
        return longest;
    }
}
