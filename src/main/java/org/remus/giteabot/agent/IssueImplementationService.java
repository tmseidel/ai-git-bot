package org.remus.giteabot.agent;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.critic.CriticAgent;
import org.remus.giteabot.agent.critic.ReflectionResult;
import org.remus.giteabot.agent.issueimpl.AgentPromptBuilder;
import org.remus.giteabot.agent.issueimpl.AiResponseParser;
import org.remus.giteabot.agent.issueimpl.CodingAgentStrategy;
import org.remus.giteabot.agent.issueimpl.AgentStatusComment;
import org.remus.giteabot.agent.issueimpl.IssueNotificationService;
import org.remus.giteabot.agent.loop.AgentBudget;
import org.remus.giteabot.agent.loop.AgentLoop;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.agent.loop.LoopOutcome;
import org.remus.giteabot.agent.loop.ToolingMode;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.shared.BranchRefs;
import org.remus.giteabot.agent.shared.BranchSwitcher;
import org.remus.giteabot.agent.shared.McpTools;
import org.remus.giteabot.agent.shared.SystemPromptAssembler;
import org.remus.giteabot.agent.shared.ToolFailures;
import org.remus.giteabot.agent.tools.AgentToolRouter;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.ToolExecutionService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.PromptService;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Core issue-implementation (agent) business logic.  Not a Spring-managed
 * singleton — instances are created per-bot by
 * {@link org.remus.giteabot.admin.BotWebhookService} with the bot's own
 * {@link AiClient} and {@link RepositoryApiClient}.
 * <p>
 * All file changes (create, patch, delete) are performed via tool requests
 * inside the cloned workspace.  After successful validation the workspace is
 * committed and pushed with git.
 */
@Slf4j
public class IssueImplementationService {

    private static final String AGENT_PROMPT_NAME = "agent";
    /** The agent's display name in its comments; not translated (#689). */
    private static final String AGENT_NAME = "AI Agent";

    /**
     * Appended to the task of every pull-request edit ({@link #resolveMergeConflicts},
     * {@link #fixReviewFindings}): the rules of the bot's issue-implementation prompt — the system
     * prompt of these runs as well — apply to the change as to an issue implementation; only what
     * the prompt says about branches, commits and pull requests yields to the task.
     */
    static final String PULL_REQUEST_EDIT_RULES = """
            ## Rules for this change

            Your system prompt is this bot's issue-implementation prompt. Apply its rules to this change \
            exactly as you would when implementing an issue: its coding conventions, style, documentation, \
            testing and validation requirements, and anything else it asks of a code change. Where it \
            describes creating branches, commits, pull requests or issue comments, the task above takes \
            precedence: you work on the pull request's existing branch, and the bot commits and pushes.""";

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    private final AiClient aiClient;
    private final PromptService promptService;
    private final AgentConfigProperties agentConfig;
    private final AgentSessionService sessionService;
    private final ToolExecutionService toolExecutionService;
    private final ToolCatalog toolCatalog;
    private final WorkspaceService workspaceService;
    private final String issueAgentSystemPrompt;
    private final McpOrchestrationService mcpOrchestrationService;
    private final McpConfiguration mcpConfiguration;
    private final McpToolCatalog mcpToolCatalog;
    private final SystemPromptAssembler systemPromptAssembler;
    private final Set<String> allowedBuiltinTools;

    // Extracted helpers
    private final AiResponseParser responseParser;
    private final AgentPromptBuilder promptBuilder;
    private final IssueNotificationService notificationService;
    private final AgentErrorNotificationService errorNotificationService;
    /** The bot's response language (#688, #689) for the agent's fixed comment texts. */
    private final String language;
    private final BranchSwitcher branchSwitcher;
    private final AgentToolRouter toolRouter;
    private final CriticAgent criticAgent;
    private final int contextWindowTokens;
    /** Times the entries of the runs' status comments. */
    private final Clock clock = Clock.systemUTC();

    public IssueImplementationService(IssueImplementationContext context,
                                      AgentCollaborators collaborators) {
        AgentConfigProperties agentConfig = collaborators.agentConfig();
        ToolExecutionService toolExecutionService = collaborators.toolExecutionService();
        ToolCatalog toolCatalog = collaborators.toolCatalog();
        this.repositoryPlatform = context.repositoryPlatform();
        this.repositoryClient = repositoryPlatform.getClient();
        this.aiClient = context.aiClient();
        this.promptService = collaborators.promptService();
        this.agentConfig = agentConfig;
        this.sessionService = collaborators.sessionService();
        this.toolExecutionService = toolExecutionService;
        this.toolCatalog = toolCatalog;
        this.workspaceService = collaborators.workspaceService();
        this.issueAgentSystemPrompt = context.issueAgentSystemPrompt();
        this.mcpOrchestrationService = context.mcpOrchestrationService();
        this.mcpConfiguration = context.mcpConfiguration();
        this.mcpToolCatalog = context.mcpToolCatalog();
        this.systemPromptAssembler = new SystemPromptAssembler();
        this.allowedBuiltinTools = context.allowedBuiltinTools();
        this.contextWindowTokens = context.contextWindowTokens();

        this.responseParser = new AiResponseParser();
        this.promptBuilder = new AgentPromptBuilder(agentConfig != null ? agentConfig.getContext() : null);
        this.language = context.language();
        this.notificationService = new IssueNotificationService(this.repositoryPlatform, responseParser, toolCatalog,
                language);
        this.errorNotificationService = new AgentErrorNotificationService(this.repositoryClient, language);
        this.branchSwitcher = new BranchSwitcher(toolExecutionService);
        this.toolRouter = new AgentToolRouter(toolExecutionService, toolCatalog, this.mcpOrchestrationService,
                this.mcpConfiguration, this.mcpToolCatalog, this.repositoryClient,
                this.allowedBuiltinTools, collaborators.pythonExecution());
        this.criticAgent = new CriticAgent(
                agentConfig != null ? agentConfig.getCritic() : null,
                agentConfig != null ? agentConfig.getBudget() : null,
                null);
    }

