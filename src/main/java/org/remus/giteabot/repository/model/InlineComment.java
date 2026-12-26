package org.remus.giteabot.repository.model;

import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * A comment on lines of a pull request's new version, optionally offering their replacement for
 * applying with one click. The lines must be part of the pull request's diff.
 *
 * <p>A comment on the whole file has a line too, for providers that only know comments on lines.</p>
 *
 * @param path          repository-relative path of the file
 * @param oldPath       the file's path before the change; the same as {@code path} unless renamed
 * @param startLine     first commented line, 1-based
 * @param endLine       last commented line, inclusive
 * @param oldEndLine    line of the old version {@code endLine} corresponds to, or {@code null} when
 *                      the pull request added that line
 * @param endLineLength number of characters of the last commented line
 * @param text          the comment (Markdown); shown above the replacement
 * @param replacement   the new lines without a trailing newline, empty to delete the lines;
 *                      {@code null} when the comment offers no replacement
 * @param wholeFile     whether the comment is about the file and not about its lines
 */
public record InlineComment(String path, String oldPath, int startLine, int endLine, Integer oldEndLine,
                            int endLineLength, String text, String replacement, boolean wholeFile) {

    private static final Pattern BACKTICKS = Pattern.compile("`+");

    /** A comment on lines. */
    public InlineComment(String path, String oldPath, int startLine, int endLine, Integer oldEndLine,
                         int endLineLength, String text, String replacement) {
        this(path, oldPath, startLine, endLine, oldEndLine, endLineLength, text, replacement, false);
    }

    /**
     * The text, followed by the replacement, if any, in a fenced block, longer than any backtick run
     * of the code so the code cannot close it.
     *
     * @param infoString what the provider expects after the opening fence, e.g. {@code suggestion}
     */
    public String body(String infoString) {
        if (replacement == null) {
            return text;
        }
        int longestRun = BACKTICKS.matcher(replacement).results().map(MatchResult::group)
                .mapToInt(String::length).max().orElse(0);
        String fence = "`".repeat(Math.max(3, longestRun + 1));
        String code = replacement.isEmpty() ? "" : replacement + "\n";
        return text + "\n\n" + fence + infoString + "\n" + code + fence;
    }
}
