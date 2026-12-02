package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceFiles;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.GlobSet;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@code find}: lists the files whose name or path matches a glob. Accepts both the positional
 * form ({@code <glob> [path]}) and find's own ({@code [path] -name <glob>}).
 */
@Component
public class FindTool implements WorkspaceTool {

    /**
     * The {@code --include} globs as ripgrep reads {@code -g}: when none selects files (no globs, or
     * only {@code !} ones), every file is selected first and the {@code !} ones take files out.
     */
    private static List<String> includeFilter(List<String> includeGlobs) {
        if (includeGlobs.stream().anyMatch(glob -> !glob.startsWith("!"))) {
            return includeGlobs;
        }
        List<String> filter = new ArrayList<>(List.of("**"));
        filter.addAll(includeGlobs);
        return filter;
    }

    private record FindRequest(String relativePath, String globPattern,
                               boolean caseInsensitive, List<String> includeGlobs) {
    }

    @Override
    public Set<String> names() {
        return Set.of("find");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "find requires a glob pattern");
        }

        FindRequest request = parseFindRequest(arguments);
        if (request.globPattern() == null || request.globPattern().isBlank()) {
            return new ToolResult(false, -1, "", "find requires a glob pattern");
        }

        GlobSet nameGlob;
        GlobSet fileFilter;
        try {
            nameGlob = GlobSet.of(List.of(request.globPattern()), request.caseInsensitive());
            fileFilter = GlobSet.of(includeFilter(request.includeGlobs()), request.caseInsensitive());
        } catch (IllegalArgumentException e) {
            return new ToolResult(false, -1, "", e.getMessage());
        }

        Path workspaceDir = workspace.path();
        String globPattern = request.globPattern();
        String relativePath = request.relativePath();
        Path basePath = workspace.resolve(relativePath);

        if (!Files.exists(basePath)) {
            return new ToolResult(false, 1, "", "Path not found: " + relativePath);
        }

        try (Stream<Path> stream = Files.walk(basePath)) {
            List<String> matches = stream
                    .filter(path -> !path.equals(basePath))
                    .filter(WorkspaceFiles::isVisible)
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .map(workspaceDir::relativize)
                    .map(Path::toString)
                    .filter(nameGlob::matches)
                    .filter(fileFilter::matches)
                    .toList();

            String output = matches.isEmpty()
                    ? "No files found for pattern: " + globPattern
                    : String.join("\n", matches);
            return ToolOutput.result(true, 0, output, false);
        }
    }

    private static FindRequest parseFindRequest(List<String> arguments) {
        String relativePath = ".";
        String globPattern = null;
        boolean caseInsensitive = false;
        List<String> includeGlobs = new ArrayList<>();
        List<String> positionalArgs = new ArrayList<>();

        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (argument == null || argument.isBlank()) {
                continue;
            }
            if (argument.startsWith("--include=")) {
                includeGlobs.add(argument.substring("--include=".length()));
                continue;
            }
            if (argument.startsWith("--glob=")) {
                includeGlobs.add(argument.substring("--glob=".length()));
                continue;
            }
            switch (argument) {
                case "--glob", "-g" -> {
                    if (i + 1 < arguments.size()) {
                        includeGlobs.add(arguments.get(++i));
                    }
                    continue;
                }
                case "-name", "-iname" -> {
                    caseInsensitive = "-iname".equals(argument);
                    if (i + 1 < arguments.size()) {
                        globPattern = arguments.get(++i);
                    }
                    continue;
                }
                case "-type" -> {
                    if (i + 1 < arguments.size()) {
                        i++;
                    }
                    continue;
                }
            }
            if (argument.startsWith("-")) {
                continue;
            }
            positionalArgs.add(argument);
        }

        if (globPattern != null) {
            if (!positionalArgs.isEmpty()) {
                relativePath = positionalArgs.getFirst();
            }
        } else if (positionalArgs.size() >= 2) {
            globPattern = positionalArgs.getFirst();
            relativePath = positionalArgs.get(1);
        } else if (positionalArgs.size() == 1) {
            globPattern = positionalArgs.getFirst();
        }

        return new FindRequest(relativePath, globPattern, caseInsensitive, includeGlobs);
    }
}
