package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.util.NumberSupport;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The parsed ripgrep-style arguments of {@link SearchTool}. */
record SearchRequest(String patternText, List<String> paths, int regexFlags,
                     boolean fixedString, boolean filesOnly,
                     boolean caseInsensitive, List<String> includeGlobs, boolean listFiles,
                     int linesBefore, int linesAfter, int maxDepth, boolean onlyMatching) {

    static final int MAX_SEARCH_DEPTH = 12;
    /** Upper bound for {@code -A}/{@code -B}/{@code -C}; larger values are clamped. */
    static final int MAX_SEARCH_CONTEXT_LINES = 10;
    /** Short flags that change the result and are honoured. */
    private static final Set<Character> SEARCH_RESULT_FLAGS = Set.of('i', 'F', 'l', 'o');
    /**
     * Short flags accepted without effect: line numbers and file names are always printed, the search is
     * always recursive and the pattern always a Java regex.
     */
    private static final Set<Character> SEARCH_NOOP_FLAGS = Set.of('n', 'H', 'r', 'R', 'E');
    /** Short flags that take a value: glob, pattern, context lines, max depth. */
    private static final Set<Character> SEARCH_VALUE_FLAGS = Set.of('g', 'e', 'A', 'B', 'C', 'd');
    /** Long options that take a value ({@code --name value} or {@code --name=value}). */
    private static final Set<String> SEARCH_VALUE_OPTIONS = Set.of("--glob", "--include", "--regexp", "--context",
            "--before-context", "--after-context", "--max-depth", "--maxdepth", "--color", "--colour");
    private static final Set<String> SEARCH_NOOP_OPTIONS = Set.of("--line-number", "--with-filename",
            "--no-heading", "--heading", "--recursive", "--extended-regexp");
    /** A flag is {@code -x...} with letters/digits only, so patterns such as {@code ->} stay positional. */
    private static final Pattern SEARCH_SHORT_FLAGS = Pattern.compile("-[A-Za-z0-9]+");
    /** A long option name; anything else after {@code --} ({@code --depth|shallow}) is a pattern. */
    private static final Pattern SEARCH_LONG_OPTION = Pattern.compile("--[A-Za-z][A-Za-z0-9-]*");
    /** One array element holding a flag and its value, e.g. {@code -A2 "name: Foo"}. */
    private static final Pattern SEARCH_FLAG_WITH_VALUE = Pattern.compile("-{1,2}[A-Za-z][A-Za-z0-9-]*=?\\d*\\s+\\S.*");
    static final String SEARCH_SUPPORTED_FLAGS = "Supported flags: -i, -F, -l, -o, -n, -g <glob>, -e <pattern>, "
            + "-A/-B/-C <lines> (max " + MAX_SEARCH_CONTEXT_LINES + "), -d/--max-depth <n>, --files; "
            + "use -e <pattern> or -- for a pattern that starts with -.";

    /** A glob or pattern value must not be blank: an empty pattern matches every line, an empty glob no file. */
    private static String requireSearchValue(String flag, String value) {
        if (value.isBlank()) {
            throw new IllegalArgumentException("Flag " + flag + " needs a non-empty value. " + SEARCH_SUPPORTED_FLAGS);
        }
        return value;
    }

    /**
     * Ripgrep-style arguments: flags may come before, between or after the positionals, as models
     * write {@code rg -i pattern path}. Without {@code -e} the first positional is the pattern and the
     * rest are paths; with {@code -e}/{@code --regexp} (repeatable, the patterns are OR-ed as in ripgrep)
     * all positionals are paths. {@code --} ends the flags, so a pattern may start with {@code -}.
     *
     * <p>A flag that is not supported fails the call instead of being ignored: silently dropping
     * {@code -v} or {@code -w} returns a plausible but wrong result.</p>
     *
     * @throws IllegalArgumentException naming the offending argument and the supported flags
     */
    static SearchRequest parse(List<String> arguments) {
        List<String> positionals = new ArrayList<>();
        List<String> explicitPatterns = new ArrayList<>();
        Set<Character> flags = new LinkedHashSet<>();
        List<String> includeGlobs = new ArrayList<>();
        boolean flagsEnded = false;
        boolean listFiles = false;
        Integer context = null;
        Integer before = null;
        Integer after = null;
        int maxDepth = MAX_SEARCH_DEPTH;

        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (argument == null || argument.isBlank()) {
                continue;
            }
            if (!flagsEnded) {
                if ("--".equals(argument)) {
                    flagsEnded = true;
                    continue;
                }
                if (SEARCH_FLAG_WITH_VALUE.matcher(argument).matches()) {
                    throw new IllegalArgumentException("Argument '" + argument + "' holds a flag and its value in "
                            + "one element; pass each as its own array element, e.g. [\"-A\", \"2\", \"pattern\"]. "
                            + "If it is a pattern that starts with -, pass it as [\"-e\", \"" + argument
                            + "\"] or put \"--\" before it.");
                }
                // "--depth|shallow" cannot be an option name: as in ripgrep it is the pattern, not an error
                if (argument.startsWith("--") && SEARCH_LONG_OPTION.matcher(argument.split("=", 2)[0]).matches()) {
                    int eq = argument.indexOf('=');
                    String name = eq > 0 ? argument.substring(0, eq) : argument;
                    String value = null;
                    if (SEARCH_VALUE_OPTIONS.contains(name)) {
                        // "--context=3" carries its value inline, "--context 3" takes the next element
                        value = eq > 0 ? argument.substring(eq + 1) : i + 1 < arguments.size() ? arguments.get(++i) : null;
                        if (value == null) {
                            throw new IllegalArgumentException("Option " + name + " needs a value. "
                                    + SEARCH_SUPPORTED_FLAGS);
                        }
                    }
                    switch (name) {
                        case "--files" -> listFiles = true;
                        case "--ignore-case" -> flags.add('i');
                        case "--fixed-strings" -> flags.add('F');
                        case "--files-with-matches" -> flags.add('l');
                        case "--only-matching" -> flags.add('o');
                        case "--glob", "--include" -> includeGlobs.add(requireSearchValue(name, value));
                        case "--regexp" -> explicitPatterns.add(requireSearchValue(name, value));
                        case "--context" -> context = contextLines(name, value);
                        case "--before-context" -> before = contextLines(name, value);
                        case "--after-context" -> after = contextLines(name, value);
                        case "--max-depth", "--maxdepth" -> maxDepth = searchDepth(name, value);
                        default -> {
                            // colour takes a value but has no effect here
                            if (!SEARCH_VALUE_OPTIONS.contains(name) && !SEARCH_NOOP_OPTIONS.contains(name)) {
                                // models also pass text such as "--depth" as the pattern: say how to search for it
                                throw new IllegalArgumentException("Unsupported option " + name + ". To search for "
                                        + "it, pass [\"-e\", \"" + argument + "\"]. " + SEARCH_SUPPORTED_FLAGS);
                            }
                        }
                    }
                    continue;
                }
                if (SEARCH_SHORT_FLAGS.matcher(argument).matches()) {
                    for (int j = 1; j < argument.length(); j++) {
                        char flag = argument.charAt(j);
                        if (SEARCH_VALUE_FLAGS.contains(flag)) {
                            // "-ig *.java" / "-C 3" take the next argument; "-C3" carries its value inline
                            String value = j < argument.length() - 1 ? argument.substring(j + 1)
                                    : i + 1 < arguments.size() ? arguments.get(++i) : null;
                            if (value == null) {
                                throw new IllegalArgumentException("Flag -" + flag + " needs a value. "
                                        + SEARCH_SUPPORTED_FLAGS);
                            }
                            switch (flag) {
                                case 'g' -> includeGlobs.add(requireSearchValue("-g", value));
                                case 'e' -> explicitPatterns.add(requireSearchValue("-e", value));
                                case 'A' -> after = contextLines("-A", value);
                                case 'B' -> before = contextLines("-B", value);
                                case 'C' -> context = contextLines("-C", value);
                                default -> maxDepth = searchDepth("-d", value);
                            }
                            break;
                        }
                        if (SEARCH_RESULT_FLAGS.contains(flag)) {
                            flags.add(flag);
                        } else if (!SEARCH_NOOP_FLAGS.contains(flag)) {
                            throw new IllegalArgumentException("Unsupported flag -" + flag
                                    + (argument.length() > 2 ? " in " + argument : "") + ". " + SEARCH_SUPPORTED_FLAGS);
                        }
                    }
                    continue;
                }
                // "-g=*.java" or "-g*.java" is neither a flag form above nor meant as a pattern; taken as
                // the pattern it would only report "No matches found", a plausible but wrong answer
                if (argument.length() > 2 && argument.charAt(0) == '-' && Character.isLetter(argument.charAt(1))) {
                    throw new IllegalArgumentException("Cannot read '" + argument + "' as flags; pass a flag and "
                            + "its value as separate elements, e.g. [\"-g\", \"*.java\"]. If it is a pattern that "
                            + "starts with -, pass it as [\"-e\", \"" + argument + "\"] or put \"--\" before it. "
                            + SEARCH_SUPPORTED_FLAGS);
                }
            }
            positionals.add(argument);
        }

        boolean fixedString = flags.contains('F');
        String patternText;
        List<String> paths;
        // as in ripgrep, every positional after the pattern is a path; all of them are searched
        if (!explicitPatterns.isEmpty()) {
            paths = positionals;
            patternText = joinAlternatives(explicitPatterns, fixedString);
            // several -F patterns are quoted into one regex, which must not be quoted again
            fixedString = fixedString && explicitPatterns.size() == 1;
        } else if (listFiles) {
            // "rg --files src" takes no pattern: its positionals are the paths
            patternText = null;
            paths = positionals;
        } else {
            patternText = positionals.isEmpty() ? null : positionals.getFirst();
            paths = positionals.isEmpty() ? List.of() : positionals.subList(1, positionals.size());
        }
        if (paths.isEmpty()) {
            paths = List.of(".");
        }

        int regexFlags = flags.contains('i') ? Pattern.CASE_INSENSITIVE : 0;
        boolean filesOnly = flags.contains('l');
        boolean caseInsensitive = flags.contains('i');
        // as in ripgrep, -A and -B win over -C whatever the order
        int linesBefore = before != null ? before : context != null ? context : 0;
        int linesAfter = after != null ? after : context != null ? context : 0;
        return new SearchRequest(patternText, List.copyOf(paths), regexFlags, fixedString, filesOnly,
                caseInsensitive, includeGlobs, listFiles, linesBefore, linesAfter, maxDepth, flags.contains('o'));
    }

    /**
     * A {@code -d}/{@code --max-depth} value, counted like ripgrep: 1 searches only the entries directly
     * below the path, 0 only the path itself. Values above {@value #MAX_SEARCH_DEPTH} are clamped.
     */
    private static int searchDepth(String flag, String value) {
        if (!NumberSupport.isDigits(value)) {
            throw new IllegalArgumentException(flag + " needs a non-negative number, got '" + value + "'. "
                    + SEARCH_SUPPORTED_FLAGS);
        }
        return value.length() > 4 ? MAX_SEARCH_DEPTH : Math.min(Integer.parseInt(value), MAX_SEARCH_DEPTH);
    }

    /** A context line count; values above {@value #MAX_SEARCH_CONTEXT_LINES} are clamped. */
    private static int contextLines(String flag, String value) {
        if (!NumberSupport.isDigits(value)) {
            throw new IllegalArgumentException(flag + " needs a number of lines, got '" + value + "'. "
                    + SEARCH_SUPPORTED_FLAGS);
        }
        return value.length() > 4 ? MAX_SEARCH_CONTEXT_LINES
                : Math.min(Integer.parseInt(value), MAX_SEARCH_CONTEXT_LINES);
    }

    /** Ripgrep ORs repeated {@code -e} patterns; with {@code -F} each one is matched literally. */
    private static String joinAlternatives(List<String> patterns, boolean fixedString) {
        if (patterns.size() == 1) {
            return patterns.getFirst();
        }
        return patterns.stream()
                .map(p -> fixedString ? Pattern.quote(p) : "(?:" + p + ")")
                .collect(Collectors.joining("|"));
    }
}
