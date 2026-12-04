package org.remus.giteabot.agent.tools;

import org.remus.giteabot.agent.issueimpl.IssueNotificationService;
import org.remus.giteabot.agent.tools.model.ToolDefinition;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolKind;
import org.remus.giteabot.agent.tools.model.ToolRole;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Single entry point to the agent's tool taxonomy <em>and</em> the JSON-schema surface advertised
 * to the AI provider's native function-calling API. This class only answers questions; each
 * responsibility lives in a package-private collaborator:
 *
 * <ul>
 *   <li>{@link BuiltinToolDefinitions} — the declaration of every built-in tool, one
 *       {@link ToolDefinition} (kind, roles, description, schema, usage hint) each. Adding a tool
 *       means appending one entry there.</li>
 *   <li>{@link ValidationToolDefinitions} — the validation tools (mvn, gradle, npm, …), sourced
 *       from {@link AgentConfigProperties.ValidationConfig#getAvailableTools()}.</li>
 *   <li>{@link ToolClassifier} — kind, silence and display bucket of a tool name.</li>
 *   <li>{@link NativeToolDescriptorFactory} — the native descriptors advertised to a role.</li>
 *   <li>{@link LegacyUsageExampleRenderer} — legacy-protocol call examples.</li>
 *   <li>{@link FileTransferRequirements} — configuration the file-transfer tools still need.</li>
 *   <li>{@link ToolSchemas} — the schema-building DSL the declarations use.</li>
 * </ul>
 *
 * <p>All tool-name arguments are normalized (trimmed, lower-cased) here before they are handed
 * on.</p>
 */
@Component
public class ToolCatalog {

    private final ValidationToolDefinitions validationTools;
    private final ToolClassifier classifier;
    private final NativeToolDescriptorFactory descriptorFactory;
    private final FileTransferRequirements fileTransferRequirements;

    public ToolCatalog(AgentConfigProperties agentConfig) {
        this.validationTools = new ValidationToolDefinitions(agentConfig);
        this.classifier = new ToolClassifier(validationTools);
        this.descriptorFactory = new NativeToolDescriptorFactory(validationTools);
        this.fileTransferRequirements = new FileTransferRequirements(agentConfig);
    }

    // ---------------------------------------------------------------- names

    public List<String> contextToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.CONTEXT);
    }

    public List<String> fileToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.FILE);
    }

    public List<String> writerRepositoryToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.REPOSITORY);
    }

    public List<String> validationToolNames() {
        return validationTools.names();
    }

    /**
     * Filtered variants returning only those names that intersect with
     * {@code allowedBuiltinTools}. A {@code null} {@code allowed} set means
     * "no whitelist configured — return everything" (used by tests and the
     * pre-bot-tool-configuration code paths). An empty non-null set returns
     * an empty list (bot operator explicitly disabled every built-in).
     */
    public List<String> contextToolNames(Set<String> allowed) {
        return filterNames(contextToolNames(), allowed);
    }

    public List<String> fileToolNames(Set<String> allowed) {
        return filterNames(fileToolNames(), allowed);
    }

    public List<String> writerRepositoryToolNames(Set<String> allowed) {
        return filterNames(writerRepositoryToolNames(), allowed);
    }

    public List<String> validationToolNames(Set<String> allowed) {
        return filterNames(validationToolNames(), allowed);
    }

    /** Names of all PR-workflow tools (E2E role). Unfiltered. */
    public List<String> prWorkflowToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.PR_WORKFLOW);
    }

    /** Names of PR-workflow tools the bot is allowed to invoke. See {@link #contextToolNames(Set)} for whitelist semantics. */
    public List<String> prWorkflowToolNames(Set<String> allowed) {
        return filterNames(prWorkflowToolNames(), allowed);
    }

    /** Names of the agent-control tools. Unfiltered. */
    public List<String> agentControlToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.AGENT_CONTROL);
    }

    /**
     * Names of the agentic-review submission protocol. Always advertised to an agentic
     * review, never filtered by the operator's tool selection and never part of the bot
     * tool configuration.
     */
    public List<String> reviewOutputToolNames() {
        return BuiltinToolDefinitions.namesOf(ToolKind.REVIEW_OUTPUT);
    }

    /** Intersects the bot configuration with explicit REVIEW-role entries; null denies all built-ins. */
    public Set<String> reviewToolNames(Set<String> allowed) {
        return BuiltinToolDefinitions.reviewToolNames(allowed);
    }

    /**
     * Names of the built-in tools a role may call, in the catalogue's display order: the static
     * tools declared for the role — PR-workflow tools included, classification-only aliases
     * excluded, since they are never advertised — then, for {@link ToolRole#CODING} only, the
     * configured validation tools, matching {@link #nativeDescriptors}. Unfiltered; see
     * {@link #contextToolNames(Set)} for the whitelist semantics.
     */
    public List<String> builtinToolNames(ToolRole role) {
        List<String> out = new ArrayList<>(BuiltinToolDefinitions.advertisedNames(role));
        if (role == ToolRole.CODING) {
            out.addAll(validationToolNames());
        }
        return List.copyOf(out);
    }

    // ---------------------------------------------------------- per-tool lookups

    /**
     * The usage hint for a tool, or empty when it needs no strategy line. Read from the tool's own
     * definition ({@link ToolDefinition#usageHint()}), so a hint is added, changed or dropped
     * together with the tool it describes. Validation tools, being configuration rather than
     * declarations, fall back to {@link ValidationToolDefinitions#usageHint(String)}.
     */
    public Optional<String> usageHint(String tool) {
        String name = normalize(tool);
        return BuiltinToolDefinitions.find(name).map(ToolDefinition::usageHint)
                .or(() -> validationTools.usageHint(name));
    }

    /**
     * The native JSON schema of a built-in tool, whose property order is the order its executor
     * reads positional arguments in. Empty for a tool the catalog does not declare — validation
     * and MCP tools come from configuration, and the classification-only aliases have no schema.
     */
    public Optional<JsonNode> schemaOf(String tool) {
        return BuiltinToolDefinitions.find(normalize(tool)).map(ToolDefinition::schema);
    }

    /** Mostly for tests / diagnostics. */
    public Optional<String> describeFor(ToolRole role, String toolName) {
        String name = normalize(toolName);
        Optional<String> declared = BuiltinToolDefinitions.find(name)
                .filter(definition -> definition.roles().contains(role))
                .map(ToolDefinition::description);
        if (declared.isPresent()) {
            return declared;
        }
        if (role == ToolRole.CODING && validationTools.contains(name)) {
            return validationTools.knownDescription(name);
        }
        return Optional.empty();
    }

    /** The still-empty property a file-transfer tool needs before it can do anything. */
    public Optional<String> missingConfiguration(String tool) {
        return fileTransferRequirements.missingConfiguration(normalize(tool));
    }

    /**
     * Returns a legacy-protocol JSON example for the named tool, derived from its schema; see
     * {@link LegacyUsageExampleRenderer#render(String, JsonNode)}. Unknown tools fall back to a
     * single vararg placeholder.
     */
    public String legacyUsageExample(String toolName) {
        String name = normalize(toolName);
        JsonNode schema = BuiltinToolDefinitions.find(name).map(ToolDefinition::schema).orElse(null);
        return LegacyUsageExampleRenderer.render(name, schema);
    }

    // ---------------------------------------------------------------- classification

    /** Classifies the tool by its <em>declared</em> kind. MCP detection is name-prefix based. */
    public ToolKind kindOf(String tool) {
        return classifier.kindOf(normalize(tool));
    }

    public boolean isContext(String tool)    { return kindOf(tool) == ToolKind.CONTEXT; }
    public boolean isFile(String tool)       { return kindOf(tool) == ToolKind.FILE; }
    public boolean isValidation(String tool) { return kindOf(tool) == ToolKind.VALIDATION; }
    public boolean isMcp(String tool)        { return kindOf(tool) == ToolKind.MCP; }

    /** Every {@link ToolKind#FILE} tool except {@code upload-file}, which only reads. */
    public boolean mutatesWorkspace(String tool) {
        return classifier.mutatesWorkspace(normalize(tool));
    }

    /**
     * Whether the tool's output should be hidden from public issue/PR comments.
     * See {@link ToolClassifier#isSilent(String)}.
     */
    public boolean isSilent(String tool) {
        return classifier.isSilent(normalize(tool));
    }

    /** Maps a tool to one of the visual buckets used by {@link IssueNotificationService}. */
    public ToolDisplayBucket bucketOf(String tool) {
        return classifier.bucketOf(normalize(tool));
    }

    // ---------------------------------------------------------- native descriptors

    /**
     * The JSON-schema surface advertised via the AI provider's native
     * function-calling API for the given role. Built-in tools are filtered through
     * {@code allowedBuiltinTools} (a {@code null} set disables filtering for other
     * roles — test paths only; REVIEW always requires an explicit non-null allowlist).
     * Validation tools are added for coding only; MCP tools come from
     * {@code mcpCatalog} and are passed through unchanged — MCP filtering happens via
     * {@code McpToolSelectionService}.
     */
    public List<ToolDescriptor> nativeDescriptors(ToolRole role, McpToolCatalog mcpCatalog,
                                                  Set<String> allowedBuiltinTools) {
        return descriptorFactory.descriptors(role, mcpCatalog, allowedBuiltinTools);
    }

    /**
     * The read-only lookup descriptors of an agentic review and its follow-ups. Composed with the
     * operator-selected read-only surface by the review strategy; never MCP.
     */
    public List<ToolDescriptor> reviewContextDescriptors() {
        return nativeDescriptors(ToolRole.REVIEW_CONTEXT, null, null);
    }

    /**
     * The submission-protocol descriptors of one agentic review. Composed with the
     * operator-selected read-only surface by the review strategy; MCP is deliberately not
     * part of it, because a submission tool is never an MCP tool.
     */
    public List<ToolDescriptor> reviewOutputDescriptors() {
        return nativeDescriptors(ToolRole.REVIEW_OUTPUT, null, null);
    }

    // ---------------------------------------------------------------- helpers

    private static List<String> filterNames(List<String> names, Set<String> allowed) {
        if (allowed == null) {
            return names;
        }
        return names.stream().filter(allowed::contains).toList();
    }

    private static String normalize(String tool) {
        return tool != null ? tool.strip().toLowerCase() : "";
    }
}
