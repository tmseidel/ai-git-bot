package org.remus.giteabot.util;

import java.util.regex.Matcher;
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

    /** Appends {@code content} to {@code sb} in a fence tagged {@code language}. */
    public static void append(StringBuilder sb, String language, String content) {
        String text = content == null ? "" : content;
        int longest = 0;
        Matcher m = BACKTICKS.matcher(text);
        while (m.find()) {
            longest = Math.max(longest, m.group().length());
        }
        String fence = "`".repeat(Math.max(3, longest + 1));
        sb.append(fence).append(language == null ? "" : language).append('\n').append(text);
        if (!text.endsWith("\n")) {
            sb.append('\n');
        }
        sb.append(fence).append('\n');
    }
}
