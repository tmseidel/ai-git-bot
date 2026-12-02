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

/** {@code delete-file <path>}: deletes one file. */
@Slf4j
@Component
public class DeleteFileTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("delete-file");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "delete-file requires a path argument");
        }
        String relativePath = arguments.getFirst();
        Path filePath = workspace.resolve(relativePath);
        boolean deleted = Files.deleteIfExists(filePath);
        if (deleted) {
            log.info("delete-file: deleted {}", relativePath);
            return new ToolResult(true, 0, "File deleted: " + relativePath, "");
        } else {
            log.warn("delete-file: file did not exist: {}", relativePath);
            return new ToolResult(false, 1, "",
                    "delete-file would not change workspace; file did not exist: " + relativePath);
        }
    }
}
