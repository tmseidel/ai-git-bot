package org.remus.giteabot.util;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;

/**
 * The one glob implementation for repository paths. It follows the pattern format of
 * {@code .gitignore} (see {@code man gitignore}, "PATTERN FORMAT"), plus {@code {a,b}}
 * alternatives as in ripgrep:
 * <ul>
 *   <li>{@code *} matches anything except {@code /}, {@code ?} one character except {@code /},
 *       {@code [a-z]} / {@code [!a-z]} one character of (or not of) the class;</li>
 *   <li>{@code **} as a whole segment matches zero or more directories: {@code **}{@code /foo},
 *       {@code foo/**}, {@code a/**}{@code /b}; elsewhere it is a plain {@code *};</li>
 *   <li>a pattern without a {@code /} (other than a trailing one) matches at any depth;
 *       with a leading or inner {@code /} it is anchored at the repository root;</li>
 *   <li>a trailing {@code /} matches everything below that directory;</li>
 *   <li>in a list, a leading {@code !} negates and the last matching pattern decides;</li>
 *   <li>{@code \} escapes the next character; matching is case-sensitive.</li>
 * </ul>
 * Paths are repository-relative; {@code \} separators and a leading {@code ./} or {@code /} are
 * normalized away. Match paths through a {@link GlobSet}, compiled once per pattern list.
 */
public final class Globs {

    private Globs() {
    }

    /**
     * Splits an operator-supplied pattern list into trimmed, non-blank patterns. Commas and line
     * breaks separate, except for a comma inside {@code {a,b}}. Validity is not checked; see
     * {@link GlobSet#ofValid}.
     */
    public static List<String> splitList(String raw) {
        return split(raw, c -> c == ',' || c == '\r' || c == '\n');
    }

