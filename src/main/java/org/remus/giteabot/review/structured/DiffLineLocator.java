package org.remus.giteabot.review.structured;

import org.remus.giteabot.review.structured.model.CodeSuggestion;
import org.remus.giteabot.review.structured.model.DiffLine;
import org.remus.giteabot.util.TextSupport;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds lines of the head in the pull request's diff, the only place where Git providers accept
 * comments.
 *
 * <p>The lines a suggested change replaces are found by their exact text, within one hunk. A
 * suggestion is applied with one click, so a miscounted line number would silently damage the file;
 * text that is not found, or found more than once, is refused instead.</p>
 */
public final class DiffLineLocator {

    static final int MAX_LINES = 50;

    private static final Pattern HUNK =
            Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@");
    private static final String FIELD = "suggestion";
    private static final String DEV_NULL = "/dev/null";
    private static final String RENAME_FROM = "rename from ";
    private static final String RENAME_TO = "rename to ";

    /** A line of the head; {@code oldNumber} is {@code null} for a line the pull request added. */
    private record Line(String text, int number, Integer oldNumber) {
    }

    private record ChangedFile(String oldPath, List<List<Line>> hunks) {
    }

    private final Map<String, ChangedFile> files;

    private DiffLineLocator(Map<String, ChangedFile> files) {
        this.files = files;
    }

