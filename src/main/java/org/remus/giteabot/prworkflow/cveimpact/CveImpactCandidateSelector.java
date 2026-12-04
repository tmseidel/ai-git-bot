package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactCandidate;
import org.remus.giteabot.security.report.ReportText;
import org.remus.giteabot.util.TextSupport;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks the findings of the head scan the AI assesses — a pure function of the findings and the pull
 * request's diff.
 *
 * <p>A finding is a candidate when the pull request changes a source file of the package's
 * ecosystem (any {@code .java} / {@code .kt} change for a Maven package, {@code .js} / {@code .ts}
 * for npm, ...) or a manifest of that ecosystem ({@code pom.xml}, {@code package.json}, lock files,
 * ...). A code change can make the vulnerable code reachable through imports that already exist, so
 * it does not have to touch the package's imports; a manifest change can add the package or move it
 * into a vulnerable version. Changed import lines and changed manifest lines that name the package
 * are passed to the agent as hints. Hints match by name only (PyPI {@code PyYAML} imported as
 * {@code yaml} gives none, but is still a candidate).</p>
 *
 * <p>Candidates are ordered by severity (highest first), then those with hints first, and capped at
 * {@code maxAiFindings}; the rest are returned as over the limit. Findings of ecosystems the pull
 * request does not touch are not candidates: they only count in the absolute figures.</p>
 */
public final class CveImpactCandidateSelector {

    /** Hint lines kept per candidate. */
    static final int MAX_REFERENCING_LINES = 5;

    private static final int MAX_LINE_CHARS = 200;

    private static final Pattern DIFF_HEADER = Pattern.compile("^diff --git a/(.+?) b/(.+?)$");
    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@");

    /** A line that brings code of another module into scope. */
    private static final Pattern IMPORT_LINE = Pattern.compile(
            "^\\s*(import|from|use|using|extern\\s+crate|#\\s*include|@import|alias|require)\\b"
                    + "|\\brequire(_once)?\\s*\\(|\\bimport\\s*\\(|\\brequire\\s+['\"]"
                    + "|\\bgem\\s+['\"]|\\bfrom\\s+['\"]",
            Pattern.CASE_INSENSITIVE);

    /** Source file extensions per purl type. */
    private static final Map<String, Set<String>> SOURCE_EXTENSIONS = Map.ofEntries(
            Map.entry("maven", Set.of("java", "kt", "kts", "scala", "groovy", "clj")),
            Map.entry("npm", Set.of("js", "jsx", "ts", "tsx", "mjs", "cjs", "vue", "svelte")),
            Map.entry("pypi", Set.of("py", "pyi")),
            Map.entry("golang", Set.of("go")),
            Map.entry("cargo", Set.of("rs")),
            Map.entry("gem", Set.of("rb", "rake", "erb")),
            Map.entry("composer", Set.of("php")),
            Map.entry("nuget", Set.of("cs", "fs", "vb", "cshtml", "razor")),
            Map.entry("pub", Set.of("dart")),
            Map.entry("hex", Set.of("ex", "exs")),
            Map.entry("swift", Set.of("swift", "m", "mm")),
            Map.entry("cocoapods", Set.of("swift", "m", "mm")),
            Map.entry("conan", Set.of("c", "cc", "cpp", "cxx", "h", "hh", "hpp")));

    private CveImpactCandidateSelector() {
    }

    /**
     * One added ({@code +}) or removed ({@code -}) line of a unified diff.
     *
     * @param importLike whether the line brings another module into scope (see {@link #IMPORT_LINE})
     */
    record ChangedLine(String path, char sign, int line, String text, boolean importLike) {

        String label() {
            return sign + path + ":" + line + ": " + TextSupport.abbreviate(text.strip(), MAX_LINE_CHARS);
        }
    }

