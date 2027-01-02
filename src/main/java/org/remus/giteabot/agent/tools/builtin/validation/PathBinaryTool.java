package org.remus.giteabot.agent.tools.builtin.validation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The fallback for a configured validation tool without a dedicated component (mvn, gradle, …):
 * runs the binary of that name from {@code PATH} with the supplied arguments.
 * <p>
 * Deliberately not a {@link org.remus.giteabot.agent.tools.builtin.WorkspaceTool}: it has no fixed
 * name, it answers to whatever the operator configured.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PathBinaryTool {

    private final ToolCommandRunner commandRunner;

    public ToolResult execute(Workspace workspace, String tool, List<String> arguments) {
        if (InlineCodeCheck.runsInlineCode(tool, arguments)) {
            log.info("Refusing {}: inline code is no validation", tool);
            return ToolResult.failure("""
                    `%s` is a validation tool and does not run inline code: its exit code would say nothing \
                    about the project. Run the project's existing tests or check a file instead. For inline \
                    code use the `execute-code` tool, if you have it.""".formatted(tool));
        }

        List<String> command = new ArrayList<>();
        command.add(tool);
        if (arguments != null) {
            command.addAll(arguments);
        }

        log.info("Executing tool: {} {}", tool,
                arguments != null ? String.join(" ", arguments) : "");

        return commandRunner.run(workspace.path(), command.toArray(String[]::new));
    }
}
