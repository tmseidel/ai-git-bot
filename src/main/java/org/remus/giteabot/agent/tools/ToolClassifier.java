package org.remus.giteabot.agent.tools;

import org.remus.giteabot.agent.issueimpl.IssueNotificationService;
import org.remus.giteabot.agent.shared.McpTools;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolKind;

/**
 * Classifies a tool name: its {@link ToolKind}, whether its output stays out of public comments,
 * and which display bucket it is grouped under. Names are expected to be normalized already.
 */
final class ToolClassifier {

    private final ValidationToolDefinitions validationTools;

    ToolClassifier(ValidationToolDefinitions validationTools) {
        this.validationTools = validationTools;
    }

    /** Classifies the tool by its <em>declared</em> kind. MCP detection is name-prefix based. */
    ToolKind kindOf(String name) {
        if (name.isEmpty()) {
            return ToolKind.UNKNOWN;
        }
        if (McpTools.looksLikeMcpTool(name)) {
            return ToolKind.MCP;
        }
        var definition = BuiltinToolDefinitions.find(name);
        if (definition.isPresent()) {
            return definition.get().kind();
        }
        if (validationTools.contains(name)) {
            return ToolKind.VALIDATION;
        }
        return ToolKind.UNKNOWN;
    }

    /** Every {@link ToolKind#FILE} tool except {@code upload-file}, which only reads. */
    boolean mutatesWorkspace(String name) {
        return kindOf(name) == ToolKind.FILE && !"upload-file".equals(name);
    }

    /**
     * Whether the tool's output should be hidden from public issue/PR comments.
     * Validation tools' output is shown (build/test logs); the
     * PR-workflow test runner ({@code pr-test-run}) is also shown so operators
     * see the framework's output; everything else is silent.
     */
    boolean isSilent(String name) {
        ToolKind kind = kindOf(name);
        if (kind == ToolKind.PR_WORKFLOW) {
            return !"pr-test-run".equals(name);
        }
        return kind != ToolKind.VALIDATION && kind != ToolKind.UNKNOWN;
    }

    /** Maps a tool to one of the visual buckets used by {@link IssueNotificationService}. */
    ToolDisplayBucket bucketOf(String name) {
        ToolKind kind = kindOf(name);
        if (kind == ToolKind.PR_WORKFLOW) {
            return switch (name) {
                case "pr-test-write" -> ToolDisplayBucket.MUTATION;
                case "pr-test-run"   -> ToolDisplayBucket.VALIDATION;
                default              -> ToolDisplayBucket.CONTEXT;
            };
        }
        return switch (kind) {
            // AGENT_CONTROL and REVIEW_OUTPUT are silent, so their bucket only keeps this switch exhaustive.
            case CONTEXT, REPOSITORY, MCP, AGENT_CONTROL, REVIEW_OUTPUT,
                    REVIEW_CONTEXT -> ToolDisplayBucket.CONTEXT;
            case FILE -> ToolDisplayBucket.MUTATION;
            case VALIDATION, UNKNOWN -> ToolDisplayBucket.VALIDATION;
            default -> throw new IllegalStateException("Unexpected value: " + kind);
        };
    }
}
