package org.remus.giteabot.review.structured.model;

import java.util.List;

/**
 * An exact replacement for lines of the pull request head that fixes a finding. The lines come from
 * the pull request's diff ({@code DiffLineLocator}), never from line numbers the model named.
 *
 * @param path        repository-relative path of the file at the head
 * @param oldPath     the file's path before the change; differs from {@code path} for a renamed file
 * @param startLine   first replaced line of the head, 1-based
 * @param endLine     last replaced line of the head, inclusive
 * @param oldEndLine  line of the base that {@code endLine} corresponds to, or {@code null} when the
 *                    pull request added that line
 * @param original    the replaced lines as they are at the head, without a trailing newline
 * @param replacement the new lines without a trailing newline; empty to delete the original lines
 */
public record CodeSuggestion(
        String path,
        String oldPath,
        int startLine,
        int endLine,
        Integer oldEndLine,
        String original,
        String replacement) {

    /** Whether both suggest the same change to the same file, wherever its lines are by now. */
    public boolean sameChange(CodeSuggestion other) {
        return other != null && path.equals(other.path) && original.equals(other.original)
                && replacement.equals(other.replacement);
    }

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
