package org.remus.giteabot.agent.tools.builtin;

import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * One built-in tool the agent can run against a {@link Workspace}. Every implementation is a Spring
 * component; {@link org.remus.giteabot.agent.validation.ToolExecutionService} collects them by name.
 * <p>
 * A tool does not decide whether it is offered to a caller, nor which family it belongs to — both are
 * {@link org.remus.giteabot.agent.tools.ToolCatalog}'s job, and the service checks the catalog before
 * it ever reaches the tool.
 */
public interface WorkspaceTool {

    /**
     * The names the tool answers to, as the catalog lists them. Context and file names are lowercase
     * (the service normalizes the requested name before the lookup); validation names are matched
     * exactly, because they are also the configured tool names.
     */
    Set<String> names();

    /**
     * Runs the tool.
     * <p>
     * A path the workspace rejects ({@link Workspace#resolve} throws
     * {@link org.remus.giteabot.agent.validation.PathRejectedException}) and any other I/O failure may
     * simply propagate: the service turns both into a failed {@link ToolResult}.
     *
     * @param workspace the cloned repository the tool works in
     * @param arguments the tool's arguments; may be {@code null}
     */
    ToolResult execute(Workspace workspace, List<String> arguments) throws IOException;
}