    public void handleIssueAssigned(WebhookPayload payload) {
        String owner     = payload.getRepository().getOwner().getLogin();
        String repo      = payload.getRepository().getName();
        String repoFullName = payload.getRepository().getFullName();
        Long   issueNumber  = payload.getIssue().getNumber();
        String issueTitle   = payload.getIssue().getTitle();
        String issueRef     = normalizeBranchRef(payload.getIssue().getRef());

        log.info("Starting implementation for issue #{} '{}' in {}", issueNumber, issueTitle, repoFullName);

        // An existing session of the other agent, or one that has not failed, skips the
        // assignment and says so on the issue; a FAILED coding session is restarted, so
        // re-assigning the issue starts a new implementation run (#764).
        AgentSession existingSession = sessionService.getSessionByIssue(owner, repo, issueNumber).orElse(null);
        AgentSession session;
        if (existingSession == null) {
            session = sessionService.createSession(owner, repo, issueNumber, issueTitle);
        } else {
            if (existingSession.getSessionType() != AgentSession.AgentSessionType.CODING) {
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        agentComment("notice.codingAgent.writerSessionExists"));
                log.info("Session already exists for issue #{}, skipping initial implementation", issueNumber);
                return;
            }
            session = sessionService.restartFailedSession(owner, repo, issueNumber,
                    AgentSession.AgentSessionType.CODING).orElse(null);
            if (session == null) {
                log.info("Session for issue #{} is {} and not FAILED, skipping initial implementation",
                        issueNumber, existingSession.getStatus());
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        agentComment("notice.codingAgent.sessionExists", existingSession.getStatus().name()));
                return;
            }
            log.info("Restarting FAILED session for issue #{}", issueNumber);
        }
        // The run's one status comment, opened by the acknowledgement below.
        AgentStatusComment status = statusComment(owner, repo, issueNumber, false);

        try {
            String issueCommentsContext = fetchIssueCommentsContext(owner, repo, issueNumber);

            status.add("🚀 " + BotLanguages.text(language, "notice.codingAgent.assigned"));

            // Determine base branch
            String baseBranch;
            if (issueRef != null && !issueRef.isBlank()) {
                baseBranch = issueRef;
                log.info("Using issue branch '{}' as base for issue #{}", baseBranch, issueNumber);
            } else {
                baseBranch = repositoryClient.getDefaultBranch(owner, repo);
                log.info("No issue branch set, using default branch '{}' for issue #{}", baseBranch, issueNumber);
            }

            // Clone repository once — all operations happen in this workspace
            WorkspaceResult wsResult = workspaceService.prepareWorkspace(
                    repositoryPlatform, owner, repo, baseBranch, null);
            if (!wsResult.success()) {
                sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
                status.finish(AgentStatusComment.Status.FAILED);
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        workspaceFailedComment(wsResult));
                return;
            }
            try (Workspace workspace = wsResult.workspace()) {
                implementIssue(workspace, session, payload, issueCommentsContext, baseBranch, status);
            }
        } catch (WorkflowRunCancelledException e) {
            // An operator cancelled the run (#764) before anything was pushed: the session this run
            // created goes, so the issue is free for a new run. The orchestrator posts the note.
            log.info("Implementation of issue #{} in {} was cancelled by an operator", issueNumber, repoFullName);
            status.finish(AgentStatusComment.Status.CANCELLED);
            sessionService.deleteUnpublishedSession(session);
            throw e;
        } catch (Exception e) {
            log.error("Failed to implement issue #{} in {}: {}", issueNumber, repoFullName, e.getMessage());
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            status.finish(AgentStatusComment.Status.FAILED);
            errorNotificationService.postInternalErrorComment(owner, repo, issueNumber,
                    AGENT_NAME,
                    BotLanguages.text(language, "notice.agentError.retryWithDetails"), e);
            throw e;
        } finally {
            // Every successful end finishes the comment as completed first; anything else failed.
            status.finish(AgentStatusComment.Status.FAILED);
        }
    }

    /** Runs the implementation in the prepared workspace, then pushes it and opens the PR. */
    private void implementIssue(Workspace workspace, AgentSession session, WebhookPayload payload,
                                String issueCommentsContext, String baseBranch, AgentStatusComment status) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        String repoFullName = payload.getRepository().getFullName();
        Long issueNumber = payload.getIssue().getNumber();
        String issueTitle = payload.getIssue().getTitle();
        String issueBody = payload.getIssue().getBody();

        // Fetch repository tree for context
        List<RepositoryTreeEntry> tree = repositoryClient.getRepositoryTree(owner, repo, baseBranch);
        String treeContext  = promptBuilder.buildTreeContext(tree);
        String systemPrompt = resolveAgentSystemPrompt();

        // Single implementation loop — symmetric to WriterAgentService#handleIssueAssigned.
        // The previous "Step 1" (separate one-shot AI call to ask which files were needed)
        // has been folded into the AgentLoop: the CodingAgentStrategy already supports
        // context-only rounds (`requestFiles`/`requestTools` in legacy mode, or `cat`/`rg`
        // tool calls in native mode), so a dedicated pre-loop turn was redundant and
        // diverged from the writer flow.
        String implementationPrompt = promptBuilder.buildImplementationPromptWithContext(
                issueTitle, issueBody, issueCommentsContext, treeContext,
                "(no files preloaded — request more via `requestFiles`/`requestTools` or "
                        + "use context tools like `cat`, `rg`, `find`, `tree` if you need to inspect specific files)");
        implementationPrompt = withLanguageInstruction(implementationPrompt);

        // Tool listings are now part of the system prompt (rendered dynamically
        // by SystemPromptAssembler in LEGACY mode / advertised via the function-calling
        // API in NATIVE mode), so the implementation prompt no longer duplicates them.
        log.info("Starting implementation loop for issue #{}", issueNumber);
        AgentRunContext ctx = AgentRunContext.forIssue(
                session, owner, repo, issueNumber, workspace, baseBranch);
        ToolImplementationLoopResult implementationResult = runToolImplementationLoop(
                ctx, implementationPrompt, systemPrompt, status);
        boolean implementationSucceeded = implementationResult.success();

        // Answer-only run: the issue needed no repository change. Publish the
        // model's answer and stop — no commit, no push, no PR, and no critic
        // (there is no diff to reflect on).
        if (implementationResult.answer() != null) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.ANSWERED);
            status.finish(AgentStatusComment.Status.COMPLETED);
            notificationService.postAnswerComment(owner, repo, issueNumber,
                    implementationResult.answer().text());
            log.info("Issue #{} answered without repository changes; no PR opened", issueNumber);
            return;
        }

        if (!implementationSucceeded) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    agentComment("notice.codingAgent.implementationFailed"));
            return;
        }

        // Commit and push to new feature branch
        String branchName = agentConfig.getBranchPrefix() + "issue-" + issueNumber;
        sessionService.setBranchName(session, branchName);

        // Step 7.3 — optional Critic / Reflection step. With critic.enabled=false
        // (default) this short-circuits without an LLM call.
        ImplementationPlan plannedPlan = implementationResult.plan();
        ReflectionResult reflection = criticAgent.review(
                issueTitle, issueBody,
                plannedPlan != null ? plannedPlan.getSummary() : null,
                workspace.diffStat(),
                aiClient);
        if (reflection.outcome() == ReflectionResult.Outcome.ABORT) {
            log.warn("Critic aborted implementation for issue #{}: {}",
                    issueNumber, reflection.feedback());
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    criticComment("notice.codingAgent.criticAbort", reflection.feedback()));
            return;
        }
        if (reflection.outcome() == ReflectionResult.Outcome.ITERATE) {
            log.info("Critic requested another iteration for issue #{}: {}",
                    issueNumber, reflection.feedback());
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    criticComment("notice.codingAgent.criticIterate", reflection.feedback()));
            return;
        }

        // GitLab closes an issue on "implement #n" too, so an unconfirmed run avoids that wording.
        String commitMessage = String.format(implementationResult.completionUnconfirmed()
                        ? "agent: partial work, refs #%d - %s" : "agent: implement #%d - %s",
                issueNumber, issueTitle);
        boolean pushed = workspace.commitAndPush(branchName, commitMessage, true);

        if (!pushed) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    agentComment("notice.codingAgent.pushFailed"));
            return;
        }

        // Create pull request
        ImplementationPlan lastPlan = implementationResult.plan();
        String prTitle = pullRequestTitle(issueTitle, issueNumber,
                implementationResult.completionUnconfirmed());
        String prBody  = promptBuilder.buildPrBody(issueNumber, lastPlan != null ? lastPlan
                : ImplementationPlan.builder().summary(automatedImplementationSummary()).build(), language);
        Long prNumber = repositoryClient.createPullRequest(owner, repo, prTitle, prBody,
                branchName, implementationResult.selectedBranch());

        sessionService.setPrNumber(session, prNumber);
        status.finish(AgentStatusComment.Status.COMPLETED);
        notificationService.postSuccessComment(owner, repo, issueNumber, lastPlan, prNumber);
        log.info("Successfully created PR #{} for issue #{} in {}", prNumber, issueNumber, repoFullName);
    }

    /**
     * Unified tool-based implementation loop — used by both {@link #handleIssueAssigned} and
     * {@link #handleIssueComment}. The actual decision logic lives in
     * {@link CodingAgentStrategy}; this method just wires up the {@link AgentLoop}
     * with that strategy and the per-run context.
     *
     * @param ctx         the per-run context, built by the caller with
     *                    {@link AgentRunContext#forIssue} or {@link AgentRunContext#forFollowUp}
     *                    so that the run's naming and comment placement are decided where the run
     *                    is started
     * @param userMessage the next user turn to kick off this loop (will be appended to the session)
     * @param status      the run's status comment, which the loop appends its work items to; the
     *                    caller finishes it once the run's outcome is known
     * @return success flag plus the branch finally selected for context lookups
     */
    private ToolImplementationLoopResult runToolImplementationLoop(
            AgentRunContext ctx, String userMessage, String systemPrompt, AgentStatusComment status) {

        CodingAgentStrategy strategy = new CodingAgentStrategy(
                systemPrompt,
                promptBuilder,
                responseParser,
                notificationService,
                status,
                sessionService,
                branchSwitcher,
                toolRouter,
                toolCatalog,
                agentConfig,
                mcpOrchestrationService,
                mcpToolCatalog,
                allowedBuiltinTools,
                this::fetchRequestedContext,
                language);

        // Step 7.2 — budgets are now sourced from BudgetConfig. Validation
        // sub-budget is still a hint (the strategy enforces it internally),
        // but the loop's hard cap derives from validation+tool+context rounds.
        AgentConfigProperties.BudgetConfig budgetCfg = agentConfig.getBudget();
        int maxRetries = budgetCfg.getMaxValidationRetries();
        int maxToolRounds = agentConfig.getValidation().getMaxToolExecutions();
        int hardCap = Math.max(budgetCfg.getMaxRounds(),
                maxRetries + maxToolRounds + budgetCfg.getMaxContextRounds() + 2 /* slack */);
        AgentBudget budget = new AgentBudget(hardCap, budgetCfg.getMaxContextRounds(),
                maxRetries, budgetCfg.getMaxTokensPerCall(),
                budgetCfg.getMaxToolResultChars(), budgetCfg.getMaxHistoryChars(),
                contextWindowTokens, budgetCfg.getProactiveCompactionThreshold());
        AgentLoop loop = new AgentLoop(aiClient, sessionService, budget);
        LoopOutcome outcome = loop.run(ctx, userMessage, strategy);
        // The strategy returns the final ImplementationPlan as the outcome payload.
        // Read it from here rather than from the (detached) session object, whose
        // in-memory state is no longer mutated by the persistence layer.
        ImplementationPlan plan = outcome.payload() instanceof ImplementationPlan p ? p : null;
        // An answer-only run carries LoopOutcome.AgentAnswer instead of a plan: the
        // issue needed no repository change, so the caller posts the text.
        LoopOutcome.AgentAnswer answer = outcome.payload() instanceof LoopOutcome.AgentAnswer a ? a : null;
        return new ToolImplementationLoopResult(outcome.success(), outcome.selectedBranch(), plan, answer);
    }

    /**
     * Outcome of {@link #resolveMergeConflicts} and {@link #fixReviewFindings}.
     *
     * @param success whether the coding agent finished with workspace changes and, when validation
     *                is enabled, passing validation
     * @param summary the agent's final summary or answer, may be {@code null}
     */
    public record PullRequestEditResult(boolean success, String summary) {
    }

    /**
     * Lets the coding agent resolve the conflicts of a merge that stopped in {@code workspace} —
     * the same loop and strategy as an issue implementation (context rounds, file tools, mandatory
     * validation with retries, progress comments on the pull request), started with
     * {@code userMessage} instead of an issue. Runs in a fresh, unsaved session, so an agent
     * session that owns the pull request stays untouched; creates no branch, commit or pull
     * request — the caller commits and pushes the merge.
     */
    public PullRequestEditResult resolveMergeConflicts(Workspace workspace, String owner, String repo,
                                                      Long prNumber, String prTitle, String headBranch,
                                                      String userMessage) {
        log.info("Starting conflict resolution for PR #{} in {}/{}", prNumber, owner, repo);
        return editPullRequest(workspace, owner, repo, prNumber, prTitle, headBranch, userMessage);
    }

    /**
     * Lets the coding agent fix review findings on the pull request's head branch checked out in
     * {@code workspace} ({@code @bot fix O12-F3}, #723) — the same loop, strategy, session handling
     * and validation as {@link #resolveMergeConflicts}, started with {@code userMessage}; creates no
     * branch, commit or pull request — the caller commits and pushes the fix.
     */
    public PullRequestEditResult fixReviewFindings(Workspace workspace, String owner, String repo,
                                                  Long prNumber, String prTitle, String headBranch,
                                                  String userMessage) {
        log.info("Starting review-finding fix for PR #{} in {}/{}", prNumber, owner, repo);
        return editPullRequest(workspace, owner, repo, prNumber, prTitle, headBranch, userMessage);
    }

    private PullRequestEditResult editPullRequest(Workspace workspace, String owner, String repo,
                                                  Long prNumber, String prTitle, String headBranch,
                                                  String userMessage) {
        AgentSession session = new AgentSession(owner, repo, prNumber, prTitle);
        AgentRunContext ctx = AgentRunContext.forPullRequest(session, owner, repo, prNumber, workspace, headBranch);
        // The bot's issue-implementation prompt is the system prompt; the task names it, so its
        // rules are applied to the change even though the task is not an issue.
        AgentStatusComment status = statusComment(owner, repo, prNumber, true);
        try {
            ToolImplementationLoopResult result = runToolImplementationLoop(ctx,
                    withLanguageInstruction(userMessage.stripTrailing() + "\n\n" + PULL_REQUEST_EDIT_RULES),
                    resolveAgentSystemPrompt(), status);
            if (result.answer() != null) {
                // The agent answered without finishing the change: nothing to commit.
                return new PullRequestEditResult(false, result.answer().text());
            }
            // The callers report the edit as done and have no way to mark it as possibly incomplete,
            // so it only counts when the agent itself ended the run.
            boolean success = result.success() && !result.completionUnconfirmed();
            if (success) {
                status.finish(AgentStatusComment.Status.COMPLETED);
            }
            return new PullRequestEditResult(success,
                    result.plan() != null ? result.plan().getSummary() : null);
        } catch (WorkflowRunCancelledException e) {
            status.finish(AgentStatusComment.Status.CANCELLED);
            throw e;
        } finally {
            status.finish(AgentStatusComment.Status.FAILED);
        }
    }

    /**
     * Handles a comment on an issue that mentions the bot.
     */
    public void handleIssueComment(WebhookPayload payload) {
        String owner       = payload.getRepository().getOwner().getLogin();
        String repo        = payload.getRepository().getName();
        String repoFullName = payload.getRepository().getFullName();
        Long   issueNumber  = payload.getIssue().getNumber();
        CommentId commentId = payload.getComment().getId();

        log.info("Handling agent comment #{} on issue #{} in {}", commentId, issueNumber, repoFullName);

        Optional<AgentSession> sessionOpt = sessionService.getSessionByIssue(owner, repo, issueNumber);
        if (sessionOpt.isEmpty()) {
            log.debug("No agent session found for issue #{}, trying PR number lookup", issueNumber);
            sessionOpt = sessionService.getSessionByPr(owner, repo, issueNumber);
        }
        if (sessionOpt.isEmpty()) {
            log.info("No agent session found for issue/PR #{}, ignoring comment", issueNumber);
            return;
        }

        AgentSession session = sessionOpt.get();
        if (session.getSessionType() != AgentSession.AgentSessionType.CODING) {
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    agentComment("notice.codingAgent.writerSessionOwnsIssue"));
            return;
        }
        AgentSession.AgentSessionStatus statusBefore = session.getStatus();

        try {
            // The 👀 acknowledgment is owned by the webhook entry points
            // (IssueWorkflowOrchestrator for issue comments, BotWebhookService
            // for PR comments) so every issue workflow gets it uniformly.
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.UPDATING);

            // Compact persisted history before starting a new agent run to prevent
            // unbounded growth across follow-up sessions. Rebind to the returned
            // managed entity: our current reference's messages collection still
            // points at the rows compaction just deleted, and feeding that to the
            // loop would trigger ObjectNotFoundException.
            session = sessionService.compactContextWindow(session.getId());

            String branchName    = session.getBranchName();
            String defaultBranch = repositoryClient.getDefaultBranch(owner, repo);
            String workingBranch = branchName != null ? branchName : defaultBranch;

            // Clone working branch into fresh workspace
            WorkspaceResult wsResult = workspaceService.prepareWorkspace(
                    repositoryPlatform, owner, repo, workingBranch, null);
            if (!wsResult.success()) {
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        workspaceFailedComment(wsResult));
                return;
            }
            try (Workspace workspace = wsResult.workspace()) {
                applyFollowUp(workspace, session, payload, defaultBranch, workingBranch);
            }
        } catch (WorkflowRunCancelledException e) {
            // An operator cancelled the follow-up (#764): the session goes back to where it was, so
            // the next comment continues it. The orchestrator posts the note.
            log.info("Follow-up on issue #{} in {} was cancelled by an operator", issueNumber, repoFullName);
            sessionService.setStatus(session, statusBefore);
            throw e;
        } catch (Exception e) {
            log.error("Failed to handle comment on issue #{}: {}", issueNumber, e.getMessage());
            errorNotificationService.postInternalErrorComment(owner, repo, issueNumber,
                    AGENT_NAME,
                    BotLanguages.text(language, "notice.agentError.retryWithDetails"), e);
            if (session.getStatus() == AgentSession.AgentSessionStatus.UPDATING) {
                sessionService.setStatus(session,
                        session.getPrNumber() != null ? AgentSession.AgentSessionStatus.PR_CREATED
                                                      : AgentSession.AgentSessionStatus.FAILED);
            }
            throw e;
        }
    }

    /** Runs the follow-up in the prepared workspace, then pushes it and opens a PR if there is none yet. */
    private void applyFollowUp(Workspace workspace, AgentSession session, WebhookPayload payload,
                               String defaultBranch, String workingBranch) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        // A comment on a pull request carries the PR number here: PRs and issues share one
        // number line, so the thread the user wrote in and the issue this session implements
        // are two different numbers. Replies stay on the thread; the branch name, the commit
        // message, the PR body and the agent context belong to the issue the session owns.
        Long threadNumber = payload.getIssue().getNumber();
        Long issueNumber = session.getIssueNumber();
        String commentBody = payload.getComment().getBody();

        String systemPrompt = resolveAgentSystemPrompt();
        String issueCommentsContext = fetchIssueCommentsContext(owner, repo, threadNumber);
        // The specification is not part of the persisted history, so after a compaction a
        // follow-up would carry the whole discussion and no task at all. Re-read the issue the
        // session implements — not the PR the comment may sit on — on every follow-up.
        String userMessage  = withLanguageInstruction(promptBuilder.buildContinuationPrompt(
                session.getIssueTitle(), fetchIssueBody(owner, repo, issueNumber),
                commentBody, issueCommentsContext));

        log.info("Requesting AI to continue implementation for issue #{}", issueNumber);
        // The branch, the commit and the context belong to the issue; the replies stay on the
        // thread the comment arrived on, which is the pull request when it is one.
        AgentRunContext ctx = AgentRunContext.forFollowUp(
                session, owner, repo, issueNumber, threadNumber, workspace, workingBranch);
        // The webhook dispatcher marks the issue of a pull request comment as a pull request.
        AgentStatusComment status = statusComment(owner, repo, threadNumber,
                payload.getIssue().getPullRequest() != null);
        try {
            continueImplementation(workspace, session, ctx, userMessage, systemPrompt, status,
                    defaultBranch);
        } catch (WorkflowRunCancelledException e) {
            status.finish(AgentStatusComment.Status.CANCELLED);
            throw e;
        } finally {
            // Every successful end finishes the comment as completed first; anything else failed.
            status.finish(AgentStatusComment.Status.FAILED);
        }
    }

    /** The follow-up run itself, after {@link #applyFollowUp} prepared its prompt and context. */
    private void continueImplementation(Workspace workspace, AgentSession session, AgentRunContext ctx,
                                        String userMessage, String systemPrompt, AgentStatusComment status,
                                        String defaultBranch) {
        String owner = ctx.owner();
        String repo = ctx.repo();
        Long threadNumber = ctx.commentTargetNumber();
        Long issueNumber = ctx.issueNumber();
        String branchName = session.getBranchName();
        // runToolImplementationLoop handles: AI call, context rounds, tool execution, retries
        ToolImplementationLoopResult implementationResult = runToolImplementationLoop(
                ctx, userMessage, systemPrompt, status);
        boolean success = implementationResult.success();
        String selectedContextBranch = implementationResult.selectedBranch();

        // Answer-only follow-up. The session keeps PR_CREATED when it already
        // has a pull request: an answer to a question must not erase that state.
        if (implementationResult.answer() != null) {
            sessionService.setStatus(session, session.getPrNumber() != null
                    ? AgentSession.AgentSessionStatus.PR_CREATED
                    : AgentSession.AgentSessionStatus.ANSWERED);
            status.finish(AgentStatusComment.Status.COMPLETED);
            notificationService.postAnswerComment(owner, repo, threadNumber,
                    implementationResult.answer().text());
            log.info("Answered follow-up on issue #{} without repository changes", issueNumber);
            return;
        }

        if (!success) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.PR_CREATED);
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, threadNumber,
                    agentComment("notice.codingAgent.followUpValidationFailed"));
            return;
        }

        // Commit and push. Unlike editPullRequest(), a run that hit its budget is pushed as well:
        // the follow-up comment warns that steps may be missing, and the next follow-up can build
        // on the validated work instead of starting over.
        boolean createNew = (branchName == null);
        if (createNew) {
            branchName = agentConfig.getBranchPrefix() + "issue-" + issueNumber;
            sessionService.setBranchName(session, branchName);
        }
        String commitMessage = String.format("agent: follow-up for #%d", issueNumber);
        boolean pushed = workspace.commitAndPush(branchName, commitMessage, createNew);
        if (!pushed) {
            status.finish(AgentStatusComment.Status.FAILED);
            repositoryClient.postIssueComment(owner, repo, threadNumber,
                    agentComment("notice.codingAgent.followUpPushFailed"));
            return;
        }

        // Create PR if not yet existing. Track the effective PR number in a
        // local: setPrNumber persists to the DB but does not mutate our
        // detached session, so session.getPrNumber() would read stale below.
        ImplementationPlan latestPlan = implementationResult.plan();
        Long prNumber = session.getPrNumber();
        if (prNumber == null) {
            String prTitle = pullRequestTitle(session.getIssueTitle(), issueNumber,
                    implementationResult.completionUnconfirmed());
            String prBody = promptBuilder.buildPrBody(issueNumber, latestPlan != null ? latestPlan
                    : ImplementationPlan.builder().summary(automatedImplementationSummary()).build(), language);
            prNumber = repositoryClient.createPullRequest(owner, repo, prTitle, prBody,
                    branchName, createNew ? selectedContextBranch : defaultBranch);
            sessionService.setPrNumber(session, prNumber);
        }

        sessionService.setStatus(session, AgentSession.AgentSessionStatus.PR_CREATED);
        status.finish(AgentStatusComment.Status.COMPLETED);
        notificationService.postFollowUpSuccessComment(owner, repo, threadNumber,
                latestPlan, prNumber);
        log.info("Successfully applied follow-up changes for issue #{}", issueNumber);
    }

    // ---- helpers ---------------------------------------------------------

    /** A new run's status comment on {@code targetNumber}, posted with its first work item. */
    private AgentStatusComment statusComment(String owner, String repo, Long targetNumber, boolean pullRequest) {
        return new AgentStatusComment(repositoryClient, owner, repo, targetNumber, pullRequest, language, clock);
    }

    /** {@code 🤖 **AI Agent**: <text>} in the bot's language. */
    private String agentComment(String key, Object... args) {
        return "🤖 **" + AGENT_NAME + "**: " + BotLanguages.text(language, key, args);
    }

    /** {@code 🤖 **AI Agent (Critic)**: <text>}; the critic's feedback is the model's own text. */
    private String criticComment(String key, String feedback) {
        return "🤖 **" + AGENT_NAME + " (Critic)**: "
                + BotLanguages.text(language, key, String.valueOf(feedback));
    }

    /** The title carries a closing keyword as well, because a squash merge commits it. */
    private static String pullRequestTitle(String issueTitle, Long issueNumber, boolean unconfirmed) {
        String keyword = unconfirmed ? "refs" : "fixes";
        return String.format("AI Agent: %s (%s #%d)", issueTitle, keyword, issueNumber);
    }

    private String automatedImplementationSummary() {
        return BotLanguages.text(language, "notice.codingAgent.automatedImplementation");
    }

    /**
     * Repeats the bot's response-language instruction at the end of the run's first user message.
     * The system prompt already carries it, but the agent's notes between tool calls are posted
     * as progress comments and otherwise follow the English task text (#689). Without a
     * language the message is unchanged.
     */
    private String withLanguageInstruction(String userMessage) {
        String instruction = BotLanguages.promptInstruction(language);
        return instruction == null ? userMessage : userMessage + "\n\n" + instruction;
    }

    private String workspaceFailedComment(WorkspaceResult wsResult) {
        return "⚠️ **" + AGENT_NAME + "**: "
                + BotLanguages.text(language, "notice.codingAgent.workspaceFailed", String.valueOf(wsResult.error()));
    }

    /**
     * Body of the issue a session implements, for the follow-up prompt. Best effort: a provider
     * that cannot answer leaves the specification block empty instead of failing the run.
     */
    private String fetchIssueBody(String owner, String repo, Long issueNumber) {
        if (issueNumber == null) {
            return "";
        }
        try {
            return repositoryClient.getIssueDetails(owner, repo, issueNumber)
                    .map(IssueDetails::body)
                    .orElse("");
        } catch (Exception e) {
            log.warn("Failed to fetch issue #{} for the follow-up prompt: {}", issueNumber, e.getMessage());
            return "";
        }
    }

    private String fetchIssueCommentsContext(String owner, String repo, Long issueNumber) {
        try {
            List<IssueComment> issueComments = repositoryClient.getIssueComments(owner, repo, issueNumber);
            List<IssueComment> humanIssueComments = filterBotAuthoredComments(owner, issueComments);
            log.info("Fetched {} issue comments for issue #{} in {}/{}",
                    issueComments.size(), issueNumber, owner, repo);
            if (humanIssueComments.size() != issueComments.size()) {
                log.info("Excluded {} bot-authored issue comments from context for issue #{} in {}/{}",
                        issueComments.size() - humanIssueComments.size(), issueNumber, owner, repo);
            }
            return promptBuilder.buildIssueCommentsContext(humanIssueComments);
        } catch (Exception e) {
            log.warn("Failed to fetch issue comments for issue #{} in {}/{}: {}",
                    issueNumber, owner, repo, e.getMessage());
            return "Issue comments could not be loaded: " + e.getMessage();
        }
    }

    /**
     * Drops the comments the bot itself wrote, recognised by the author's id. When the bot's
     * account cannot be resolved, nothing is dropped.
     */
    private List<IssueComment> filterBotAuthoredComments(String owner, List<IssueComment> issueComments) {
        if (issueComments.isEmpty()) {
            return issueComments;
        }
        String botId;
        try {
            botId = repositoryPlatform.getUser(owner).id();
        } catch (RuntimeException e) {
            log.warn("Could not resolve the bot account, keeping all issue comments in context: {}", e.getMessage());
            return issueComments;
        }
        return issueComments.stream()
                .filter(comment -> !botId.equals(comment.author().id()))
                .toList();
    }

    private String resolveAgentSystemPrompt() {
        // Drive the prompt mode purely off the configured client (i.e. the operator's
        // `use_legacy_tool_calling` toggle). The coding strategy advertises native
        // function-calling whenever the client supports it, so the prompt and the
        // transport stay in sync without a separate static hint.
        ToolingMode mode = (aiClient != null && aiClient.supportsNativeTools())
                ? ToolingMode.NATIVE : ToolingMode.LEGACY;
        return resolveAgentSystemPrompt(mode);
    }

    /**
     * Variant used by Step 1 (one-shot file-context request) which always wants the
     * JSON-protocol guidance regardless of whether the implementation loop later runs
     * in native mode.
     */
    private String resolveAgentSystemPrompt(ToolingMode mode) {
        String basePrompt;
        if (issueAgentSystemPrompt != null && !issueAgentSystemPrompt.isBlank()) {
            basePrompt = issueAgentSystemPrompt;
        } else {
            basePrompt = promptService.getSystemPrompt(AGENT_PROMPT_NAME);
        }
        return systemPromptAssembler.assemble(basePrompt, toolCatalog, allowedBuiltinTools,
                mcpToolCatalog, mode,
                SystemPromptAssembler.PromptKind.ISSUE_AGENT);
    }

    /**
     * Fetches any additional repository context requested by the AI.
     * Context tools are run against the already-cloned {@code workspace}.
     */
    private String fetchRequestedContext(String owner, String repo, String ref,
                                         List<String> filePaths,
                                         List<ImplementationPlan.ToolRequest> toolRequests,
                                         Workspace workspace) {
        StringBuilder sb = new StringBuilder();

        if (filePaths != null && !filePaths.isEmpty()) {
            sb.append("## Requested Files\n");
            sb.append(fetchSpecificFiles(owner, repo, ref, filePaths));
        }

        String toolOutput = executeRequestedContextTools(workspace, toolRequests);
        if (!toolOutput.isBlank()) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append("## Repository Tool Results\n").append(toolOutput);
        }

        return sb.isEmpty() ? "No additional repository context could be retrieved." : sb.toString();
    }


    private String executeRequestedContextTools(Workspace workspace,
                                                List<ImplementationPlan.ToolRequest> toolRequests) {
        if (toolRequests == null || toolRequests.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int toolCount = 0;
        for (ImplementationPlan.ToolRequest toolRequest : toolRequests) {
            if (toolRequest == null || toolRequest.getTool() == null || toolRequest.getTool().isBlank()) {
                continue;
            }
            if (toolCount >= agentConfig.getBudget().getMaxContextToolRequestsPerRound()) {
                sb.append("\nAdditional tool requests were skipped after reaching the per-round limit of ")
                        .append(agentConfig.getBudget().getMaxContextToolRequestsPerRound()).append(".\n");
                break;
            }
            toolCount++;
            ToolResult result = isMcpTool(toolRequest.getTool())
                    ? mcpOrchestrationService.executeTool(mcpConfiguration, mcpToolCatalog,
                    toolRequest.getTool(), toolRequest.getArgs())
                    : toolExecutionService.executeContextTool(workspace, toolRequest.getTool(), toolRequest.getArgs());
            sb.append("### `").append(toolRequest.getTool());
            if (toolRequest.getArgs() != null && !toolRequest.getArgs().isEmpty()) {
                sb.append(" ").append(String.join(" ", toolRequest.getArgs()));
            }
            sb.append("`\n");
            if (result.success()) {
                String output = result.output();
                sb.append(output == null || output.isBlank() ? "(no output)" : output).append("\n\n");
            } else {
                sb.append("Failed: ").append(ToolFailures.describe(result))
                        .append("\n\n");
            }
        }
        return sb.toString().strip();
    }

    /**
     * Fetches specific file contents from the repository.
     */
    private String fetchSpecificFiles(String owner, String repo, String ref, List<String> filePaths) {
        StringBuilder sb = new StringBuilder();
        int totalChars = 0;

        for (String path : filePaths) {
            if (totalChars > agentConfig.getMaxFileContentChars()) {
                sb.append("\n(File context truncated due to size limits)\n");
                break;
            }
            try {
                String content = repositoryClient.getFileContent(owner, repo, path, ref);
                if (content != null && !content.isEmpty()) {
                    sb.append("\n--- File: ").append(path).append(" ---\n");
                    sb.append(content).append("\n");
                    totalChars += content.length();
                }
            } catch (Exception e) {
                log.debug("Could not fetch file content for {}: {}", path, e.getMessage());
            }
        }
        return sb.toString();
    }

    /**
     * Normalizes a branch reference by removing the "refs/heads/" prefix if present.
     */
    private String normalizeBranchRef(String ref) {
        return BranchRefs.normalize(ref);
    }

    private boolean isMcpTool(String toolName) {
        return McpTools.isMcpTool(mcpOrchestrationService, mcpToolCatalog, toolName);
    }


    /**
     * Result of the implementation loop: success flag, the final branch used for
     * context lookups, the final {@link ImplementationPlan} produced by the agent
     * (may be {@code null} on failure) and — for an answer-only run — the
     * {@link LoopOutcome.AgentAnswer} the caller must publish as a comment
     * instead of committing and opening a pull request.
     */
    private record ToolImplementationLoopResult(boolean success, String selectedBranch,
                                                ImplementationPlan plan,
                                                LoopOutcome.AgentAnswer answer) {

        /** Whether the run ended on its budget, so steps may be missing. */
        boolean completionUnconfirmed() {
            return plan != null && plan.isCompletionUnconfirmed();
        }
    }

}
