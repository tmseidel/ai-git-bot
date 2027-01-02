package org.remus.giteabot.agent.issueimpl;

import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.util.TextSupport;

import java.util.List;
import java.util.Objects;

/**
 * Builds prompts, feedback messages, and other text content sent to the AI
 * or posted on issues/PRs during the agent workflow.
 */
public class AgentPromptBuilder {

    private static final String COMMENT_TRUNCATED_MARKER = "\n...(comment truncated)";
    /** Many models otherwise validate in a reply of its own, which doubles the rounds of a task. */
    private static final String VALIDATE_IN_SAME_REPLY = """
            Every message that changes files contains several tool calls:

            1. all file changes of the step (`write-file`, `patch-file`, `delete-file`)
            2. the validation call (e.g. `mvn compile`)

            Send them together, as parallel tool calls. The bot executes them in the listed order, so the validation \
            already sees the changes.""";

    private final int maxTreeFilesForContext;
    private final int maxIssueCommentsForContext;
    private final int maxIssueCommentsChars;
    private final int maxSingleIssueCommentChars;

    public AgentPromptBuilder() {
        this(new AgentConfigProperties.ContextConfig());
    }

    public AgentPromptBuilder(AgentConfigProperties.ContextConfig contextConfig) {
        AgentConfigProperties.ContextConfig config = contextConfig != null
                ? contextConfig
                : new AgentConfigProperties.ContextConfig();
        this.maxTreeFilesForContext = positiveOrDefault(config.getMaxTreeFiles(), 500);
        this.maxIssueCommentsForContext = positiveOrDefault(config.getMaxIssueComments(), 50);
        this.maxIssueCommentsChars = positiveOrDefault(config.getMaxIssueCommentsChars(), 20_000);
        this.maxSingleIssueCommentChars = positiveOrDefault(config.getMaxSingleIssueCommentChars(), 4_000);
    }

    /**
     * Builds a prompt asking the AI which files it needs to see for the task.
     */
    public String buildFileRequestPrompt(String issueTitle, String issueBody, String treeContext) {
        return buildFileRequestPrompt(issueTitle, issueBody, "", treeContext);
    }

    /**
     * Builds a prompt asking the AI which files it needs to see for the task, including issue discussion context.
     */
    public String buildFileRequestPrompt(String issueTitle, String issueBody,
                                         String issueCommentsContext, String treeContext) {
        return String.format("""
                ## Issue
                **Title**: %s
                **Description**: %s
                
                ## Issue Comments
                %s
                
                ## Repository Files
                %s
                
                Which repository context do you need before coding? Output JSON:
                ```json
                {
                  "summary": "Need more context",
                  "requestFiles": ["path/file1", "path/file2"],
                  "requestTools": [{"id": "a6f3c1d2-7e84-4b0a-9f12-e5d8c3a10001", "tool": "branch-switcher", "args": ["develop"]}]
                }
                ```
                You may request max 20 files and up to 5 repository tools.
                If you need another base branch, request `branch-switcher` first and wait for its result before
                requesting additional files/tools.
                Available repository tools:
                - `branch-switcher`: switch workspace/context branch (`["branch-name"]`)
                - `rg` / `ripgrep` / `grep`: search text usages (`["pattern"]` or `["pattern", "path"]`)
                - `find`: find files by glob (`["*.yml"]` or `["*.java", "src"]`)
                - `cat`: read a file with line numbers (`["path/file", "startLine", "endLine"]`)
                - `git-log`: inspect change history (`["path/file", "10"]`)
                - `git-blame`: inspect line history (`["path/file", "startLine", "endLine"]`)
                - `tree`: inspect directories (`["src", "3"]`)
                """, issueTitle, issueBody != null ? issueBody : "(none)",
                normalizeIssueCommentsContext(issueCommentsContext), treeContext);
    }

    /**
     * Builds the implementation prompt with the file context provided.
     */
    public String buildImplementationPromptWithContext(String issueTitle, String issueBody,
                                                       String treeContext, String fileContext) {
        return buildImplementationPromptWithContext(issueTitle, issueBody, "", treeContext, fileContext);
    }

