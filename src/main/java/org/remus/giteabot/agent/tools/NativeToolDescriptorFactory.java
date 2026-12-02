package org.remus.giteabot.agent.tools;

import org.remus.giteabot.agent.tools.model.ToolDefinition;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Assembles the JSON-schema surface advertised via the AI provider's native function-calling API:
 * the built-in definitions of a role, the configured validation tools (coding only) and the MCP
 * tools of the run.
 */
final class NativeToolDescriptorFactory {

    private final ValidationToolDefinitions validationTools;

    NativeToolDescriptorFactory(ValidationToolDefinitions validationTools) {
        this.validationTools = validationTools;
    }

    /**
     * Built-in tools are filtered through {@code allowedBuiltinTools} (a {@code null} set disables
     * filtering for other roles — test paths only; REVIEW always requires an explicit non-null
     * allowlist). MCP tools are passed through unchanged — MCP filtering happens via
     * {@code McpToolSelectionService}.
     */
    List<ToolDescriptor> descriptors(ToolRole role, McpToolCatalog mcpCatalog, Set<String> allowedBuiltinTools) {
        Set<String> allowed = role == ToolRole.REVIEW
                ? BuiltinToolDefinitions.reviewToolNames(allowedBuiltinTools)
                : allowedBuiltinTools;
        List<ToolDescriptor> out = new ArrayList<>();
        for (ToolDefinition definition : BuiltinToolDefinitions.ALL) {
            if (definition.isAdvertisedTo(role) && isAllowed(definition.name(), allowed)) {
                out.add(new ToolDescriptor(definition.name(), definition.description(), definition.schema()));
            }
        }
        if (role == ToolRole.CODING) {
            for (String name : validationTools.names()) {
                if (isAllowed(name, allowed)) {
                    // every validation tool takes positional args
                    out.add(new ToolDescriptor(name, validationTools.description(name),
                            ToolSchemas.varargsSchema()));
                }
            }
        }
        if (mcpCatalog != null) {
            for (McpToolDefinition info : mcpCatalog.tools()) {
                out.add(new ToolDescriptor(info.qualifiedName(), info.description(),
                        ToolSchemas.fromMap(info.inputSchema())));
            }
        }
        return List.copyOf(out);
    }

    private static boolean isAllowed(String name, Set<String> allowed) {
        return allowed == null || allowed.contains(name);
    }
}
