package org.remus.giteabot.agent.tools.builtin.file;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@code move-file <source> <destination>}: moves or renames one file, or a directory with everything
 * in it. The content never passes through the model, so it stays byte-identical and Git recognizes the
 * rename. An existing destination is refused, never overwritten or merged into. The one exception is
 * moving a directory onto an empty one: models tend to {@code mkdir} the destination first.
 */
@Slf4j
@Component
public class MoveFileTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("move-file");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.size() < 2) {
            return new ToolResult(false, -1, "", "move-file requires two arguments: <source> <destination>");
        }

        String source = arguments.getFirst();
        Path sourcePath = workspace.resolve(source);
        if (!Files.exists(sourcePath)) {
            return new ToolResult(false, 1, "", "move-file: source not found: " + source);
        }
        if (sourcePath.equals(workspace.resolve("."))) {
            return new ToolResult(false, 1, "", "move-file: the repository root cannot be moved");
        }

        String destination = arguments.get(1);
        Path destinationPath = workspace.resolve(destination);
        boolean replacesEmptyDirectory = Files.isDirectory(sourcePath) && isEmptyDirectory(destinationPath);
        if (Files.exists(destinationPath) && !replacesEmptyDirectory) {
            return new ToolResult(false, 1, "", """
                    move-file: destination already exists: %s. Pass the full new path, including the file or \
                    directory name; nothing is overwritten or merged.""".formatted(destination));
        }
        if (destinationPath.startsWith(sourcePath)) {
            return new ToolResult(false, 1, "",
                    "move-file: cannot move %s into itself: %s".formatted(source, destination));
        }
        if (replacesEmptyDirectory) {
            Files.delete(destinationPath);
        }
        Files.createDirectories(destinationPath.getParent());
        Files.move(sourcePath, destinationPath);
        log.info("move-file: moved {} to {}", source, destination);
        return new ToolResult(true, 0, "Moved: %s -> %s".formatted(source, destination), "");
    }

    private static boolean isEmptyDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path)) {
            return false;
        }
        try (Stream<Path> entries = Files.list(path)) {
            return entries.findAny().isEmpty();
        }
    }
}
