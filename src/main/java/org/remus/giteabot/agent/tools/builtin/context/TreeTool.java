package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.agent.tools.builtin.ToolOutput;
import org.remus.giteabot.agent.tools.builtin.WorkspaceFiles;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** {@code tree [path] [depth]}: an indented listing of a directory, at most {@value #MAX_TREE_DEPTH} levels deep. */
@Component
public class TreeTool implements WorkspaceTool {

    private static final int MAX_TREE_DEPTH = 6;

    @Override
    public Set<String> names() {
        return Set.of("tree");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        String relativePath = ".";
        int maxDepth = 3;
        if (arguments != null && !arguments.isEmpty()) {
            if (arguments.size() == 1 && NumberSupport.isInteger(arguments.getFirst())) {
                maxDepth = Integer.parseInt(arguments.getFirst());
            } else {
                relativePath = arguments.getFirst();
                if (arguments.size() > 1 && NumberSupport.isInteger(arguments.get(1))) {
                    maxDepth = Integer.parseInt(arguments.get(1));
                }
            }
        }
        maxDepth = Math.clamp(maxDepth, 1, MAX_TREE_DEPTH);

        Path basePath = workspace.resolve(relativePath);

        if (!Files.exists(basePath)) {
            return new ToolResult(false, 1, "", "Path not found: " + relativePath);
        }

        try (Stream<Path> stream = Files.walk(basePath, maxDepth)) {
            List<String> lines = stream
                    .filter(WorkspaceFiles::isVisible)
                    .sorted(Comparator.naturalOrder())
                    .map(path -> formatTreeEntry(basePath, path))
                    .toList();
            return ToolOutput.result(true, 0, String.join("\n", lines), false);
        }
    }

    private static String formatTreeEntry(Path basePath, Path path) {
        Path relative = basePath.relativize(path);
        int depth = relative.getNameCount();
        String indent = depth <= 1 ? "" : "  ".repeat(depth - 1);
        String name = depth == 0 ? basePath.getFileName().toString() : relative.getFileName().toString();
        if (Files.isDirectory(path)) {
            name += "/";
        }
        return indent + name;
    }
}
