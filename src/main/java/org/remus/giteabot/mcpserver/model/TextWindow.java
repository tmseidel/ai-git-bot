package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A window of a text that is read in parts: {@code length} is the whole text's length; when more
 * follows the window, {@code truncated} is set and {@code nextOffset} is where to continue.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TextWindow(int length, Integer offset, Integer returned, Boolean truncated, Integer nextOffset,
                         String content) {

    /** {@code limit} characters of {@code text} from {@code offset}; only a length of 0 for {@code null}. */
    public static TextWindow of(String text, int offset, int limit) {
        if (text == null) {
            return lengthOnly(0);
        }
        int from = Math.min(offset, text.length());
        int to = (int) Math.min((long) from + limit, text.length());
        boolean more = to < text.length();
        return new TextWindow(text.length(), from, to - from, more ? true : null, more ? to : null,
                text.substring(from, to));
    }

    /** The length of a text without any of its content. */
    public static TextWindow lengthOnly(int length) {
        return new TextWindow(length, null, null, null, null, null);
    }
}
