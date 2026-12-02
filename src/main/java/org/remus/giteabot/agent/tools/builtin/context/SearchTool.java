package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.ProcessSupport;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * {@code rg} / {@code ripgrep} / {@code grep}: content search with the ripgrep binary, printed as ripgrep
 * prints it with headings (the path once, then {@code N:line}, context {@code N-line}, {@code --} between
 * groups, a blank line between files). The arguments are
 * parsed by {@link SearchRequest}, and only the parsed request reaches ripgrep (see {@link Ripgrep}).
 *
 * <p>ripgrep searches files in parallel, so they arrive in any order. The tool sorts them by path and keeps
 * the first {@value #MAX_SEARCH_MATCHES} matching lines, so the same search always shows the same result.
 * Searching directories, it shows at most {@value #MAX_SEARCH_MATCHES_PER_FILE} matches per file unless
 * {@code -m} says otherwise, so generated files cannot fill the result; a file with more is marked
 * {@code (showing 5 of 5+)}.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SearchTool implements WorkspaceTool {

    static final int MAX_SEARCH_MATCHES = 200;
    static final int MAX_SEARCH_MATCHES_PER_FILE = 5;
    private static final long MAX_TEXT_FILE_SIZE_BYTES = 1_000_000;
    /** A match line in ripgrep's {@code --heading} output, {@code 12:text}. */
    private static final Pattern MATCH_LINE = Pattern.compile("\\d+:.*");

    /**
     * Said first when the search stops at {@value #MAX_SEARCH_MATCHES} results, so the model does not take
     * the list as every match in the searched paths.
     */
    static final String SEARCH_CAPPED_NOTE = "Search stopped after " + MAX_SEARCH_MATCHES
            + " results; files later in path order may match too. "
            + "Narrow it with a path, -g <glob> or a more specific pattern.";
    /** Said first when {@code --files}, {@code -l} or {@code -c} lists more than {@value #MAX_SEARCH_MATCHES} files. */
    static final String FILES_CAPPED_NOTE = "More than " + MAX_SEARCH_MATCHES + " files; showing the first "
            + MAX_SEARCH_MATCHES + ". Narrow it with a path or -g <glob>.";
    static final String NOT_INSTALLED = "The search tool needs ripgrep (rg), which is not installed on this host.";

    private final ToolCommandRunner commandRunner;

    /** Result lines, and whether more existed than are shown. */
    record Lines(List<String> lines, boolean capped) {
    }

    /**
     * One file of ripgrep's {@code --heading} output: its lines without the path, the indexes of its match lines,
     * how many matches to show, and whether it has more than the per-file limit lets through.
     */
    private record Block(List<String> lines, List<Integer> matchAt, int shown, boolean cut) {
    }

    /** Both ripgrep names, because models ask for either, and {@code grep}. */
    @Override
    public Set<String> names() {
        return Set.of("rg", "ripgrep", "grep");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        Path workspaceDir = workspace.path().toAbsolutePath().normalize();
        if (arguments == null || arguments.isEmpty()) {
            log.info("rg: no pattern argument (path .)");
            return new ToolResult(false, -1, "", "Search tool requires at least a pattern argument");
        }

        SearchRequest request;
        try {
            request = SearchRequest.parse(arguments);
        } catch (IllegalArgumentException e) {
            return new ToolResult(false, -1, "", e.getMessage());
        }
        if (request.patterns().isEmpty() && !request.listFiles()) {
            log.info("rg: no pattern argument (paths {})", request.paths());
            return new ToolResult(false, -1, "", "Search tool requires at least a pattern argument");
        }
        // As in ripgrep, every given path is searched; one that does not exist is named in a note
        // instead of failing the call, and only if none exists does the call fail.
        List<String> searchPaths = new ArrayList<>();
        List<String> notFound = new ArrayList<>();
        boolean singleFile = false;
        for (String relativePath : request.paths()) {
            try {
                Path basePath = workspace.resolve(relativePath);
                if (Files.exists(basePath)) {
                    String relative = workspaceDir.relativize(basePath.toAbsolutePath().normalize()).toString();
                    searchPaths.add(relative.isEmpty() ? "." : relative);
                    singleFile = Files.isRegularFile(basePath);
                } else {
                    log.info("rg: path not found: {}", relativePath);
                    notFound.add(relativePath);
                }
            } catch (PathRejectedException e) {
                // a single path fails the call like in every other tool; one of several becomes a note
                if (request.paths().size() == 1) {
                    throw e;
                }
                log.info("rg: rejected path {}: {}", relativePath, e.getMessage());
                notFound.add(relativePath + " (" + e.getMessage() + ")");
            }
        }
        if (searchPaths.isEmpty()) {
            return new ToolResult(false, 1, "", "Path not found: " + String.join(", ", notFound));
        }
        if (!ProcessSupport.isOnPath(Ripgrep.BINARY)) {
            log.warn("rg: ripgrep is not installed");
            return new ToolResult(false, -1, "", NOT_INSTALLED);
        }
        // Notes go first: the output cap keeps only the head of a long output and would cut them off.
        String notes = notFound.isEmpty() ? "" : "Not searched, path not found: " + String.join(", ", notFound) + "\n";
        boolean searchesOneFile = searchPaths.size() == 1 && singleFile;

        try {
            Ripgrep.Result result = search(workspaceDir, request, searchPaths, searchesOneFile);
            if (result.regexError()) {
                // models write unescaped parentheses and the like: search the text they meant
                notes += "Note: '" + request.patternText() + "' is not a valid regex (" + result.regexErrorDescription()
                        + "), so it was searched as a literal string. Escape special characters (e.g. \\() or use -F.\n";
                result = search(workspaceDir, request.asFixedString(), searchPaths, searchesOneFile);
            }
            if (!result.finished()) {
                return new ToolResult(false, -1, "", "Search timed out after " + commandRunner.timeoutSeconds()
                        + " seconds; narrow it with a path, -g <glob> or a simpler pattern.");
            }
            if (result.failed()) {
                return failure(result);
            }
            if (request.listFiles()) {
                return listing(notes, result.output(), "No files found.");
            }
            String noMatches = "No matches found for pattern: " + request.patternText();
            if (request.filesOnly() || request.count()) {
                return listing(notes, result.output(), noMatches);
            }
            Lines found = result.output();
            String output = found.lines().isEmpty() ? noMatches : String.join("\n", found.lines());
            return ToolOutput.result(true, 0, notes + (found.capped() ? SEARCH_CAPPED_NOTE + "\n" : "") + output, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ToolResult(false, -1, "", "Search interrupted");
        }
    }

    /**
     * One ripgrep run for the request: {@code --files} and {@code -l}/{@code -c} list files, anything else
     * prints the matching lines.
     */
    private Ripgrep.Result search(Path workspaceDir, SearchRequest request, List<String> searchPaths,
                                  boolean searchesOneFile) throws IOException, InterruptedException {
        if (request.listFiles()) {
            return run(workspaceDir, Ripgrep.command(request, List.of("--files"), searchPaths),
                    SearchTool::firstSortedLines);
        }
        List<String> mode = new ArrayList<>(List.of("--max-filesize", String.valueOf(MAX_TEXT_FILE_SIZE_BYTES)));
        if (request.filesOnly() || request.count()) {
            mode.add(request.filesOnly() ? "--files-with-matches" : "--count");
            mode.add("--with-filename");
            addMaxCount(mode, request.maxCount());
            return run(workspaceDir, Ripgrep.command(request, mode, searchPaths), SearchTool::firstSortedLines);
        }
        mode.addAll(List.of("--heading", "--line-number", "--with-filename",
                "--max-columns", String.valueOf(Ripgrep.MAX_COLUMNS), "--max-columns-preview"));
        Integer perFile = request.maxCount() != null ? request.maxCount()
                : searchesOneFile ? null : MAX_SEARCH_MATCHES_PER_FILE;
        // one more than is shown, to know which files have more
        addMaxCount(mode, perFile == null ? null : perFile + 1);
        if (request.linesBefore() > 0) {
            mode.add("--before-context");
            mode.add(String.valueOf(request.linesBefore()));
        }
        if (request.linesAfter() > 0) {
            mode.add("--after-context");
            mode.add(String.valueOf(request.linesAfter()));
        }
        return run(workspaceDir, Ripgrep.command(request, mode, searchPaths),
                stdout -> firstMatchingLines(stdout, perFile, request.linesAfter()));
    }

    private static void addMaxCount(List<String> command, Integer maxCount) {
        if (maxCount != null) {
            command.add("--max-count");
            command.add(String.valueOf(maxCount));
        }
    }

    private Ripgrep.Result run(Path workspaceDir, List<String> command, Ripgrep.OutputParser parser)
            throws IOException, InterruptedException {
        log.debug("rg: running {}", command);
        return Ripgrep.run(workspaceDir, command, commandRunner.timeoutSeconds(), parser);
    }

    private static ToolResult failure(Ripgrep.Result result) {
        log.info("rg: ripgrep failed with exit code {}: {}", result.exitCode(), result.stderr().strip());
        return new ToolResult(false, -1, "", "Search failed: " + result.stderr().strip());
    }

    /** Paths, {@code path:count} lines or a file list, with the note first when there were more. */
    private static ToolResult listing(String notes, Lines lines, String empty) {
        if (lines.lines().isEmpty()) {
            return ToolOutput.result(true, 0, notes + empty, false);
        }
        String cappedNote = lines.capped() ? FILES_CAPPED_NOTE + "\n" : "";
        return ToolOutput.result(true, 0, notes + cappedNote + String.join("\n", lines.lines()), false);
    }

    /**
     * The first {@value #MAX_SEARCH_MATCHES} lines in sorted order, each once: overlapping search paths
     * ({@code doc doc/A.md}) make ripgrep name a file twice.
     */
    private static Lines firstSortedLines(BufferedReader stdout) throws IOException {
        TreeSet<String> lines = new TreeSet<>();
        String line;
        while ((line = stdout.readLine()) != null) {
            if (!line.isBlank()) {
                lines.add(displayPath(line));
                // one more than is shown, to know whether there were more: exactly 200 is not capped
                if (lines.size() > MAX_SEARCH_MATCHES + 1) {
                    lines.pollLast();
                }
            }
        }
        boolean capped = lines.size() > MAX_SEARCH_MATCHES;
        return new Lines(new ArrayList<>(lines).subList(0, Math.min(lines.size(), MAX_SEARCH_MATCHES)), capped);
    }

    /**
     * Reads ripgrep's {@code --heading} output: per file a path line, then {@code N:match} and {@code N-context}
     * lines with {@code --} between groups, then a blank line. Each line is looked at once, to note where the
     * matches are. ripgrep was asked for one match more than {@code perFile} allows, so a file that has more is
     * known. Only the files that sort first and hold {@value #MAX_SEARCH_MATCHES} matches are kept.
     */
    private static Lines firstMatchingLines(BufferedReader stdout, Integer perFile, int linesAfter)
            throws IOException {
        TreeMap<String, Block> kept = new TreeMap<>();
        int keptMatches = 0;
        boolean dropped = false;
        String path;
        while ((path = nextNonBlank(stdout)) != null) {
            List<String> lines = new ArrayList<>();
            List<Integer> matchAt = new ArrayList<>();
            String line;
            while ((line = stdout.readLine()) != null && !line.isEmpty()) {
                if (MATCH_LINE.matcher(line).matches()) {
                    matchAt.add(lines.size());
                }
                lines.add(line);
            }
            String file = displayPath(path);
            if (kept.containsKey(file)) {
                continue; // the same file through two overlapping search paths
            }
            boolean cut = perFile != null && matchAt.size() > perFile;
            Block block = new Block(lines, matchAt, cut ? perFile : matchAt.size(), cut);
            kept.put(file, block);
            keptMatches += block.shown();
            // the last file is not needed when the ones before it already fill the result
            while (kept.size() > 1 && keptMatches - kept.lastEntry().getValue().shown() >= MAX_SEARCH_MATCHES) {
                keptMatches -= kept.pollLastEntry().getValue().shown();
                dropped = true;
            }
        }
        return print(kept, perFile, linesAfter, dropped);
    }

    /**
     * Prints the kept files as ripgrep does with headings, up to {@value #MAX_SEARCH_MATCHES} matches: the path,
     * marked {@code (showing 5 of 5+)} when the file has more matches than are shown, its lines, and a blank
     * line between files. When files were cut at {@code perFile} matches, a last line says so.
     */
    private static Lines print(TreeMap<String, Block> files, Integer perFile, int linesAfter, boolean dropped) {
        List<String> out = new ArrayList<>();
        int reported = 0;
        int shownFiles = 0;
        int cutFiles = 0;
        boolean full = false;
        for (Map.Entry<String, Block> file : files.entrySet()) {
            Block block = file.getValue();
            int shown = block.shown();
            boolean more = block.cut();
            if (shown > MAX_SEARCH_MATCHES - reported) {
                shown = MAX_SEARCH_MATCHES - reported;
                more = true;
                full = true;
            }
            if (shown == 0 && more) {
                continue; // -m 0
            }
            if (!out.isEmpty()) {
                out.add("");
            }
            out.add(file.getKey() + (more ? " (showing " + shown + " of " + shown + "+)" : ""));
            out.addAll(firstMatches(block, shown, linesAfter));
            reported += shown;
            shownFiles++;
            if (block.cut()) {
                cutFiles++;
            }
            if (full) {
                break;
            }
        }
        if (cutFiles > 0) {
            out.add("");
            out.add(reported + (reported == 1 ? " match" : " matches") + " in " + shownFiles
                    + (shownFiles == 1 ? " file; " : " files; ") + cutFiles + (cutFiles == 1 ? " file" : " files")
                    + " cut at " + perFile + " matches per file, pass -m N to see more.");
        }
        return new Lines(out, full || dropped);
    }

    /**
     * The file's lines up to its {@code n}th match and that match's {@code linesAfter} lines of context, but not
     * the next match, the context in front of it or the {@code --} before it.
     */
    private static List<String> firstMatches(Block block, int n, int linesAfter) {
        List<String> lines = block.lines();
        if (n >= block.matchAt().size()) {
            return lines;
        }
        int last = block.matchAt().get(n - 1);
        int end = Math.min(last + 1 + linesAfter, block.matchAt().get(n));
        int keep = last + 1;
        while (keep < end && !"--".equals(lines.get(keep))) {
            keep++;
        }
        return lines.subList(0, keep);
    }

    private static String nextNonBlank(BufferedReader reader) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.isBlank()) {
                return line;
            }
        }
        return null;
    }

    /** Searching {@code .} makes ripgrep print {@code ./src/A.java}; results name {@code src/A.java}. */
    private static String displayPath(String path) {
        return path.startsWith("./") ? path.substring(2) : path;
    }
}
