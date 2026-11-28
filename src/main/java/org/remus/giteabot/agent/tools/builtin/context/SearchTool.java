package org.remus.giteabot.agent.tools.builtin.context;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceFiles;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.util.Globs;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * {@code rg} / {@code ripgrep} / {@code grep}: a ripgrep-like content search implemented in Java,
 * so it works the same whether or not ripgrep is installed. The arguments are parsed by
 * {@link SearchRequest}.
 */
@Slf4j
@Component
public class SearchTool implements WorkspaceTool {

    private static final int MAX_SEARCH_MATCHES = 200;
    static final int MAX_SEARCH_MATCHES_PER_FILE = 5;
    private static final long MAX_TEXT_FILE_SIZE_BYTES = 1_000_000;
    private static final int BINARY_SNIFF_BYTES = 8_000;

    /**
     * Said when the search stops at {@value #MAX_SEARCH_MATCHES} results, so the model does not take the
     * list as every match in the searched paths.
     */
    static final String SEARCH_CAPPED_NOTE = "Search stopped after " + MAX_SEARCH_MATCHES
            + " results; later lines and files were not searched and may match too. "
            + "Narrow it with a path, -g <glob> or a more specific pattern.";

    /** The result lines of a search, and whether it stopped at {@value #MAX_SEARCH_MATCHES} results. */
    private record SearchMatches(List<String> lines, boolean capped) {
    }

    /** Both ripgrep names, because models ask for either, and {@code grep}. */
    @Override
    public Set<String> names() {
        return Set.of("rg", "ripgrep", "grep");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        Path workspaceDir = workspace.path();
        if (arguments == null || arguments.isEmpty()) {
            log.info("rg: no pattern argument (path .)");
            return new ToolResult(false, -1, "", "Search tool requires at least a pattern argument");
        }

        SearchRequest searchRequest;
        try {
            searchRequest = SearchRequest.parse(arguments);
        } catch (IllegalArgumentException e) {
            return new ToolResult(false, -1, "", e.getMessage());
        }
        String patternText = searchRequest.patternText();
        if (patternText == null && !searchRequest.listFiles()) {
            log.info("rg: no pattern argument (paths {})", searchRequest.paths());
            return new ToolResult(false, -1, "", "Search tool requires at least a pattern argument");
        }
        // As in ripgrep, every given path is searched; one that does not exist is named in a note
        // instead of failing the call, and only if none exists does the call fail.
        List<Path> basePaths = new ArrayList<>();
        List<String> notFound = new ArrayList<>();
        for (String relativePath : searchRequest.paths()) {
            try {
                Path basePath = workspace.resolve(relativePath);
                if (Files.exists(basePath)) {
                    basePaths.add(basePath);
                } else {
                    log.info("rg: path not found: {}", relativePath);
                    notFound.add(relativePath);
                }
            } catch (PathRejectedException e) {
                // a single path fails the call like in every other tool; one of several becomes a note
                if (searchRequest.paths().size() == 1) {
                    throw e;
                }
                log.info("rg: rejected path {}: {}", relativePath, e.getMessage());
                notFound.add(relativePath + " (" + e.getMessage() + ")");
            }
        }
        if (basePaths.isEmpty()) {
            return new ToolResult(false, 1, "", "Path not found: " + String.join(", ", notFound));
        }
        // Notes go first: the output cap keeps only the head of a long output and would cut them off.
        String notFoundNote = notFound.isEmpty() ? "" : "Not searched, path not found: " + String.join(", ", notFound) + "\n";
        if (searchRequest.listFiles()) {
            return listSearchFiles(workspaceDir, basePaths, searchRequest, notFoundNote);
        }

        Pattern compiledPattern;
        String literalFallbackNote = "";
        try {
            compiledPattern = compileSearchPattern(patternText, searchRequest);
        } catch (PatternSyntaxException e) {
            compiledPattern = Pattern.compile(Pattern.quote(patternText), searchRequest.regexFlags());
            literalFallbackNote = "Note: '" + patternText + "' is not a valid regex (" + e.getDescription()
                    + "), so it was searched as a literal string. Escape special characters (e.g. \\() or use -F.\n";
        }

        SearchMatches found = findMatches(workspaceDir, basePaths, compiledPattern, searchRequest);
        if (found.lines().isEmpty() && shouldRetryWithUnescapedAlternation(patternText, searchRequest)) {
            String normalizedPatternText = patternText.replace("\\|", "|");
            Pattern normalizedPattern = compileSearchPattern(normalizedPatternText, searchRequest);
            found = findMatches(workspaceDir, basePaths, normalizedPattern, searchRequest);
            if (!found.lines().isEmpty()) {
                patternText = normalizedPatternText;
            }
        }

        List<String> matches = found.lines();
        String output = matches.isEmpty()
                ? "No matches found for pattern: " + patternText
                : String.join("\n", matches);
        String notes = literalFallbackNote + notFoundNote
                + (found.capped() ? SEARCH_CAPPED_NOTE + "\n" : "");
        return ToolOutput.result(true, 0, notes + output, false);
    }

