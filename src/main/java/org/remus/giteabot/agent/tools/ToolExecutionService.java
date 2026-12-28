package org.remus.giteabot.agent.tools;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.tools.builtin.WorkspaceTool;
import org.remus.giteabot.agent.tools.builtin.validation.PathBinaryTool;
import org.remus.giteabot.agent.tools.model.ToolKind;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dispatches the agent's built-in tool calls to their {@link WorkspaceTool} components.
 * <p>
 * Each tool is its own Spring component under {@code org.remus.giteabot.agent.tools.builtin};
 * this service collects them by name. {@link ToolCatalog} is the authority on which family a name
 * belongs to: every call is checked against the catalog before it reaches a tool. There is one entry
 * point per family, so a caller can be limited to the families it may use (the writer agent, for
 * example, only ever calls {@link #executeContextTool}).
 * <p>
 * A tool lets a rejected path and other I/O failures propagate; they become a failed
 * {@link ToolResult} here, in one place.
 */
@Slf4j
@Service
public class ToolExecutionService {

    private final ToolCatalog catalog;
    private final PathBinaryTool pathBinaryTool;
    private final Map<String, WorkspaceTool> toolsByName;

    public ToolExecutionService(ToolCatalog catalog, List<WorkspaceTool> tools, PathBinaryTool pathBinaryTool) {
        this.catalog = catalog;
        this.pathBinaryTool = pathBinaryTool;
        this.toolsByName = index(tools);
    }

    /** Two tools claiming the same name is a wiring bug, so it fails the application start. */
    private static Map<String, WorkspaceTool> index(List<WorkspaceTool> tools) {
        Map<String, WorkspaceTool> byName = new HashMap<>();
        for (WorkspaceTool tool : tools) {
            for (String name : tool.names()) {
                WorkspaceTool previous = byName.putIfAbsent(name, tool);
                if (previous != null) {
                    throw new IllegalStateException("Tool name '" + name + "' is claimed by both "
                            + previous.getClass().getName() + " and " + tool.getClass().getName());
                }
            }
        }
        log.debug("Registered built-in tools: {}", byName.keySet());
        return Map.copyOf(byName);
    }

    /**
     * Executes a configured validation tool in the given workspace: the component registered for a
     * name the catalog classifies as validation ({@code execute}, {@code npm}, {@code yarn}),
     * otherwise the binary of that name from {@code PATH} (mvn, gradle, …). Rejects tools not in
     * {@link ToolCatalog#validationToolNames()}.
     */
    public ToolResult executeTool(Workspace workspace, String tool, List<String> arguments) {
        return dispatch(ToolKind.VALIDATION, workspace, tool, arguments, catalog.validationToolNames());
    }

    /**
     * Executes a read-only repository exploration tool in the given workspace.
     */
    public ToolResult executeContextTool(Workspace workspace, String tool, List<String> arguments) {
        return dispatch(ToolKind.CONTEXT, workspace, normalize(tool), arguments, catalog.contextToolNames());
    }

    /**
     * Executes a file tool (write-file, patch-file, mkdir, delete-file, move-file, download-file,
     * upload-file) in the given workspace.  Results are passed back to the AI but never posted as
     * public issue comments.
     *
     * @param workspace The workspace (cloned repo root)
     * @param tool      One of {@link ToolCatalog#fileToolNames()}
     * @param arguments Tool-specific arguments
     * @return The execution result
     */
    public ToolResult executeFileTool(Workspace workspace, String tool, List<String> arguments) {
        return dispatch(ToolKind.FILE, workspace, normalize(tool), arguments, catalog.fileToolNames());
    }

    /**
     * The route every entry point shares: a name outside {@code available}, the family's names in the
     * catalog, is refused; a registered tool runs if the catalog classifies the name as this family;
     * without one, a validation name runs as the binary from {@code PATH} and any other name is
     * reported as not implemented. The family check only matters for validation, where an operator
     * may configure a name the catalog knows as another family ("find" is the binary there, not the
     * find context tool).
     */
    private ToolResult dispatch(ToolKind family, Workspace workspace, String name, List<String> arguments,
                                List<String> available) {
        if (!available.contains(name)) {
            return ToolResult.failure("%s tool '%s' is not available. Available tools: %s".formatted(label(family), name, available));
        }
        WorkspaceTool tool = catalog.kindOf(name) == family ? toolsByName.get(name) : null;
        if (tool != null) {
            return run(tool, name, workspace, arguments);
        }

        if (family == ToolKind.VALIDATION) {
            return pathBinaryTool.execute(workspace, name, arguments);
        }

        return ToolResult.failure("%s tool '%s' is not implemented".formatted(label(family), name));
    }

    private static String label(ToolKind family) {
        return switch (family) {
            case CONTEXT -> "Repository";
            case FILE -> "File";
            case VALIDATION -> "Validation";
            default -> "Unknown";
        };
    }

    /**
     * Runs a tool and turns what it let propagate into a failed result: a rejected path keeps its
     * message, which already says what was wrong; any other I/O failure is named after the tool.
     */
    private static ToolResult run(WorkspaceTool tool, String name, Workspace workspace, List<String> arguments) {
        try {
            return tool.execute(workspace, arguments);
        } catch (PathRejectedException e) {
            log.info("{}: rejected path: {}", name, e.getMessage());
            return ToolResult.failure(e.getMessage());
        } catch (IOException e) {
            log.info("{}: failed: {}", name, e.getMessage());
            return ToolResult.failure(name + " failed: " + e.getMessage());
        }
    }

    private static String normalize(String tool) {
        return tool != null ? tool.strip().toLowerCase() : "";
    }
}
