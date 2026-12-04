package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.util.NumberSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The parsed ripgrep-style arguments of {@link SearchTool}. Every accepted flag is one of an allow-list; the
 * tool builds ripgrep's command line from these fields only, never from the raw arguments.
 *
 * <ul>
 *   <li>{@code patterns}: the pattern and every {@code -e} value as given; a line matches when any does.</li>
 *   <li>{@code matchOptions}: flags handed to ripgrep unchanged, in the order given, as canonical long
 *       options ({@code --ignore-case}, {@code --word-regexp}, {@code --type java}, ...), so ripgrep's own
 *       rules apply, e.g. the last of {@code -i}/{@code -s}/{@code -S} wins.</li>
 *   <li>{@code maxCount}: {@code -m}, or null for the tool's default.</li>
 * </ul>
 */
record SearchRequest(List<String> patterns, List<String> paths, List<String> matchOptions, List<String> includeGlobs,
                     boolean fixedString, boolean filesOnly, boolean count, boolean listFiles, boolean noIgnore,
                     int linesBefore, int linesAfter, int maxDepth, Integer maxCount) {

    static final int MAX_SEARCH_DEPTH = 12;
    /** Upper bound for {@code -A}/{@code -B}/{@code -C}; larger values are clamped. */
    static final int MAX_SEARCH_CONTEXT_LINES = 10;
    /** Upper bound for {@code -m}: more lines per file than the tool ever shows would only slow the search. */
    static final int MAX_COUNT_LIMIT = 200;

    /** Every accepted short flag and the long option it stands for. */
    private static final Map<Character, String> SHORT_FLAGS = Map.ofEntries(
            Map.entry('i', "--ignore-case"), Map.entry('s', "--case-sensitive"), Map.entry('S', "--smart-case"),
            Map.entry('w', "--word-regexp"), Map.entry('v', "--invert-match"), Map.entry('x', "--line-regexp"),
            Map.entry('o', "--only-matching"), Map.entry('P', "--pcre2"), Map.entry('F', "--fixed-strings"),
            Map.entry('l', "--files-with-matches"), Map.entry('c', "--count"), Map.entry('u', "--no-ignore"),
            Map.entry('g', "--glob"), Map.entry('e', "--regexp"), Map.entry('A', "--after-context"),
            Map.entry('B', "--before-context"), Map.entry('C', "--context"), Map.entry('d', "--max-depth"),
            Map.entry('m', "--max-count"), Map.entry('t', "--type"), Map.entry('T', "--type-not"));
    /**
     * Short flags accepted without effect: line numbers and file names are always printed, the search is
     * always recursive and the pattern always a ripgrep regex.
     */
    private static final Set<Character> NOOP_SHORT_FLAGS = Set.of('n', 'H', 'r', 'R', 'E');
    private static final Set<String> NOOP_OPTIONS = Set.of("--line-number", "--with-filename",
            "--no-heading", "--heading", "--recursive", "--extended-regexp", "--color", "--colour");
    /** Options handed to ripgrep as they are; see {@code matchOptions}. */
    private static final Set<String> PASS_THROUGH_OPTIONS = Set.of("--ignore-case", "--case-sensitive",
            "--smart-case", "--word-regexp", "--invert-match", "--line-regexp", "--only-matching", "--pcre2");
    /** Long options that take a value ({@code --name value} or {@code --name=value}). */
    private static final Set<String> VALUE_OPTIONS = Set.of("--glob", "--include", "--regexp", "--context",
            "--before-context", "--after-context", "--max-depth", "--maxdepth", "--max-count", "--type",
            "--type-not", "--color", "--colour");
    /** Other long names for accepted options. */
    private static final Map<String, String> ALIASES = Map.of("--include", "--glob", "--maxdepth", "--max-depth",
            "--unrestricted", "--no-ignore");
    /** A flag is {@code -x...} with letters/digits only, so patterns such as {@code ->} stay positional. */
    private static final Pattern SHORT_FLAG_CLUSTER = Pattern.compile("-[A-Za-z0-9]+");
    /** A long option name; anything else after {@code --} ({@code --depth|shallow}) is a pattern. */
    private static final Pattern LONG_OPTION = Pattern.compile("--[A-Za-z][A-Za-z0-9-]*");
    /** One array element holding a flag and its value, e.g. {@code -A2 "name: Foo"}. */
    private static final Pattern FLAG_WITH_VALUE = Pattern.compile("-{1,2}[A-Za-z][A-Za-z0-9-]*=?\\d*\\s+\\S.*");
    /** A ripgrep file type name such as {@code java} or {@code c++}. */
    private static final Pattern TYPE_NAME = Pattern.compile("[A-Za-z0-9_+-]+");
    static final String SEARCH_SUPPORTED_FLAGS = "Supported flags: -i, -s, -S, -F, -w, -x, -v, -o, -P, -l, -c, -n, "
            + "-u/--no-ignore, -g <glob>, -t/-T <type>, -m <n>, -e <pattern>, -A/-B/-C <lines> (max "
            + MAX_SEARCH_CONTEXT_LINES + "), -d/--max-depth <n>, --files; "
            + "use -e <pattern> or -- for a pattern that starts with -.";

    /**
     * Ripgrep-style arguments: flags may come before, between or after the positionals, as models
     * write {@code rg -i pattern path}. Without {@code -e} the first positional is the pattern and the
     * rest are paths; with {@code -e}/{@code --regexp} (repeatable) all positionals are paths. {@code --}
     * ends the flags, so a pattern may start with {@code -}.
     *
     * <p>A flag that is not supported fails the call instead of being ignored: silently dropping one
     * returns a plausible but wrong result.</p>
     *
     * @throws IllegalArgumentException naming the offending argument and the supported flags
     */
    static SearchRequest parse(List<String> arguments) {
        Parser parser = new Parser();
        List<String> positionals = new ArrayList<>();
        boolean flagsEnded = false;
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
                if (FLAG_WITH_VALUE.matcher(argument).matches()) {
                    throw new IllegalArgumentException("Argument '" + argument + "' holds a flag and its value in "
                            + "one element; pass each as its own array element, e.g. [\"-A\", \"2\", \"pattern\"]. "
                            + "If it is a pattern that starts with -, pass it as [\"-e\", \"" + argument
                            + "\"] or put \"--\" before it.");
                }
                // "--depth|shallow" cannot be an option name: as in ripgrep it is the pattern, not an error
                if (argument.startsWith("--") && LONG_OPTION.matcher(argument.split("=", 2)[0]).matches()) {
                    int eq = argument.indexOf('=');
                    String name = eq > 0 ? argument.substring(0, eq) : argument;
                    if (!VALUE_OPTIONS.contains(name) && !NOOP_OPTIONS.contains(name)
                            && !PASS_THROUGH_OPTIONS.contains(name) && !ALIASES.containsKey(name)
                            && !SHORT_FLAGS.containsValue(name) && !"--files".equals(name)) {
                        // models also pass text such as "--depth" as the pattern: say how to search for it
                        throw new IllegalArgumentException("Unsupported option " + name + ". To search for "
                                + "it, pass [\"-e\", \"" + argument + "\"]. " + SEARCH_SUPPORTED_FLAGS);
                    }
                    String value = null;
                    if (VALUE_OPTIONS.contains(name)) {
                        // "--context=3" carries its value inline, "--context 3" takes the next element
                        value = eq > 0 ? argument.substring(eq + 1) : i + 1 < arguments.size() ? arguments.get(++i) : null;
                        if (value == null) {
                            throw new IllegalArgumentException("Option " + name + " needs a value. "
                                    + SEARCH_SUPPORTED_FLAGS);
                        }
                    }
                    parser.apply(ALIASES.getOrDefault(name, name), name, value);
                    continue;
                }
                if (SHORT_FLAG_CLUSTER.matcher(argument).matches()) {
                    for (int j = 1; j < argument.length(); j++) {
                        char flag = argument.charAt(j);
                        if (NOOP_SHORT_FLAGS.contains(flag)) {
                            continue;
                        }
                        String name = SHORT_FLAGS.get(flag);
                        if (name == null) {
                            throw new IllegalArgumentException("Unsupported flag -" + flag
                                    + (argument.length() > 2 ? " in " + argument : "") + ". " + SEARCH_SUPPORTED_FLAGS);
                        }
                        if (VALUE_OPTIONS.contains(name)) {
                            // "-ig *.java" / "-C 3" take the next argument; "-C3" carries its value inline
                            String value = j < argument.length() - 1 ? argument.substring(j + 1)
                                    : i + 1 < arguments.size() ? arguments.get(++i) : null;
                            if (value == null) {
                                throw new IllegalArgumentException("Flag -" + flag + " needs a value. "
                                        + SEARCH_SUPPORTED_FLAGS);
                            }
                            parser.apply(name, "-" + flag, value);
                            break;
                        }
                        parser.apply(name, "-" + flag, null);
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
        return parser.build(positionals);
    }

    /** The pattern for messages: the one pattern, or the {@code -e} patterns joined by {@code |}; null without one. */
    String patternText() {
        return patterns.isEmpty() ? null : String.join("|", patterns);
    }

    /** This request with its patterns searched literally, as with {@code -F}. */
    SearchRequest asFixedString() {
        return new SearchRequest(patterns, paths, matchOptions, includeGlobs, true, filesOnly, count, listFiles,
                noIgnore, linesBefore, linesAfter, maxDepth, maxCount);
    }

    /** The state collected while parsing; {@code name} is the canonical option, {@code shown} what was typed. */
    private static final class Parser {
        private final List<String> patterns = new ArrayList<>();
        private final List<String> matchOptions = new ArrayList<>();
        private final List<String> includeGlobs = new ArrayList<>();
        private boolean fixedString;
        private boolean filesOnly;
        private boolean count;
        private boolean listFiles;
        private boolean noIgnore;
        private Integer context;
        private Integer before;
        private Integer after;
        private int maxDepth = MAX_SEARCH_DEPTH;
        private Integer maxCount;

        void apply(String name, String shown, String value) {
            if (PASS_THROUGH_OPTIONS.contains(name)) {
                matchOptions.add(name);
                return;
            }
            switch (name) {
                case "--files" -> listFiles = true;
                case "--fixed-strings" -> fixedString = true;
                case "--files-with-matches" -> filesOnly = true;
                case "--count" -> count = true;
                case "--no-ignore" -> noIgnore = true;
                case "--glob" -> includeGlobs.add(requireValue(shown, value));
                case "--regexp" -> patterns.add(requireValue(shown, value));
                case "--context" -> context = contextLines(shown, value);
                case "--before-context" -> before = contextLines(shown, value);
                case "--after-context" -> after = contextLines(shown, value);
                case "--max-depth" -> maxDepth = searchDepth(shown, value);
                case "--max-count" -> maxCount = maxCount(shown, value);
                case "--type", "--type-not" -> {
                    if (!TYPE_NAME.matcher(value).matches()) {
                        throw new IllegalArgumentException(shown + " needs a file type name such as java, got '"
                                + value + "'. " + SEARCH_SUPPORTED_FLAGS);
                    }
                    matchOptions.add(name);
                    matchOptions.add(value);
                }
                default -> {
                    // --color, --heading and the like: accepted, no effect
                }
            }
        }

        SearchRequest build(List<String> positionals) {
            List<String> allPatterns;
            List<String> paths;
            // as in ripgrep, every positional after the pattern is a path; all of them are searched
            if (!patterns.isEmpty()) {
                allPatterns = patterns;
                paths = positionals;
            } else if (listFiles) {
                // "rg --files src" takes no pattern: its positionals are the paths
                allPatterns = List.of();
                paths = positionals;
            } else {
                allPatterns = positionals.isEmpty() ? List.of() : List.of(positionals.getFirst());
                paths = positionals.isEmpty() ? List.of() : positionals.subList(1, positionals.size());
            }
            if (paths.isEmpty()) {
                paths = List.of(".");
            }
            // as in ripgrep, -A and -B win over -C whatever the order
            int linesBefore = before != null ? before : context != null ? context : 0;
            int linesAfter = after != null ? after : context != null ? context : 0;
            return new SearchRequest(List.copyOf(allPatterns), List.copyOf(paths), List.copyOf(matchOptions),
                    List.copyOf(includeGlobs), fixedString, filesOnly, count, listFiles, noIgnore,
                    linesBefore, linesAfter, maxDepth, maxCount);
        }
    }

    /** A glob or pattern value must not be blank: an empty pattern matches every line, an empty glob no file. */
    private static String requireValue(String flag, String value) {
        if (value.isBlank()) {
            throw new IllegalArgumentException("Flag " + flag + " needs a non-empty value. " + SEARCH_SUPPORTED_FLAGS);
        }
        return value;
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

    /** A {@code -m}/{@code --max-count} value: matching lines per file, clamped to {@value #MAX_COUNT_LIMIT}. */
    private static int maxCount(String flag, String value) {
        if (!NumberSupport.isDigits(value)) {
            throw new IllegalArgumentException(flag + " needs a non-negative number, got '" + value + "'. "
                    + SEARCH_SUPPORTED_FLAGS);
        }
        return value.length() > 4 ? MAX_COUNT_LIMIT : Math.min(Integer.parseInt(value), MAX_COUNT_LIMIT);
    }
}
