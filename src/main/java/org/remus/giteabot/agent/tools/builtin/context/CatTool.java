package org.remus.giteabot.agent.tools.builtin.context;

import org.remus.giteabot.agent.tools.builtin.ToolOutput;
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

/** {@code cat <path> [startLine] [endLine]}: prints a file, or a line range of it, with line numbers. */
@Component
public class CatTool implements WorkspaceTool {

    @Override
    public Set<String> names() {
        return Set.of("cat");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "cat requires a file path");
        }

        String relativePath = arguments.getFirst();
        int startLine = 1;
        int endLine = Integer.MAX_VALUE;
        try {
            // A blank slot is a property the caller did not send: ToolArguments keeps the declared
            // positions, so cat's {"path": "…", "endLine": 50} must not arrive as startLine=50.
            if (arguments.size() > 1 && arguments.get(1) != null && !arguments.get(1).isBlank()) {
                startLine = Integer.parseInt(arguments.get(1));
            }
            if (arguments.size() > 2 && arguments.get(2) != null && !arguments.get(2).isBlank()) {
                endLine = Integer.parseInt(arguments.get(2));
            }
        } catch (NumberFormatException e) {
            return new ToolResult(false, -1, "", "cat line arguments must be integers");
        }

        if (startLine < 1 || endLine < startLine) {
            return new ToolResult(false, -1, "", "Invalid line range for cat");
        }

        Path filePath = workspace.resolve(relativePath);

        if (!Files.isRegularFile(filePath)) {
            return new ToolResult(false, 1, "", "File not found: " + relativePath);
        }

        List<String> lines = Files.readAllLines(filePath, StandardCharsets.UTF_8);
        int lastLine = Math.min(endLine, lines.size());
        StringBuilder output = new StringBuilder();
        for (int i = startLine; i <= lastLine; i++) {
            output.append(String.format("%d | %s%n", i, lines.get(i - 1)));
        }
        if (output.isEmpty()) {
            output.append("No content in requested line range.");
        }
        return ToolOutput.result(true, 0, output.toString().stripTrailing(), false);
    }
}