    /** @param diff the pull request's unified diff */
    public static DiffLineLocator of(String diff) {
        Map<String, ChangedFile> files = new HashMap<>();
        String[] lines = TextSupport.nullToEmpty(diff).split("\n", -1);
        String oldPath = null;
        ChangedFile file = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher hunk = HUNK.matcher(line);
            if (line.startsWith("diff --git ")) {
                file = null;
            } else if (line.startsWith(RENAME_FROM)) {
                oldPath = line.substring(RENAME_FROM.length());
            } else if (line.startsWith(RENAME_TO)) {
                // A file that was only renamed has no other header.
                files.put(line.substring(RENAME_TO.length()), new ChangedFile(oldPath, List.of()));
            } else if (line.startsWith("--- ")) {
                oldPath = path(line, "a/");
            } else if (line.startsWith("+++ ")) {
                String path = path(line, "b/");
                file = new ChangedFile(DEV_NULL.equals(oldPath) ? path : oldPath, new ArrayList<>());
                files.put(path, file);
            } else if (file != null && hunk.find()) {
                i = readHunk(lines, i + 1, hunk, file);
            }
        }
        return new DiffLineLocator(files);
    }

    /**
     * Reads the head's lines of one hunk and returns the index of its last line. The line counts of
     * the header decide where the hunk ends, since a removed {@code -- text} line looks like a file
     * header.
     */
    private static int readHunk(String[] lines, int first, Matcher header, ChangedFile file) {
        int oldNumber = Integer.parseInt(header.group(1));
        int number = Integer.parseInt(header.group(3));
        int oldEnd = oldNumber + count(header.group(2));
        int end = number + count(header.group(4));
        List<Line> hunk = new ArrayList<>();
        int i = first;
        for (; i < lines.length && (oldNumber < oldEnd || number < end); i++) {
            String line = lines[i];
            if (line.startsWith("+")) {
                hunk.add(new Line(line.substring(1), number++, null));
            } else if (line.startsWith("-")) {
                oldNumber++;
            } else if (!line.startsWith("\\")) {
                hunk.add(new Line(line.isEmpty() ? "" : line.substring(1), number++, oldNumber++));
            }
        }
        file.hunks().add(hunk);
        return i - 1;
    }

    private static int count(String group) {
        return group == null ? 1 : Integer.parseInt(group);
    }

    private static String path(String headerLine, String prefix) {
        String path = headerLine.substring(4).split("\t", 2)[0].strip();
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    /**
     * @param oldText complete lines as they are at the pull request's head
     * @param newText the lines to put in their place; empty to delete them
     * @throws InvalidReviewContentException when the text cannot be located exactly once, with a
     *                                       reason the model can act on
     */
    public CodeSuggestion locate(String path, String oldText, String newText) {
        String original = withoutFinalNewline(oldText);
        String replacement = withoutFinalNewline(newText);
        List<String> wanted = CodeSuggestion.lines(original);
        if (original.isBlank()) {
            throw refused("`oldText` must hold the lines to replace");
        }
        if (wanted.size() > MAX_LINES || CodeSuggestion.lines(replacement).size() > MAX_LINES) {
            throw refused("a suggested change may cover at most " + MAX_LINES + " lines");
        }
        if (original.equals(replacement)) {
            throw refused("`newText` is the same as `oldText`");
        }
        ChangedFile file = files.get(path);
        if (file == null) {
            throw refused("'" + path + "' is not changed by this pull request");
        }
        List<List<Line>> matches = file.hunks().stream()
                .flatMap(hunk -> matches(hunk, wanted).stream()).toList();
        if (matches.isEmpty()) {
            throw refused("""
                    `oldText` was not found in the part of the file the pull request's diff shows. Copy \
                    complete lines including their indentation, without diff markers or line numbers""");
        }
        if (matches.size() > 1) {
            throw refused("""
                    `oldText` occurs more than once in the diff of the file. Add neighbouring lines to \
                    `oldText` and `newText` to make it unique""");
        }
        List<Line> match = matches.getFirst();
        if (match.stream().anyMatch(line -> line.text().endsWith("\r"))) {
            throw refused("the file has Windows line endings, which a suggested change would not keep");
        }
        return new CodeSuggestion(path, file.oldPath(), match.getFirst().number(),
                match.getLast().number(), match.getLast().oldNumber(),
                String.join("\n", match.stream().map(Line::text).toList()), replacement);
    }

    /** The last of the given lines that the diff shows; empty when it shows none of them. */
    public Optional<DiffLine> lastShownLine(String path, int startLine, int endLine) {
        ChangedFile file = files.get(path);
        if (file == null) {
            return Optional.empty();
        }
        return file.hunks().stream().flatMap(List::stream)
                .filter(line -> line.number() >= startLine && line.number() <= endLine)
                .max(Comparator.comparingInt(Line::number))
                .map(line -> diffLine(path, file, line));
    }

    /**
     * The first line of the file that the diff shows, or line 1 of a file that was only renamed; empty
     * when the pull request does not change the file or deletes it.
     */
    public Optional<DiffLine> firstShownLine(String path) {
        ChangedFile file = files.get(path);
        if (file == null) {
            return Optional.empty();
        }
        if (file.hunks().isEmpty()) {
            return Optional.of(new DiffLine(path, file.oldPath(), 1, 1, 0));
        }
        return file.hunks().stream().flatMap(List::stream).findFirst().map(line -> diffLine(path, file, line));
    }

    private static DiffLine diffLine(String path, ChangedFile file, Line line) {
        return new DiffLine(path, file.oldPath(), line.number(), line.oldNumber(), line.text().length());
    }

    /** Every run of the hunk's lines equal to {@code wanted}, ignoring whitespace at line ends. */
    private static List<List<Line>> matches(List<Line> hunk, List<String> wanted) {
        List<List<Line>> matches = new ArrayList<>();
        for (int start = 0; start + wanted.size() <= hunk.size(); start++) {
            List<Line> candidate = hunk.subList(start, start + wanted.size());
            if (sameText(candidate, wanted)) {
                matches.add(candidate);
            }
        }
        return matches;
    }

    private static boolean sameText(List<Line> candidate, List<String> wanted) {
        for (int i = 0; i < wanted.size(); i++) {
            if (!candidate.get(i).text().stripTrailing().equals(wanted.get(i).stripTrailing())) {
                return false;
            }
        }
        return true;
    }

    private static String withoutFinalNewline(String value) {
        String text = TextSupport.nullToEmpty(value).replace("\r\n", "\n");
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }

    private static InvalidReviewContentException refused(String reason) {
        return new InvalidReviewContentException(FIELD, reason);
    }
}
