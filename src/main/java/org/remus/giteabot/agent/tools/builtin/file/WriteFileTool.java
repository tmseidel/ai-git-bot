package org.remus.giteabot.agent.tools.builtin.file;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** {@code write-file <path> <content>}: creates or overwrites a file, refusing a write that changes nothing. */
@Slf4j
@Component
public class WriteFileTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("write-file");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.size() < 2) {
            return new ToolResult(false, -1, "", "write-file requires two arguments: <path> <content>");
        }
        String relativePath = arguments.get(0);
        String content      = arguments.get(1);
        Path filePath = workspace.resolve(relativePath);
        if (Files.exists(filePath) && Files.isRegularFile(filePath)) {
            String existingContent = Files.readString(filePath, StandardCharsets.UTF_8);
            if (existingContent.equals(content)) {
                return new ToolResult(false, 1, "",
                        "write-file would not change file: " + relativePath
                                + ". Provide different content or skip this tool.");
            }
        }
        Files.createDirectories(filePath.getParent());
        Files.writeString(filePath, content, StandardCharsets.UTF_8);
        log.info("write-file: wrote {} bytes to {}", content.length(), relativePath);
        return new ToolResult(true, 0, "File written: " + relativePath, "");
    }
}
