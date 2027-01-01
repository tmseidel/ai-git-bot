package org.remus.giteabot.util;

import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * Quotes untrusted text (pull request content, model-written findings, diffs) for a prompt as a
 * fenced data block whose fence is longer than any backtick run inside the text, so the text
 * cannot close the block and pose as instructions.
 */
public final class DataFences {

    private static final Pattern BACKTICKS = Pattern.compile("`+");

    private DataFences() {
    }

    /** A fence longer than any backtick run of the content, which therefore cannot close it. */
    public static String fenceFor(String content) {
        int longest = BACKTICKS.matcher(content).results().map(MatchResult::group)
                .mapToInt(String::length).max().orElse(0);
        return "`".repeat(Math.max(3, longest + 1));
    }

    /** Appends {@code content} to {@code sb} in a fence tagged {@code language}. */
    public static void append(StringBuilder sb, String language, String content) {
        String text = content == null ? "" : content;
        String fence = fenceFor(text);
        sb.append(fence).append(language == null ? "" : language).append('\n').append(text);
        if (!text.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append(fence).append('\n');
    }
}