    /**
     * Builds the implementation prompt with issue discussion and file context provided.
     */
    public String buildImplementationPromptWithContext(String issueTitle, String issueBody,
                                                       String issueCommentsContext,
                                                       String treeContext, String fileContext) {
        return String.format("""
                ## Issue
                **Title**: %s
                **Description**: %s
                
                ## Issue Comments
                %s
                
                ## Repository
                %s
                
                ## File Contents
                %s
                
                If you still need more repository context, you may request additional `requestFiles` or `requestTools`.
                Otherwise implement the issue. %s
                """, issueTitle, issueBody != null ? issueBody : "(none)",
                normalizeIssueCommentsContext(issueCommentsContext), treeContext, fileContext,
                VALIDATE_IN_SAME_REPLY);
    }

    /**
     * Builds the continuation prompt for follow-up comments with the issue itself in front.
     * <p>
     * The specification is not part of the persisted session history, so after a compaction a
     * follow-up would otherwise carry the whole discussion and no task at all. The issue block is
     * emitted first and bounded by the per-comment budget, while the discussion keeps its own
     * budget below it — a prompt that has to be cut loses comments, never the task.
     */
    public String buildContinuationPrompt(String issueTitle, String issueBody,
                                          String userComment, String issueCommentsContext) {
        StringBuilder prompt = new StringBuilder();
        if (hasText(issueTitle) || hasText(issueBody)) {
            prompt.append("## Issue\n")
                    .append("**Title**: ").append(hasText(issueTitle) ? issueTitle : "(none)").append('\n')
                    .append("**Description**: ")
                    .append(hasText(issueBody)
                            ? TextSupport.truncate(issueBody, maxSingleIssueCommentChars, COMMENT_TRUNCATED_MARKER)
                            : "(none)")
                    .append("\n\n");
        }
        prompt.append("## New User Comment\n")
                .append(userComment != null ? userComment : "")
                .append("\n\n## Current Issue Comments\n")
                .append(normalizeIssueCommentsContext(issueCommentsContext))
                .append("\n\n## Next Step\nIf the new user comment needs repository changes, implement them. ")
                .append(VALIDATE_IN_SAME_REPLY)
                .append('\n');
        return prompt.toString();
    }

    /**
     * Builds a truncated issue-comment context block.
     */
    public String buildIssueCommentsContext(List<IssueComment> comments) {
        if (comments.isEmpty()) {
            return "No issue comments were found.";
        }

        StringBuilder sb = new StringBuilder();
        int totalChars = 0;
        int included = 0;
        for (IssueComment comment : comments) {
            if (included >= maxIssueCommentsForContext || totalChars >= maxIssueCommentsChars) {
                break;
            }

            String body = comment.body().strip();
            if (body.isBlank()) {
                continue;
            }

            body = TextSupport.truncate(body, maxSingleIssueCommentChars, COMMENT_TRUNCATED_MARKER);
            String header = "### Comment " + (included + 1)
                    + " by " + Objects.requireNonNullElse(comment.author().name(), "unknown")
                    + (comment.createdAt() != null ? " at " + comment.createdAt() : "") + "\n";
            if (totalChars + header.length() + body.length() > maxIssueCommentsChars) {
                sb.append("\n(Issue comment context truncated due to size limits.)\n");
                break;
            }

            sb.append(header).append(body).append("\n\n");
            totalChars += header.length() + body.length() + 2;
            included++;
        }

        if (included == 0) {
            return "No non-empty issue comments were found.";
        }
        if (comments.size() > included) {
            sb.append("(Additional issue comments omitted after including ").append(included).append(" comments.)\n");
        }
        return sb.toString().strip();
    }

    /**
     * Builds a human-readable representation of the repository file tree.
     */
    public String buildTreeContext(List<RepositoryTreeEntry> tree) {
        if (tree == null || tree.isEmpty()) {
            return "No files found in repository.";
        }
        StringBuilder sb = new StringBuilder("Repository file tree:\n");
        int count = 0;
        for (RepositoryTreeEntry entry : tree) {
            if (count >= maxTreeFilesForContext) {
                sb.append("... (truncated, ").append(tree.size() - count).append(" more files)\n");
                break;
            }
            if (entry.isFile()) {
                sb.append("  ").append(entry.path()).append("\n");
            }
            count++;
        }
        return sb.toString();
    }