    /**
     * @param findings      the head scan's findings
     * @param diff          the pull request's unified diff; {@code null} selects nothing
     * @param maxAiFindings cap on the selected candidates
     */
    public static CandidateSelection select(List<ImpactCandidate> findings, String diff, int maxAiFindings) {
        if (findings == null || findings.isEmpty() || diff == null || diff.isBlank()) {
            return new CandidateSelection(List.of(), List.of());
        }
        List<ChangedLine> changed = changedLines(diff);
        Set<String> changedPaths = new LinkedHashSet<>(changedPaths(diff));
        List<CandidateMatch> eligible = new ArrayList<>();
        for (ImpactCandidate candidate : findings) {
            String ecosystem = ecosystem(candidate);
            if (ecosystem == null) {
                continue;
            }
            Set<String> extensions = SOURCE_EXTENSIONS.getOrDefault(ecosystem, Set.of());
            boolean touched = changedPaths.stream().anyMatch(path -> extensions.contains(extension(path))
                    || ecosystem.equals(ReportText.ecosystemOfManifest(path))
                    || path.equals(candidate.manifestPath()));
            if (touched) {
                eligible.add(new CandidateMatch(candidate, referencingLines(ecosystem, candidate, changed)));
            }
        }
        eligible.sort(Comparator
                .comparing((CandidateMatch m) -> -m.candidate().severity().rank())
                .thenComparing(m -> m.referencingLines().isEmpty())
                .thenComparingInt(m -> m.candidate().ordinal()));
        int limit = Math.max(0, maxAiFindings);
        List<CandidateMatch> selected = eligible.subList(0, Math.min(limit, eligible.size()));
        List<ImpactCandidate> overLimit = eligible.subList(Math.min(limit, eligible.size()), eligible.size())
                .stream().map(CandidateMatch::candidate).toList();
        return new CandidateSelection(selected, overLimit);
    }

    /** Added and removed lines of the diff with their file and line number. */
    static List<ChangedLine> changedLines(String diff) {
        List<ChangedLine> out = new ArrayList<>();
        String path = null;
        int oldLine = 0;
        int newLine = 0;
        for (String line : diff.split("\\r?\\n", -1)) {
            Matcher header = DIFF_HEADER.matcher(line);
            if (header.find()) {
                path = "/dev/null".equals(header.group(2)) ? header.group(1) : header.group(2);
                continue;
            }
            Matcher hunk = HUNK.matcher(line);
            if (hunk.find()) {
                oldLine = Integer.parseInt(hunk.group(1));
                newLine = Integer.parseInt(hunk.group(2));
                continue;
            }
            if (path == null || line.startsWith("+++") || line.startsWith("---")) {
                continue;
            }
            if (line.startsWith("+")) {
                out.add(changedLine(path, '+', newLine++, line.substring(1)));
            } else if (line.startsWith("-")) {
                out.add(changedLine(path, '-', oldLine++, line.substring(1)));
            } else if (line.startsWith(" ")) {
                oldLine++;
                newLine++;
            }
        }
        return out;
    }

    private static ChangedLine changedLine(String path, char sign, int line, String text) {
        return new ChangedLine(path, sign, line, text, IMPORT_LINE.matcher(text).find());
    }

    /** Every path the diff touches (renamed and deleted files included), also those without changed lines. */
    static List<String> changedPaths(String diff) {
        Set<String> paths = new LinkedHashSet<>();
        for (String line : diff.split("\\r?\\n", -1)) {
            Matcher header = DIFF_HEADER.matcher(line);
            if (header.find()) {
                paths.add(header.group(1));
                paths.add(header.group(2));
            }
        }
        paths.remove("/dev/null");
        return new ArrayList<>(paths);
    }

    private static String ecosystem(ImpactCandidate candidate) {
        return candidate.ecosystem() != null ? candidate.ecosystem().toLowerCase(Locale.ROOT)
                : ReportText.ecosystemOfManifest(candidate.manifestPath());
    }

