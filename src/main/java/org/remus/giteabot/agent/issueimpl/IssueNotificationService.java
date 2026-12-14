package org.remus.giteabot.agent.issueimpl;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.util.UrlRedaction;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Posts progress, thinking, and tool-result comments on issues
 * to keep users informed about the agent's activity.
 *
 * <p>The fixed texts follow the bot's response language (#689); the agent name
 * ({@value #AGENT_NAME}) stays English.</p>
 */
@Slf4j
public class IssueNotificationService {

    /** Maximum number of characters shown per tool argument in comments. */
    private static final int MAX_ARG_DISPLAY_CHARS = 40;

    /** The coding agent's display name in its comments; not translated. */
    static final String AGENT_NAME = "AI Agent";

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    private final AiResponseParser responseParser;
    private final ToolCatalog catalog;
    /** The bot's response language (#689); {@code null} posts English. */
    private final String language;

    public IssueNotificationService(RepositoryPlatform repositoryPlatform, AiResponseParser responseParser,
                                    ToolCatalog catalog) {
        this(repositoryPlatform, responseParser, catalog, null);
    }

    public IssueNotificationService(RepositoryPlatform repositoryPlatform, AiResponseParser responseParser,
                                    ToolCatalog catalog, String language) {
        this.repositoryPlatform = repositoryPlatform;
        this.repositoryClient = repositoryPlatform.getClient();
        this.responseParser = responseParser;
        this.catalog = catalog;
        this.language = language;
    }

    /**
     * Posts the AI's thinking/reasoning as a comment on the issue, excluding JSON content.
     * This provides transparency about what the AI is doing.
     */
    public void postAiThinkingComment(String owner, String repo, Long issueNumber, String aiResponse) {
        String thinking = responseParser.extractNonJsonResponse(aiResponse);

        // Extract summary from the response if available
        ImplementationPlan plan = responseParser.parseAiResponse(aiResponse);
        String summary = (plan != null && plan.getSummary() != null) ? plan.getSummary() : null;

        // If no thinking text and no plan data, nothing to post
        if ((thinking == null || thinking.isBlank()) && plan == null) {
            return;
        }

        String heading = responseHeading();
        StringBuilder comment = new StringBuilder();
        comment.append(heading).append("\n\n");

        // Add thinking text if present
        if (thinking != null && !thinking.isBlank()) {
            comment.append(thinking);
            comment.append("\n\n");
        }

        // Add summary if present
        if (summary != null && !summary.isBlank()) {
            comment.append("📝 **").append(text("notice.codingAgent.summary")).append("**: ")
                    .append(summary).append("\n\n");
        }

        // Add file request info if present
        if (plan != null && plan.hasFileRequests()) {
            comment.append("📁 **").append(text("notice.codingAgent.requestingFiles")).append("**: ");
            comment.append(String.join(", ", plan.getRequestFiles().stream()
                    .map(f -> "`" + f + "`")
                    .toList()));
            comment.append("\n\n");
        }

        if (plan != null && plan.hasContextToolRequests()) {
            comment.append("🔎 **").append(text("notice.codingAgent.requestingTools")).append("**:\n");
            for (ImplementationPlan.ToolRequest toolReq : plan.getRequestTools()) {
                appendToolRequestLine(comment, toolReq);
            }
            comment.append("\n");
        }


        // Only show non-silent (validation) tools in the "Will run" section.
        // File tools (write-file, patch-file, mkdir, delete-file) and context tools
        // are silent and must NOT appear here – their args may contain large file content.
        if (plan != null && plan.hasToolRequest()) {
            List<ImplementationPlan.ToolRequest> validationTools = plan.getEffectiveToolRequests()
                    .stream()
                    .filter(r -> !catalog.isSilent(r.getTool()))
                    .toList();
            if (!validationTools.isEmpty()) {
                comment.append("🔧 **").append(text("notice.codingAgent.willRun")).append("** (")
                        .append(validationTools.size()).append("):\n");
                for (ImplementationPlan.ToolRequest toolReq : validationTools) {
                    appendToolRequestLine(comment, toolReq);
                }
                comment.append("\n");
            }
        }

        // Only post if we have content
        String commentText = comment.toString().strip();
        if (commentText.equals(heading)) {
            return; // Nothing meaningful to post
        }

        try {
            repositoryClient.postIssueComment(owner, repo, issueNumber, commentText);
        } catch (Exception e) {
            log.warn("Failed to post AI thinking comment on issue #{}: {}", issueNumber, e.getMessage());
        }
    }

    /**
     * Posts a "thinking" comment for a native-mode turn that may contain only
     * tool_calls and no assistant text.  Always emits a comment (provided at
     * least one tool was requested or the model produced reasoning text), so
     * the user sees what the agent is about to do — even when the provider
     * returns an empty assistant message together with native tool_calls.
     *
     * <p>Tool arguments are truncated by {@link #appendToolRequestLine} to
     * {@value #MAX_ARG_DISPLAY_CHARS} characters so write-file/patch-file
     * payloads (which may contain large or sensitive code blobs) are not
     * dumped verbatim into the issue feed.</p>
     */
    public void postNativeToolPlanComment(String owner, String repo, Long issueNumber,
                                          String assistantText,
                                          List<ImplementationPlan.ToolRequest> requests) {
        boolean hasText = assistantText != null && !assistantText.isBlank();
        boolean hasRequests = requests != null && !requests.isEmpty();
        if (!hasText && !hasRequests) {
            return;
        }

        StringBuilder comment = new StringBuilder();
        comment.append(responseHeading()).append("\n\n");

        if (hasText) {
            comment.append(assistantText).append("\n\n");
        }

        if (hasRequests) {
            // Group tools into visual buckets via ToolCatalog instead of stacking
            // isFile/isSilent/looksLikeMcp boolean checks. MCP and read-only tools
            // belong in "Context lookups", file tools in "File changes", everything
            // else (validation tools + unknown names) in "Will run".
            Map<ToolDisplayBucket, List<ImplementationPlan.ToolRequest>> bucketed =
                    new EnumMap<>(ToolDisplayBucket.class);
            for (ToolDisplayBucket bucket : ToolDisplayBucket.values()) {
                bucketed.put(bucket, new ArrayList<>());
            }
            for (ImplementationPlan.ToolRequest req : requests) {
                bucketed.get(catalog.bucketOf(req.getTool())).add(req);
            }

            appendBucket(comment, "🔎 **" + text("notice.codingAgent.contextLookups") + "**",
                    bucketed.get(ToolDisplayBucket.CONTEXT));
            appendBucket(comment, "✏️ **" + text("notice.codingAgent.fileChanges") + "**",
                    bucketed.get(ToolDisplayBucket.MUTATION));
            appendBucket(comment, "🔧 **" + text("notice.codingAgent.willRun") + "**",
                    bucketed.get(ToolDisplayBucket.VALIDATION));
        }

        try {
            repositoryClient.postIssueComment(owner, repo, issueNumber, comment.toString().strip());
        } catch (Exception e) {
            log.warn("Failed to post AI thinking comment on issue #{}: {}", issueNumber, e.getMessage());
        }
    }

    /**
     * Posts the result of a single tool execution as a comment on the issue.
     * Should only be called for non-context (validation) tools.
     */
    public void postToolResultComment(String owner, String repo, Long issueNumber,
                                       ImplementationPlan.ToolRequest toolRequest,
                                       ToolResult result) {
        try {
            StringBuilder comment = new StringBuilder();
            String id = toolRequest.getId() != null && !toolRequest.getId().isBlank()
                    ? " `[" + toolRequest.getId() + "]`" : "";
            comment.append("🔧 **").append(text("notice.codingAgent.toolExecution")).append("**")
                    .append(id).append(": `").append(toolRequest.getTool());
            if (toolRequest.getArgs() != null && !toolRequest.getArgs().isEmpty()) {
                comment.append(" ").append(UrlRedaction.redactAll(String.join(" ", toolRequest.getArgs())));
            }
            comment.append("`\n\n");

            if (result.success()) {
                comment.append("✅ **").append(text("notice.codingAgent.toolSucceeded")).append("**\n");
            } else {
                comment.append("❌ **").append(text("notice.codingAgent.toolFailed")).append("** (")
                        .append(text("notice.codingAgent.exitCode", String.valueOf(result.exitCode())))
                        .append(")\n");
                if (!result.output().isEmpty()) {
                    String output = result.output();
                    if (output.length() > 2000) {
                        output = output.substring(0, 2000) + "\n... ("
                                + text("notice.codingAgent.truncated") + ")";
                    }
                    comment.append("\n```\n").append(output).append("```\n");
                }
            }

            repositoryClient.postIssueComment(owner, repo, issueNumber, comment.toString());
        } catch (Exception e) {
            log.warn("Failed to post tool result comment: {}", e.getMessage());
        }
    }

    /**
     * Builds and posts a success comment after initial implementation with PR link.
     */
    public void postSuccessComment(String owner, String repo, Long issueNumber,
                                    ImplementationPlan plan, Long prNumber) {
        String prRef = repositoryPlatform.formatPullRequestReference(prNumber);
        String successComment = agentPrefix()
                + text("notice.codingAgent.implementationComplete", prRef) + "\n\n"
                + summaryLine(plan) + "\n\n"
                + text("notice.codingAgent.reviewChanges");

        repositoryClient.postIssueComment(owner, repo, issueNumber, successComment);
    }

    /**
     * Builds and posts the terminal comment of an answer-only run: the run ended by
     * answering instead of changing code, so the model's reply is published instead
     * of a pull request.
     *
     * <p>The wording reports what the agent did, not what the issue needs. A weak
     * model can talk itself out of the work after the nudge and still get its
     * answer published, so a comment claiming "no code changes are needed" would
     * be the bot asserting something it cannot verify; the human stays the judge of
     * whether the answer suffices. Operators watch that case through the session
     * status and the {@code giteabot.agent_sessions} metric rather than the text.</p>
     *
     * <p>Like the other terminal comments this does not swallow API errors — a
     * silent failure here would leave a run whose only output is the comment
     * looking successful-but-empty.</p>
     *
     * @param answerText the model's final answer, posted verbatim
     */
    public void postAnswerComment(String owner, String repo, Long issueNumber, String answerText) {
        String answer = answerText == null || answerText.isBlank()
                ? text("notice.codingAgent.noAnswerText")
                : answerText.strip();
        String comment = agentPrefix() + text("notice.codingAgent.answerIntro") + "\n\n"
                + answer + "\n\n"
                + "---\n"
                + "*" + text("notice.codingAgent.answerNoPr") + "*";
        repositoryClient.postIssueComment(owner, repo, issueNumber, comment);
    }

    /**
     * Builds and posts a follow-up success comment after additional changes.
     */
    public void postFollowUpSuccessComment(String owner, String repo, Long issueNumber,
                                            ImplementationPlan plan, Long prNumber) {
        String prRef = repositoryPlatform.formatPullRequestReference(prNumber);
        String updateComment = agentPrefix()
                + text("notice.codingAgent.followUpPushed", prRef) + "\n\n"
                + summaryLine(plan);

        repositoryClient.postIssueComment(owner, repo, issueNumber, updateComment);
    }

    // ---- Helpers ----

    /** {@code 🤖 **AI Agent**: }, the start of the agent's status comments. */
    private static String agentPrefix() {
        return "🤖 **" + AGENT_NAME + "**: ";
    }

    /** {@code 🤖 **AI Agent Response**:}, the heading of the progress comments. */
    private String responseHeading() {
        return "🤖 **" + text("notice.codingAgent.responseHeading", AGENT_NAME) + "**:";
    }

    /** {@code **Summary**: <plan summary>}, with a placeholder when the plan has none. */
    private String summaryLine(ImplementationPlan plan) {
        String summary = (plan != null && plan.getSummary() != null)
                ? plan.getSummary() : text("notice.codingAgent.noSummary");
        return "**" + text("notice.codingAgent.summary") + "**: " + summary;
    }

    private String text(String key, Object... args) {
        return BotLanguages.text(language, key, args);
    }

    private void appendBucket(StringBuilder comment, String header,
                              List<ImplementationPlan.ToolRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return;
        }
        comment.append(header).append(" (").append(requests.size()).append("):\n");
        for (ImplementationPlan.ToolRequest req : requests) {
            appendToolRequestLine(comment, req);
        }
        comment.append("\n");
    }

    private void appendToolRequestLine(StringBuilder comment, ImplementationPlan.ToolRequest toolReq) {
        String id = (toolReq.getId() != null && !toolReq.getId().isBlank())
                ? "[" + toolReq.getId() + "] " : "";
        comment.append("- ").append(id).append("`").append(toolReq.getTool());
        if (toolReq.getArgs() != null && !toolReq.getArgs().isEmpty()) {
            comment.append(" ");
            // Truncate individual args to avoid dumping large content in comments
            // Pre-signed URLs carry credentials in the query string.
            comment.append(toolReq.getArgs().stream()
                    .map(UrlRedaction::redactAll)
                    .map(a -> a.length() > MAX_ARG_DISPLAY_CHARS
                            ? a.substring(0, MAX_ARG_DISPLAY_CHARS) + "…" : a)
                    .reduce((a, b) -> a + " " + b)
                    .orElse(""));
        }
        comment.append("`\n");
    }
}
