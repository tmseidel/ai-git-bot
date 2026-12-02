package org.remus.giteabot.agent.tools.builtin.context;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.NumberSupport;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** {@code git-blame <path> [startLine endLine]}. */
@Component
@RequiredArgsConstructor
public class GitBlameTool implements WorkspaceTool {

    private final ToolCommandRunner commandRunner;

    @Override
    public Set<String> names() {
        return Set.of("git-blame");
    }

    @Override
    public ToolResult execute(Workspace workspace, List<String> arguments) throws IOException {
        if (arguments == null || arguments.isEmpty()) {
            return new ToolResult(false, -1, "", "git-blame requires a file path");
        }

        String relativePath = arguments.getFirst();
        workspace.resolve(relativePath); // rejects a path outside the workspace

        List<String> command = new ArrayList<>(List.of("git", "blame"));
        if (arguments.size() > 2 && NumberSupport.isInteger(arguments.get(1)) && NumberSupport.isInteger(arguments.get(2))) {
            command.add("-L");
            command.add(arguments.get(1) + "," + arguments.get(2));
        }
        command.add("--");
        command.add(relativePath);
        return commandRunner.run(workspace.path(), command.toArray(String[]::new));
    }
}
