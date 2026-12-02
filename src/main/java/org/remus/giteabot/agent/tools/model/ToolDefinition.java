package org.remus.giteabot.agent.tools.model;

import tools.jackson.databind.JsonNode;

import java.util.Set;

/**
 * Declaration of one built-in (non-validation) tool: classification, role membership, native
 * description and JSON schema.
 *
 * <p>{@code usageHint} is the tool's line in the prompt's tool-selection strategy: <em>when</em>
 * to reach for it — what it does is the description's job. It travels with the definition so the
 * strategy is derived from the tools an agent can actually call, and a tool that is not selected
 * is never mentioned. {@code null} when the tool needs no strategy line.</p>
 *
 * <p>A data type of the tool catalog: declared by {@code BuiltinToolDefinitions} and read only
 * inside {@code org.remus.giteabot.agent.tools}.</p>
 *
 * <p>A definition without a schema is a classification-only alias: it has a {@link ToolKind}
 * but is never advertised to the LLM.</p>
 */
public record ToolDefinition(String name, ToolKind kind, Set<ToolRole> roles,
                      String description, JsonNode schema, String usageHint) {

    public static ToolDefinition of(String name, ToolKind kind, Set<ToolRole> roles,
                             String description, JsonNode schema) {
        return new ToolDefinition(name, kind, roles, description, schema, null);
    }

    /** Runtime-only alias: classified but never exposed to the LLM (schema == null). */
    public static ToolDefinition silentAlias(String name, ToolKind kind) {
        return new ToolDefinition(name, kind, Set.of(), null, null, null);
    }

    /** Copy of this definition carrying the tool-selection strategy line. */
    public ToolDefinition withHint(String hint) {
        return new ToolDefinition(name, kind, roles, description, schema, hint);
    }

    /** Whether the tool is advertised to the LLM at all (aliases are not). */
    public boolean isAdvertised() {
        return schema != null;
    }

    /** Whether the tool is advertised to the given role. */
    public boolean isAdvertisedTo(ToolRole role) {
        return isAdvertised() && roles.contains(role);
    }
}