    private static Pattern compileSearchPattern(String patternText, SearchRequest searchRequest) {
        if (searchRequest.fixedString()) {
            return Pattern.compile(Pattern.quote(patternText), searchRequest.regexFlags());
        }
        return Pattern.compile(patternText, searchRequest.regexFlags());
    }

    private SearchMatches findMatches(Path workspaceDir, List<Path> basePaths, Pattern pattern,
                                      SearchRequest searchRequest) throws IOException {
        List<String> matches = new ArrayList<>();
        // counts match lines and "more matches" notes, not context lines, against MAX_SEARCH_MATCHES
        int reported = 0;
        // A search across many files keeps a few hits per file, so generated files such as test
        // snapshots cannot flood the result; searching one file returns all of its hits.
        int perFileLimit = basePaths.size() == 1 && Files.isRegularFile(basePaths.getFirst())
                ? Integer.MAX_VALUE : MAX_SEARCH_MATCHES_PER_FILE;
        try (Stream<Path> stream = walkFiles(basePaths, searchRequest.maxDepth())) {
            List<Path> files = stream.filter(SearchTool::isReasonableTextFile).toList();

            for (Path file : files) {
                String relativeFilePath = workspaceDir.relativize(file).toString();
                if (!Globs.matchesAny(relativeFilePath, searchRequest.includeGlobs(), searchRequest.caseInsensitive())) {
                    continue;
                }

                List<String> lines = readSearchableLines(file, relativeFilePath);
                if (lines == null) {
                    continue;
                }
                List<Integer> hits = new ArrayList<>();
                long more = 0;
                boolean budgetExhausted = false;
                for (int i = 0; i < lines.size(); i++) {
                    if (!pattern.matcher(lines.get(i)).find()) {
                        continue;
                    }
                    // another result exists but the budget is spent: only then was the search cut short
                    if (searchRequest.filesOnly()) {
                        if (reported >= MAX_SEARCH_MATCHES) {
                            return new SearchMatches(matches, true);
                        }
                        matches.add(relativeFilePath);
                        reported++;
                        break;
                    }
                    if (hits.size() >= perFileLimit) {
                        more++;
                        continue;
                    }
                    if (reported >= MAX_SEARCH_MATCHES) {
                        budgetExhausted = true;
                        break;
                    }
                    hits.add(i);
                    reported++;
                }
                appendSearchHits(matches, relativeFilePath, lines, hits,
                        searchRequest.linesBefore(), searchRequest.linesAfter(),
                        searchRequest.onlyMatching() ? pattern : null);
                if (more > 0) {
                    matches.add(relativeFilePath + ": … " + more
                            + (more == 1 ? " more match" : " more matches") + " in this file; "
                            + "search that file alone to see all.");
                    reported++;
                }
                if (budgetExhausted) {
                    return new SearchMatches(matches, true);
                }
            }
        }
        return new SearchMatches(matches, false);
    }

    /**
     * Adds the hits of one file. Without context a hit is {@code path:N: line}. With {@code -A/-B/-C} the
     * output follows ripgrep: match lines {@code path:N: line}, context lines {@code path-N- line}, and
     * {@code --} between non-adjacent groups, also between files. With {@code onlyMatching} ({@code -o}),
     * as in ripgrep, a hit line becomes one {@code path:N: match} line per non-empty match; context lines
     * stay whole.
     */
    private static void appendSearchHits(List<String> out, String path, List<String> lines, List<Integer> hits,
                                         int before, int after, Pattern onlyMatching) {
        if (before == 0 && after == 0) {
            for (int hit : hits) {
                appendHitLine(out, path, hit, lines.get(hit), onlyMatching);
            }
            return;
        }
        Set<Integer> hitLines = new HashSet<>(hits);
        int printedUpTo = -1;
        for (int hit : hits) {
            int from = Math.max(hit - before, printedUpTo + 1);
            int to = Math.min(hit + after, lines.size() - 1);
            if (from > to) {
                continue; // already printed as context of the previous hit
            }
            if (!out.isEmpty() && (printedUpTo < 0 || from > printedUpTo + 1)) {
                out.add("--");
            }
            for (int k = from; k <= to; k++) {
                if (hitLines.contains(k)) {
                    appendHitLine(out, path, k, lines.get(k), onlyMatching);
                } else {
                    out.add(path + "-" + (k + 1) + "- " + lines.get(k));
                }
            }
            printedUpTo = to;
        }
    }

