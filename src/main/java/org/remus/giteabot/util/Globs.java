package org.remus.giteabot.util;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/** Glob matching for repository paths: {@code *}, {@code **}, {@code ?}, {@code {a,b}} and {@code !} excludes. */
public final class Globs {

    private static final Pattern PATTERN_SEPARATORS = Pattern.compile("[,\\r\\n]+");

    private Globs() {
    }

    /**
     * Splits an operator-supplied pattern list (comma and/or newline separated) into trimmed,
     * non-blank globs. A comma always separates, so brace alternatives like {@code {a,b}} cannot
     * be written in such a list.
     */
    public static List<String> parsePatterns(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return PATTERN_SEPARATORS.splitAsStream(raw)
                .map(String::trim)
                .filter(pattern -> !pattern.isEmpty())
                .toList();
    }

    /**
     * The {@code -g} filters, as in ripgrep: a glob starting with {@code !} excludes the paths it
     * matches; if any plain glob is given, the path must also match one of them.
     */
    public static boolean matchesAny(String path, List<String> globPatterns, boolean caseInsensitive) {
        if (globPatterns == null || globPatterns.isEmpty()) {
            return true;
        }
        boolean anyInclude = false;
        boolean included = false;
        for (String glob : globPatterns) {
            if (glob.startsWith("!")) {
                if (matches(path, glob.substring(1), caseInsensitive)) {
                    return false;
                }
            } else {
                anyInclude = true;
                included = included || matches(path, glob, caseInsensitive);
            }
        }
        return !anyInclude || included;
    }

    /** A glob without {@code /} is matched against the file name, one with {@code /} against the whole path. */
    public static boolean matches(String path, String globPattern, boolean caseInsensitive) {
        String normalizedPath = path.replace('\\', '/');
        String normalizedPattern = globPattern.replace('\\', '/');
        if (caseInsensitive) {
            normalizedPath = normalizedPath.toLowerCase();
            normalizedPattern = normalizedPattern.toLowerCase();
        }
        if (!normalizedPattern.contains("/")) {
            return Path.of(normalizedPath).getFileName().toString().matches(toRegex(normalizedPattern));
        }
        return normalizedPath.matches(toRegex(normalizedPattern));
    }

    /**
     * Glob to regex: {@code *} and {@code **} match any run of characters, {@code ?} one character,
     * {@code **}{@code /} also matches no directory at all ({@code **}{@code /*.java} finds
     * {@code A.java} at the root), and {@code {a,b}} matches either alternative. A stray {@code ,}
     * or {@code }} outside braces is literal.
     */
    public static String toRegex(String glob) {
        StringBuilder regex = new StringBuilder("^");
        int braceDepth = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (glob.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 2;
                continue;
            }
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                case '{' -> {
                    regex.append("(?:");
                    braceDepth++;
                }
                case '}' -> {
                    if (braceDepth > 0) {
                        regex.append(')');
                        braceDepth--;
                    } else {
                        regex.append(Pattern.quote("}"));
                    }
                }
                case ',' -> regex.append(braceDepth > 0 ? "|" : Pattern.quote(","));
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        // an unclosed "{" would leave an invalid group: close it, matching what was written
        regex.repeat(")", braceDepth);
        regex.append('$');
        return regex.toString();
    }
}