    /**
     * Hints for the agent: changed source lines of the ecosystem that import the package, and changed
     * manifest lines of the ecosystem that name it.
     */
    private static List<String> referencingLines(String ecosystem, ImpactCandidate candidate,
                                                 List<ChangedLine> changed) {
        List<Pattern> tokens = tokens(ecosystem, candidate);
        List<Pattern> manifestTokens = manifestTokens(candidate);
        Set<String> extensions = SOURCE_EXTENSIONS.getOrDefault(ecosystem, Set.of());
        // Go lists imports in blocks — `import (` and then one quoted module path per line — and a
        // quoted full module path appears nowhere else, so every changed line counts there.
        boolean anyLine = "golang".equals(ecosystem);
        List<String> hits = new ArrayList<>();
        for (ChangedLine line : changed) {
            boolean manifest = ecosystem.equals(ReportText.ecosystemOfManifest(line.path()))
                    || line.path().equals(candidate.manifestPath());
            boolean source = extensions.contains(extension(line.path())) && (anyLine || line.importLike());
            List<Pattern> names = manifest ? manifestTokens : source ? tokens : List.of();
            if (names.stream().anyMatch(t -> t.matcher(line.text()).find())) {
                hits.add(line.label());
                if (hits.size() >= MAX_REFERENCING_LINES) {
                    break;
                }
            }
        }
        return hits;
    }

    /**
     * How source code names the package: the Maven group (and its parent for groups of three or
     * more segments — {@code com.fasterxml.jackson.core} ships {@code com.fasterxml.jackson.databind}),
     * the npm / Go module path, the Python / Rust module name, otherwise the package name.
     */
    static List<Pattern> tokens(String ecosystem, ImpactCandidate candidate) {
        String name = candidate.packageName();
        String namespace = candidate.packageNamespace();
        Set<String> words = new LinkedHashSet<>();
        switch (ecosystem) {
            case "maven" -> {
                if (namespace != null && namespace.contains(".")) {
                    words.add(namespace);
                    String[] parts = namespace.split("\\.");
                    if (parts.length >= 3) {
                        words.add(String.join(".", Arrays.copyOf(parts, parts.length - 1)));
                    }
                } else if (name != null) {
                    words.add(name.replace('-', '.'));
                }
            }
            case "npm" -> {
                if (name != null) {
                    words.add(namespace == null || namespace.isBlank() ? name : namespace + "/" + name);
                }
            }
            case "golang" -> {
                if (name != null) {
                    words.add(namespace == null || namespace.isBlank() ? name : namespace + "/" + name);
                }
            }
            case "pypi", "cargo" -> {
                if (name != null) {
                    words.add(name.toLowerCase(Locale.ROOT).replace('-', '_').replace('.', '_'));
                    words.add(name);
                }
            }
            case "composer" -> {
                if (namespace != null && !namespace.isBlank()) {
                    words.add(namespace);
                }
                if (name != null) {
                    words.add(name);
                }
            }
            default -> {
                if (name != null) {
                    words.add(name);
                }
            }
        }
        return wordPatterns(words);
    }

    /** How a manifest names the package: its name ({@code artifactId}, npm / PyPI name, module path). */
    static List<Pattern> manifestTokens(ImpactCandidate candidate) {
        Set<String> words = new LinkedHashSet<>();
        if (candidate.packageName() != null) {
            words.add(candidate.packageName());
        }
        if (candidate.packageNamespace() != null && !"maven".equalsIgnoreCase(candidate.ecosystem())) {
            words.add(candidate.packageNamespace() + "/" + candidate.packageName());
        }
        return wordPatterns(words);
    }

    private static List<Pattern> wordPatterns(Set<String> words) {
        List<Pattern> patterns = new ArrayList<>();
        for (String word : words) {
            if (word != null && word.length() >= 2) {
                patterns.add(Pattern.compile("(?<![A-Za-z0-9_\\-])" + Pattern.quote(word) + "(?![A-Za-z0-9_\\-])",
                        Pattern.CASE_INSENSITIVE));
            }
        }
        return patterns;
    }

    private static String extension(String path) {
        int slash = path.lastIndexOf('/');
        int dot = path.lastIndexOf('.');
        return dot > slash ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }
}
