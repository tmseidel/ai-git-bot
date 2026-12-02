package org.remus.giteabot.agent.tools.builtin.file;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** {@code mkdir <path>}: creates a directory and its parents. */
@Slf4j
@Component
public class MkdirTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("mkdir");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "mkdir requires a path argument");
        }
        String relativePath = arguments.getFirst();
        Path dirPath = workspace.resolve(relativePath);
        if (Files.isDirectory(dirPath)) {
            return new ToolResult(false, 1, "",
                    "mkdir would not change workspace; directory already exists: " + relativePath);
        }
        Files.createDirectories(dirPath);
        log.info("mkdir: created directory {}", relativePath);
        return new ToolResult(true, 0, "Directory created: " + relativePath, "");
    }
}