    /**
     * Splits {@code raw} at every character {@code isSeparator} accepts that is neither inside
     * {@code {...}} nor escaped with {@code \}, trimming the parts and dropping blank ones. Escapes
     * are kept for the pattern, except that an escaped separator outside {@code {...}} loses its
     * backslash ({@code \,} is a literal comma).
     */
    public static List<String> split(String raw, IntPredicate isSeparator) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int braceDepth = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                if (braceDepth > 0 || !isSeparator.test(next)) {
                    current.append(c);
                }
                current.append(next);
                continue;
            }
            if (c == '{') {
                braceDepth++;
            } else if (c == '}' && braceDepth > 0) {
                braceDepth--;
            } else if (braceDepth == 0 && isSeparator.test(c)) {
                addTrimmed(parts, current);
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        addTrimmed(parts, current);
        return List.copyOf(parts);
    }

    private static void addTrimmed(List<String> parts, StringBuilder part) {
        String trimmed = part.toString().trim();
        if (!trimmed.isEmpty()) {
            parts.add(trimmed);
        }
    }

    /**
     * Checks a list pattern; a leading {@code !} is allowed.
     *
     * @throws IllegalArgumentException naming the pattern and what is wrong with it
     */
    public static void validate(String pattern) {
        compile(pattern != null && pattern.startsWith("!") ? pattern.substring(1) : pattern, false);
    }

    static String normalizePath(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    /**
     * Compiles one pattern ({@code !} is taken literally; strip it first).
     *
     * @throws IllegalArgumentException when the pattern is invalid
     */
    static Pattern compile(String pattern, boolean caseInsensitive) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("A glob pattern must not be blank");
        }
        int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        return Pattern.compile(toRegex(pattern), flags);
    }

    /**
     * The anchored regex for one pattern (a leading {@code !} is taken literally; strip it first).
     *
     * @throws IllegalArgumentException when the pattern is invalid
     */
    static String toRegex(String pattern) {
        String body = pattern.strip();
        boolean directory = body.endsWith("/");
        if (directory) {
            body = body.substring(0, body.length() - 1);
        }
        boolean anchored = body.contains("/");
        while (body.startsWith("/")) {
            body = body.substring(1);
        }
        if (body.isEmpty()) {
            throw invalid(pattern, "names no path");
        }
        if (!anchored) {
            body = "**/" + body;
        }
        if (directory) {
            body = body + "/**";
        }
        return "^" + new Converter(pattern, body).convert() + "$";
    }

    private static IllegalArgumentException invalid(String pattern, String problem) {
        return new IllegalArgumentException("Invalid glob '" + pattern + "': " + problem);
    }

    /** Glob body to regex body; one instance per conversion. */
    private static final class Converter {

        private final String pattern;
        private final String glob;
        private final StringBuilder regex = new StringBuilder();
        private int pos;
        private boolean inAlternatives;

        Converter(String pattern, String glob) {
            this.pattern = pattern;
            this.glob = glob;
        }

        String convert() {
            while (pos < glob.length()) {
                char c = glob.charAt(pos);
                switch (c) {
                    case '*' -> star();
                    case '?' -> {
                        regex.append("[^/]");
                        pos++;
                    }
                    case '[' -> characterClass();
                    case '{' -> {
                        if (inAlternatives) {
                            throw invalid(pattern, "nested {...} groups are not supported");
                        }
                        inAlternatives = true;
                        regex.append("(?:");
                        pos++;
                    }
                    case '}' -> {
                        if (!inAlternatives) {
                            throw invalid(pattern, "'}' without a matching '{' (escape it as \\})");
                        }
                        inAlternatives = false;
                        regex.append(')');
                        pos++;
                    }
                    case ',' -> {
                        regex.append(inAlternatives ? "|" : ",");
                        pos++;
                    }
                    case '\\' -> {
                        if (pos + 1 >= glob.length()) {
                            throw invalid(pattern, "ends with an escaping '\\'");
                        }
                        literal(glob.charAt(pos + 1));
                        pos += 2;
                    }
                    default -> {
                        literal(c);
                        pos++;
                    }
                }
            }
            if (inAlternatives) {
                throw invalid(pattern, "'{' is never closed (escape it as \\{)");
            }
            return regex.toString();
        }

        private void literal(char c) {
            if (Character.isLetterOrDigit(c) || c == '/' || c == '_' || c == '-') {
                regex.append(c);
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }

        /** {@code *}, or {@code **} which spans directories only as a whole segment. */
        private void star() {
            int end = pos;
            while (end < glob.length() && glob.charAt(end) == '*') {
                end++;
            }
            boolean doubleStar = end - pos >= 2;
            boolean segmentStart = pos == 0 || glob.charAt(pos - 1) == '/';
            boolean segmentEnd = end == glob.length() || glob.charAt(end) == '/';
            if (!doubleStar || !segmentStart || !segmentEnd) {
                regex.append("[^/]*");
            } else if (end == glob.length()) {
                // "**" or "dir/**": everything (below)
                regex.append(".*");
            } else {
                // "**/" at the start or "/**/" inside: zero or more directories
                regex.append("(?:.*/)?");
                end++;
            }
            pos = end;
        }

        /** {@code [abc]}, {@code [a-z]}, {@code [!a]} / {@code [^a]}; never matches {@code /}. */
        private void characterClass() {
            int i = pos + 1;
            boolean negated = i < glob.length() && (glob.charAt(i) == '!' || glob.charAt(i) == '^');
            if (negated) {
                i++;
            }
            StringBuilder members = new StringBuilder();
            int first = i;
            boolean closed = false;
            while (i < glob.length()) {
                char c = glob.charAt(i);
                if (c == ']' && i > first) {
                    closed = true;
                    break;
                }
                if (c == '[' && i + 1 < glob.length() && glob.charAt(i + 1) == ':') {
                    throw invalid(pattern, "POSIX classes like [[:alpha:]] are not supported");
                }
                if (c == '\\' && i + 1 < glob.length()) {
                    c = glob.charAt(++i);
                    classMember(members, c);
                } else if (c == '-' && i > first && i + 1 < glob.length() && glob.charAt(i + 1) != ']') {
                    members.append('-');
                } else {
                    classMember(members, c);
                }
                i++;
            }
            if (!closed) {
                throw invalid(pattern, "'[' is never closed (escape it as \\[)");
            }
            regex.append(negated ? "[^/" : "(?!/)[").append(members).append(']');
            pos = i + 1;
        }

        private static void classMember(StringBuilder members, char c) {
            if (Character.isLetterOrDigit(c)) {
                members.append(c);
            } else {
                members.append('\\').append(c);
            }
        }
    }
}