    private String normalizeIssueCommentsContext(String issueCommentsContext) {
        return issueCommentsContext != null && !issueCommentsContext.isBlank()
                ? issueCommentsContext
                : "No issue comments were found.";
    }

    private int positiveOrDefault(int value, int defaultValue) {
        return value > 0 ? value : defaultValue;
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    /**
     * Builds the feedback message sent to the AI after a single tool execution.
     * Delegates to {@link #buildMultiToolFeedback(List, List)} for consistency.
     */
    public String buildToolFeedback(ImplementationPlan.ToolRequest toolRequest, ToolResult result) {
        return buildMultiToolFeedback(List.of(toolRequest), List.of(result));
    }

    /**
     * Builds a combined feedback message for multiple tool executions, keyed by each tool's ID.
     *
     * @param toolRequests Ordered list of tool requests
     * @param results      Corresponding results in the same order
     * @return Feedback message for the AI
     */
    public String buildMultiToolFeedback(List<ImplementationPlan.ToolRequest> toolRequests,
                                          List<ToolResult> results) {
        if (toolRequests == null || toolRequests.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("## Tool Execution Results\n\n");

        boolean anyFailed = false;
        for (int i = 0; i < toolRequests.size(); i++) {
            ImplementationPlan.ToolRequest req = toolRequests.get(i);
            ToolResult result = i < results.size() ? results.get(i) : null;

            String id = (req.getId() != null && !req.getId().isBlank()) ? req.getId() : ("tool-" + (i + 1));
            sb.append("### Result for `").append(id).append("`: `").append(req.getTool());
            if (req.getArgs() != null && !req.getArgs().isEmpty()) {
                sb.append(" ").append(String.join(" ", req.getArgs()));
            }
            sb.append("`\n\n");

            if (result == null) {
                sb.append("⚠️ No result available.\n\n");
            } else if (result.success()) {
                sb.append("✅ **Success** (exit code 0)\n\n");
                sb.append(result.formatForAi()).append("\n\n");
            } else {
                sb.append("❌ **Failed** (exit code ").append(result.exitCode()).append(")\n\n");
                sb.append(result.formatForAi()).append("\n\n");
                anyFailed = true;
            }
        }

        if (anyFailed) {
            sb.append("Fix the errors using `write-file` or `patch-file` tools in `runTools`. ");
            sb.append("Include validation tools again to confirm the fix.");
        }

        return sb.toString();
    }

    /**
     * Builds the feedback message when the AI provided no runTools.
     */
    public String buildMissingToolFeedback() {
        return """
                ## Missing Tool Requests
                
                Your response did not include any `runTools`. All file changes and validation \
                must be performed via tool requests.
                
                **Please provide a response with `runTools`** that:
                1. Write/modify files using `write-file` or `patch-file`
                2. Validate the changes using a build/test tool, if you have one
                
                Example:
                ```json
                "runTools": [
                  {"id": "a6f3c1d2-7e84-4b0a-9f12-e5d8c3a10001", "tool": "write-file", "args": ["src/Foo.java", "...content..."]},
                  {"id": "a6f3c1d2-7e84-4b0a-9f12-e5d8c3a10002", "tool": "mvn", "args": ["compile", "-q", "-B"]}
                ]
                ```
                
                Available file tools: `write-file`, `patch-file`, `mkdir`, `delete-file`, `move-file`
                Available build tools (configured by admin): see system prompt.""";
    }

    /**
     * Feedback message used by the native-tooling strategy when the model
     * returned a plain-language turn without any tool call, and the workspace
     * carries no changes yet.
     *
     * <p>{@link #buildMissingToolFeedback()} cannot be reused here: it asks for a
     * JSON {@code runTools} envelope, which contradicts the function-calling
     * protocol the NATIVE loop actually speaks, and it offers the model no way
     * to complete a task that needs no repository change. Naming both exits is
     * what lets a read-only issue finish with a posted answer instead of
     * looping until the round cap (see
     * {@code doc/development-archive/answer-only-completion-architecture.md}).</p>
     */
    public String buildNativeNoToolCallFeedback() {
        return """
                ## No Tool Calls Received

                Your last reply contained no tool calls, so nothing was executed.

                If this issue requires repository changes, call the tools for them now in one message: \
                first the file changes, then the project's build or test tool to validate them, as \
                parallel tool calls of the same reply.

                If this issue requires no repository change (a question, an analysis, or an \
                explicitly read-only request), do not call any tool — reply with your complete \
                final answer as plain text. Write that answer out in full in that reply: do not \
                refer back to an earlier message and do not reply with only a summary of one. It \
                is posted as a comment on the issue and no pull request is opened.

                A reply that neither calls tools nor answers the issue ends the run as a failure.""";
    }

    /**
     * Feedback message used by the native-tooling strategy when the workspace holds
     * changes that no passing validation covers: the build never ran, failed, or ran
     * before the last change. Validation is mandatory: the agent must run the project's
     * own build to prove the change compiles and tests still pass before we open the PR.
     */
    public String buildMissingValidationFeedback() {
        return """
                ## Validation is mandatory
                
                The current state of the workspace has not passed validation: no build / test tool \
                ran since the last file change, or the last run failed. Before we can open the pull \
                request you must run the project's own build through a validation tool call (for example \
                `mvn test -q -B`, `gradle build -q`, `npm test`, `yarn test`, `cargo build`, `go build ./...`, \
                `dotnet test`, etc.), with arguments appropriate for this repository. It must be a build or \
                tests the project already has. Do not write a script for it: that does not count as validation.
                
                Please issue one more round that:
                1. Runs the build / tests (preferring tests over compile-only when the project has them).
                2. If the build fails, reads the actual error, locates the cause and applies the necessary fix \
                   in the same round before re-running validation.
                
                Do not finish with "done" — wait for a green build first.""";
    }

    /**
     * Follow-up to a passing validation in native mode. The green build does not end the run (#779):
     * only the model knows whether the task has further steps, and it ends the run by replying
     * without tool calls.
     */
    public String buildValidationPassedFeedback() {
        return """
                ## Validation passed

                This does not end the run. Compare your changes with the task: if any step is still \
                missing, continue with it now and validate again afterwards.

                If all work is done, reply without tool calls and summarize the changes you made. \
                That reply ends the run and is used as the summary of the change.""";
    }

    /** Asks the model to go on after a reply without tool calls that hit the output token limit. */
    public String buildTruncatedReplyFeedback() {
        return """
                ## Reply cut off

                Your last reply hit the output token limit before it contained a tool call, so nothing \
                was executed. Continue with the remaining work in smaller steps. If all work is done, \
                reply without tool calls and with a short summary of the changes.""";
    }

    /**
     * Builds the pull request body text. The heading and the footer follow {@code language}
     * (#689); the {@code Fixes #n} line stays English because the Git platforms only close the
     * issue on their English keywords. An {@linkplain ImplementationPlan#isCompletionUnconfirmed()
     * unconfirmed} plan only references the issue, so that merging does not close it, and says why.
     */
    public String buildPrBody(Long issueNumber, ImplementationPlan plan, String language) {
        StringBuilder sb = new StringBuilder();
        if (plan.isCompletionUnconfirmed()) {
            sb.append(String.format("Refs #%d%n%n", issueNumber));
            sb.append("> ⚠️ ").append(BotLanguages.text(language, "notice.codingAgent.unconfirmedNote")).append("\n\n");
        } else {
            sb.append(String.format("Fixes #%d%n%n", issueNumber));
        }
        sb.append("## ").append(BotLanguages.text(language, "notice.codingAgent.summary")).append("\n\n");
        if (plan.getSummary() != null && !plan.getSummary().isBlank()) {
            sb.append(plan.getSummary()).append("\n\n");
        }
        sb.append("\n---\n");
        sb.append("*").append(BotLanguages.text(language, "notice.codingAgent.prFooter")).append("*\n");
        return sb.toString();
    }
}
