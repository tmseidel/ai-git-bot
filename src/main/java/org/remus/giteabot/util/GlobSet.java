package org.remus.giteabot.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * A list of {@link Globs} patterns compiled once, to be matched against many paths. A path is
 * selected as {@code .gitignore} decides it: the last pattern that matches decides, a {@code !}
 * pattern deselecting what an earlier one selected. A path no pattern matches is not selected,
 * so an empty set or a list of only {@code !} patterns selects nothing; callers for which "no
 * patterns" means "everything" check {@link #isEmpty()} first. Blank patterns are skipped, as
 * blank lines in a {@code .gitignore} are.
 */
public final class GlobSet {

    private record Rule(Pattern pattern, boolean negated) {
    }

    private final List<String> patterns;
    private final List<Rule> rules;

    private GlobSet(List<String> patterns, List<Rule> rules) {
        this.patterns = List.copyOf(patterns);
        this.rules = List.copyOf(rules);
    }

    /**
     * Compiles the patterns, case-sensitively.
     *
     * @throws IllegalArgumentException naming the first invalid pattern
     */
    public static GlobSet of(Collection<String> patterns) {
        return of(patterns, false);
    }

    /**
     * Compiles the patterns.
     *
     * @throws IllegalArgumentException naming the first invalid pattern
     */
    public static GlobSet of(Collection<String> patterns, boolean caseInsensitive) {
        List<String> sources = new ArrayList<>();
        List<Rule> rules = new ArrayList<>();
        for (String pattern : nonBlank(patterns)) {
            rules.add(rule(pattern, caseInsensitive));
            sources.add(pattern);
        }
        return new GlobSet(sources, rules);
    }

    /**
     * Compiles the valid patterns, case-sensitively; each invalid one is handed to
     * {@code onInvalid} with the reason and left out.
     */
    public static GlobSet ofValid(Collection<String> patterns, Consumer<String> onInvalid) {
        List<String> sources = new ArrayList<>();
        List<Rule> rules = new ArrayList<>();
        for (String pattern : nonBlank(patterns)) {
            try {
                rules.add(rule(pattern, false));
                sources.add(pattern);
            } catch (IllegalArgumentException e) {
                onInvalid.accept(e.getMessage());
            }
        }
        return new GlobSet(sources, rules);
    }

    private static List<String> nonBlank(Collection<String> patterns) {
        return patterns == null ? List.of()
                : patterns.stream().filter(p -> p != null && !p.isBlank()).toList();
    }

    private static Rule rule(String pattern, boolean caseInsensitive) {
        boolean negated = pattern.startsWith("!");
        return new Rule(Globs.compile(negated ? pattern.substring(1) : pattern, caseInsensitive), negated);
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    /** The patterns as written, in order. */
    public List<String> patterns() {
        return patterns;
    }

    /** Whether the repository path is selected; see the class comment. A {@code null} path is not. */
    public boolean matches(String path) {
        if (path == null) {
            return false;
        }
        String normalized = Globs.normalizePath(path);
        boolean selected = false;
        for (Rule rule : rules) {
            if (rule.pattern().matcher(normalized).matches()) {
                selected = !rule.negated();
            }
        }
        return selected;
    }

    @Override
    public String toString() {
        return patterns.toString();
    }
}
