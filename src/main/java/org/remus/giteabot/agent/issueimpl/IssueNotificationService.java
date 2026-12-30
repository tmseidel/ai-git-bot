package org.remus.giteabot.agent.issueimpl;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolDisplayBucket;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.UrlRedaction;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the coding agent's comments: the work items of its status comment
 * ({@link AgentStatusComment}) and the comments that end a run.
 *
 * <p>The fixed texts follow the bot's response language (#689); the agent name
 * ({@value #AGENT_NAME}) stays English.</p>
 */
@Slf4j
public class IssueNotificationService {

    /** Maximum number of characters shown per tool argument in comments. */
    private static final int MAX_ARG_DISPLAY_CHARS = 40;

    /** Maximum number of characters of the model's text shown per work item. */
    private static final int MAX_REASONING_CHARS = 600;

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
     * The work item of a legacy-mode round for the run's status comment: the model's reasoning
     * (without the JSON envelope), the plan summary, and the files, repository tools and
     * validation tools it requests. {@code null} when the round neither changes files nor runs
     * validation: like in native mode, rounds that only read the repository are not listed.
     */
    public String describeAiThinking(String aiResponse) {
        ImplementationPlan plan = responseParser.parseAiResponse(aiResponse);
        boolean hasWork = plan != null && plan.getEffectiveToolRequests().stream()
                .anyMatch(r -> catalog.mutatesWorkspace(r.getTool()) || catalog.isValidation(r.getTool()));
        if (!hasWork) {
            return null;
        }
        String thinking = responseParser.extractNonJsonResponse(aiResponse);
        String summary = (plan != null && plan.getSummary() != null) ? plan.getSummary() : null;

        StringBuilder item = new StringBuilder();
        if (thinking != null && !thinking.isBlank()) {
            item.append(reasoning(thinking)).append("\n\n");
        }
        if (summary != null && !summary.isBlank()) {
            item.append("📝 **").append(text("notice.codingAgent.summary")).append("**: ")
                    .append(reasoning(summary)).append("\n\n");
        }
        if (plan != null && plan.hasFileRequests()) {
            item.append("📁 **").append(text("notice.codingAgent.requestingFiles")).append("**: ");
            item.append(String.join(", ", plan.getRequestFiles().stream()
                    .map(f -> "`" + f + "`")
                    .toList()));
            item.append("\n\n");
        }
        if (plan != null && plan.hasContextToolRequests()) {
            item.append("🔎 **").append(text("notice.codingAgent.requestingTools")).append("**:\n");
            for (ImplementationPlan.ToolRequest toolReq : plan.getRequestTools()) {
                appendToolRequestLine(item, toolReq);
            }
            item.append("\n");
        }
        // Only validation tools are listed under "Will run": file tools carry file content in
        // their arguments, and context tools are not work.
        if (plan != null && plan.hasToolRequest()) {
            List<ImplementationPlan.ToolRequest> validationTools = plan.getEffectiveToolRequests()
                    .stream()
                    .filter(r -> !catalog.isSilent(r.getTool()))
                    .toList();
            if (!validationTools.isEmpty()) {
                item.append("🔧 **").append(text("notice.codingAgent.willRun")).append("** (")
                        .append(validationTools.size()).append("):\n");
                for (ImplementationPlan.ToolRequest toolReq : validationTools) {
                    appendToolRequestLine(item, toolReq);
                }
            }
        }
        String described = item.toString().strip();
        return described.isEmpty() ? null : described;
    }

    /**
     * The work item of a native-mode round for the run's status comment: the model's text and the
     * requested tool calls grouped into context lookups, file changes and tools to run. Rounds of
     * native providers often carry only tool calls, so the calls alone make a work item.
     * Arguments are cut to {@value #MAX_ARG_DISPLAY_CHARS} characters so file payloads stay out
     * of the comment. {@code null} when the turn has neither text nor calls.
     */
    public String describeNativeToolPlan(String assistantText, List<ImplementationPlan.ToolRequest> requests) {
        boolean hasText = assistantText != null && !assistantText.isBlank();
        boolean hasRequests = requests != null && !requests.isEmpty();
        if (!hasText && !hasRequests) {
            return null;
        }
        StringBuilder item = new StringBuilder();
        if (hasText) {
            item.append(reasoning(assistantText)).append("\n\n");
        }
        if (hasRequests) {
            Map<ToolDisplayBucket, List<ImplementationPlan.ToolRequest>> bucketed =
                    new EnumMap<>(ToolDisplayBucket.class);
            for (ToolDisplayBucket bucket : ToolDisplayBucket.values()) {
                bucketed.put(bucket, new ArrayList<>());
            }
            for (ImplementationPlan.ToolRequest req : requests) {
                bucketed.get(catalog.bucketOf(req.getTool())).add(req);
            }
            appendBucket(item, "🔎 **" + text("notice.codingAgent.contextLookups") + "**",
                    bucketed.get(ToolDisplayBucket.CONTEXT));
            appendBucket(item, "✏️ **" + text("notice.codingAgent.fileChanges") + "**",
                    bucketed.get(ToolDisplayBucket.MUTATION));
            appendBucket(item, "🔧 **" + text("notice.codingAgent.willRun") + "**",
                    bucketed.get(ToolDisplayBucket.VALIDATION));
        }
        return item.toString().strip();
    }

    /**
     * Builds and posts a success comment after initial implementation with PR link.
     */
    public void postSuccessComment(String owner, String repo, Long issueNumber,
                                    ImplementationPlan plan, Long prNumber) {
        String prRef = repositoryPlatform.formatPullRequestReference(prNumber);
        String introKey = isUnconfirmed(plan)
                ? "notice.codingAgent.implementationUnconfirmed" : "notice.codingAgent.implementationComplete";
        String successComment = agentPrefix()
                + text(introKey, prRef) + "\n\n"
                + unconfirmedNote(plan)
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
                + unconfirmedNote(plan)
                + summaryLine(plan);

        repositoryClient.postIssueComment(owner, repo, issueNumber, updateComment);
    }

    // ---- Helpers ----

    /** {@code 🤖 **AI Agent**: }, the start of the agent's status comments. */
    private static String agentPrefix() {
        return "🤖 **" + AGENT_NAME + "**: ";
    }

    /**
     * The model's text as shown in a work item: cut at {@value #MAX_REASONING_CHARS} characters,
     * so a long explanation does not push the activity list out of view. A code fence the cut
     * leaves open is closed, otherwise the rest of the status comment would render as code.
     */
    private static String reasoning(String text) {
        String cut = TextSupport.abbreviate(text.strip(), MAX_REASONING_CHARS);
        String open = null;
        for (String line : cut.lines().toList()) {
            String fence = fenceMarker(line.stripLeading());
            if (fence == null) {
                continue;
            }
            if (open == null) {
                open = fence;
            } else if (fence.charAt(0) == open.charAt(0) && fence.length() >= open.length()
                    && line.stripLeading().substring(fence.length()).isBlank()) {
                open = null;
            }
        }
        return open == null ? cut : cut + "\n" + open;
    }

    /** The run of at least three backticks or tildes {@code line} starts with, or {@code null}. */
    private static String fenceMarker(String line) {
        if (line.isEmpty() || (line.charAt(0) != '`' && line.charAt(0) != '~')) {
            return null;
        }
        int end = 0;
        while (end < line.length() && line.charAt(end) == line.charAt(0)) {
            end++;
        }
        return end >= 3 ? line.substring(0, end) : null;
    }

    private static boolean isUnconfirmed(ImplementationPlan plan) {
        return plan != null && plan.isCompletionUnconfirmed();
    }

    /** Warns that steps may be missing; empty for a run the agent itself ended. */
    private String unconfirmedNote(ImplementationPlan plan) {
        return isUnconfirmed(plan) ? "⚠️ " + text("notice.codingAgent.unconfirmedNote") + "\n\n" : "";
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
