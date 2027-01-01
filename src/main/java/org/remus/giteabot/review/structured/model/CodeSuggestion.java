package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * An exact replacement for lines of the pull request head that fixes a finding. The lines come from
 * the pull request's diff ({@code DiffLineLocator}), never from line numbers the model named.
 *
 * @param path        repository-relative path of the file at the head
 * @param startLine   first replaced line of the head, 1-based
 * @param endLine     last replaced line of the head, inclusive
 * @param original    the replaced lines as they are at the head, without a trailing newline
 * @param replacement the new lines without a trailing newline; empty to delete the original lines
 */
public record CodeSuggestion(
        String path,
        int startLine,
        int endLine,
        String original,
        String replacement) {

    /** The change as the body of a diff hunk: every original line removed, every new line added. */
    public String toDiff() {
        StringBuilder out = new StringBuilder();
        lines(original).forEach(line -> out.append('-').append(line).append('\n'));
        lines(replacement).forEach(line -> out.append('+').append(line).append('\n'));
        return out.toString();
    }

    /** The lines of a text without a trailing newline, keeping blank lines at its end. */
    public static List<String> lines(String text) {
        return text.isEmpty() ? List.of() : List.of(text.split("\n", -1));
    }
}