    /** {@code path:N: line}, or with {@code onlyMatching} one {@code path:N: match} per non-empty match. */
    private static void appendHitLine(List<String> out, String path, int index, String line, Pattern onlyMatching) {
        String prefix = path + ":" + (index + 1) + ": ";
        if (onlyMatching == null) {
            out.add(prefix + line);
            return;
        }
        Matcher matcher = onlyMatching.matcher(line);
        while (matcher.find()) {
            if (!matcher.group().isEmpty()) {
                out.add(prefix + matcher.group());
            }
        }
    }

    /**
     * The lines of one file to search, or {@code null} when the file is skipped. One undecodable file
     * must not abort the walk: a tree carrying binary assets (a .NET {@code wwwroot} with images and
     * fonts) used to fail the whole search on {@code MalformedInputException}.
     */
    private static List<String> readSearchableLines(Path file, String relativePath) {
        try {
            byte[] content = Files.readAllBytes(file);
            if (isBinaryContent(content)) {
                log.debug("Search skipped binary file: {}", relativePath);
                return null;
            }
            // Invalid UTF-8 decodes to U+FFFD instead of throwing, so a non-UTF-8 text file stays
            // searchable for its decodable parts — the same lossy decoding ripgrep applies.
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
            return decoded.lines().toList();
        } catch (IOException e) {
            log.info("Search skipped unreadable file: {} ({})", relativePath, e.getMessage());
            return null;
        }
    }

    /** A NUL byte in the head marks a binary file — the heuristic ripgrep uses. */
    private static boolean isBinaryContent(byte[] content) {
        int limit = Math.min(content.length, BINARY_SNIFF_BYTES);
        for (int i = 0; i < limit; i++) {
            if (content[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code rg --files [path]}: lists the files under the path, filtered by {@code -g} globs. Binary and
     * oversized files are listed too; only the search skips them.
     */
    private ToolResult listSearchFiles(Path workspaceDir, List<Path> basePaths,
                                       SearchRequest searchRequest, String notFoundNote) throws IOException {
        List<String> files;
        try (Stream<Path> stream = walkFiles(basePaths, searchRequest.maxDepth())) {
            files = stream
                    .map(path -> workspaceDir.relativize(path).toString())
                    .filter(path -> Globs.matchesAny(path, searchRequest.includeGlobs(), searchRequest.caseInsensitive()))
                    .sorted()
                    .limit(MAX_SEARCH_MATCHES + 1L)
                    .toList();
        }
        if (files.isEmpty()) {
            return ToolOutput.result(true, 0, notFoundNote + "No files found.", false);
        }
        String output = String.join("\n", files.subList(0, Math.min(files.size(), MAX_SEARCH_MATCHES)));
        if (files.size() > MAX_SEARCH_MATCHES) {
            output += "\n... (more than " + MAX_SEARCH_MATCHES + " files; narrow it with a path or -g <glob>)";
        }
        return ToolOutput.result(true, 0, notFoundNote + output, false);
    }

    /**
     * The visible regular files below each of {@code basePaths}, sorted, each file once even when the
     * paths overlap ({@code ["src", "src/A.java"]}).
     */
    private static Stream<Path> walkFiles(List<Path> basePaths, int maxDepth) throws IOException {
        Stream<Path> all = Stream.empty();
        try {
            for (Path basePath : basePaths) {
                all = Stream.concat(all, Files.walk(basePath, maxDepth));
            }
        } catch (IOException | RuntimeException e) {
            all.close(); // the walks opened so far
            throw e;
        }
        return all.filter(WorkspaceFiles::isVisible)
                .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .distinct()
                .sorted();
    }

    /**
     * Models write grep's BRE alternation {@code a\|b}, which a Java regex reads as a literal pipe.
     * When that finds nothing, the search is retried with {@code a|b}.
     */
    private static boolean shouldRetryWithUnescapedAlternation(String patternText, SearchRequest searchRequest) {
        return !searchRequest.fixedString() && patternText.contains("\\|");
    }

    private static boolean isReasonableTextFile(Path path) {
        try {
            return Files.size(path) <= MAX_TEXT_FILE_SIZE_BYTES;
        } catch (IOException e) {
            return false;
        }
    }
}
