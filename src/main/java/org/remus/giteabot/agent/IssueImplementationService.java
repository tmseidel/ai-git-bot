package org.remus.giteabot.agent;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.critic.CriticAgent;
import org.remus.giteabot.agent.critic.ReflectionResult;
import org.remus.giteabot.agent.issueimpl.AgentPromptBuilder;
import org.remus.giteabot.agent.issueimpl.AiResponseParser;
import org.remus.giteabot.agent.issueimpl.CodingAgentStrategy;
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
import org.remus.giteabot.agent.validation.ToolExecutionService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.PromptService;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;

import java.util.List;
import java.util.Map;
import java.util.Optional;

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
    private final java.util.Set<String> allowedBuiltinTools;

    // Extracted helpers
    private final AiResponseParser responseParser;
    private final AgentPromptBuilder promptBuilder;
    private final IssueNotificationService notificationService;
    private final AgentErrorNotificationService errorNotificationService;
    private final BranchSwitcher branchSwitcher;
    private final AgentToolRouter toolRouter;
    private final CriticAgent criticAgent;
    private final int contextWindowTokens;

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
        this.notificationService = new IssueNotificationService(this.repositoryPlatform, responseParser, toolCatalog);
        this.errorNotificationService = new AgentErrorNotificationService(this.repositoryClient);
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

        // Check if there's already a session for this issue
        AgentSession existingSession = sessionService.getSessionByIssue(owner, repo, issueNumber).orElse(null);
        if (existingSession != null) {
            if (existingSession.getSessionType() != AgentSession.AgentSessionType.CODING) {
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        "🤖 **AI Agent**: A technical-writer session already exists for this issue. "
                                + "Please clone the issue if you want the coding agent to implement it separately.");
            }
            log.info("Session already exists for issue #{}, skipping initial implementation", issueNumber);
            return;
        }

        AgentSession session = sessionService.createSession(owner, repo, issueNumber, issueTitle);

        try {
            String issueCommentsContext = fetchIssueCommentsContext(owner, repo, issueNumber);

            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    "🤖 **AI Agent**: I've been assigned to this issue. Analyzing repository structure...");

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
                repositoryClient.postIssueComment(owner, repo, issueNumber,
                        "⚠️ **AI Agent**: Failed to prepare workspace: " + wsResult.error());
                return;
            }
            try (Workspace workspace = wsResult.workspace()) {
                implementIssue(workspace, session, payload, issueCommentsContext, baseBranch);
            }
        } catch (Exception e) {
            log.error("Failed to implement issue #{} in {}: {}", issueNumber, repoFullName, e.getMessage());
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            errorNotificationService.postInternalErrorComment(owner, repo, issueNumber,
                    "AI Agent",
                    "Please try again or mention me again with more details.", e);
            throw e;
        }
    }

    /** Runs the implementation in the prepared workspace, then pushes it and opens the PR. */
    private void implementIssue(Workspace workspace, AgentSession session, WebhookPayload payload,
                                String issueCommentsContext, String baseBranch) {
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

        // Tool listings are now part of the system prompt (rendered dynamically
        // by SystemPromptAssembler in LEGACY mode / advertised via the function-calling
        // API in NATIVE mode), so the implementation prompt no longer duplicates them.
        log.info("Starting implementation loop for issue #{}", issueNumber);
        AgentRunContext ctx = AgentRunContext.forIssue(
                session, owner, repo, issueNumber, workspace, baseBranch);
        ToolImplementationLoopResult implementationResult = runToolImplementationLoop(
                ctx, implementationPrompt, systemPrompt);
        boolean implementationSucceeded = implementationResult.success();

        // Answer-only run: the issue needed no repository change. Publish the
        // model's answer and stop — no commit, no push, no PR, and no critic
        // (there is no diff to reflect on).
        if (implementationResult.answer() != null) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.ANSWERED);
            notificationService.postAnswerComment(owner, repo, issueNumber,
                    implementationResult.answer().text());
            log.info("Issue #{} answered without repository changes; no PR opened", issueNumber);
            return;
        }

        if (!implementationSucceeded) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    """
                    🤖 **AI Agent**: I was unable to produce a valid implementation for this issue. \
                    The issue may be too complex or ambiguous for automated implementation.

                    You can mention me in a comment to provide more details or clarification.""");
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
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    "🤖 **AI Agent (Critic)**: I reviewed my own implementation and decided not to "
                            + "open a PR. Reason: " + reflection.feedback());
            return;
        }
        if (reflection.outcome() == ReflectionResult.Outcome.ITERATE) {
            log.info("Critic requested another iteration for issue #{}: {}",
                    issueNumber, reflection.feedback());
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    "🤖 **AI Agent (Critic)**: My implementation needs another iteration. "
                            + "Mention me to retry. Feedback: " + reflection.feedback());
            return;
        }

        String commitMessage = String.format("agent: implement #%d - %s", issueNumber, issueTitle);
        boolean pushed = workspace.commitAndPush(branchName, commitMessage, true);

        if (!pushed) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.FAILED);
            repositoryClient.postIssueComment(owner, repo, issueNumber,
                    "🤖 **AI Agent**: Implementation succeeded but pushing the branch failed. Please check the logs.");
            return;
        }

        // Create pull request
        ImplementationPlan lastPlan = implementationResult.plan();
        String prTitle = String.format("AI Agent: %s (fixes #%d)", issueTitle, issueNumber);
        String prBody  = promptBuilder.buildPrBody(issueNumber, lastPlan != null ? lastPlan
                : ImplementationPlan.builder().summary("Automated implementation").build());
        Long prNumber = repositoryClient.createPullRequest(owner, repo, prTitle, prBody,
                branchName, implementationResult.selectedBranch());

        sessionService.setPrNumber(session, prNumber);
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
     * @return success flag plus the branch finally selected for context lookups
     */
    private ToolImplementationLoopResult runToolImplementationLoop(
            AgentRunContext ctx, String userMessage, String systemPrompt) {

        CodingAgentStrategy strategy = new CodingAgentStrategy(
                systemPrompt,
                promptBuilder,
                responseParser,
                notificationService,
                sessionService,
                branchSwitcher,
                toolRouter,
                toolCatalog,
                agentConfig,
                mcpOrchestrationService,
                mcpToolCatalog,
                allowedBuiltinTools,
                this::fetchRequestedContext);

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
                    "🤖 **AI Agent**: This issue is currently owned by a technical-writer session. "
                            + "Please clone the issue if you want the coding agent to implement it separately.");
            return;
        }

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
                        "⚠️ **AI Agent**: Failed to prepare workspace: " + wsResult.error());
                return;
            }
            try (Workspace workspace = wsResult.workspace()) {
                applyFollowUp(workspace, session, payload, defaultBranch, workingBranch);
            }
        } catch (Exception e) {
            log.error("Failed to handle comment on issue #{}: {}", issueNumber, e.getMessage());
            errorNotificationService.postInternalErrorComment(owner, repo, issueNumber,
                    "AI Agent",
                    "Please try again or mention me again with more details.", e);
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
        String branchName = session.getBranchName();

        String systemPrompt = resolveAgentSystemPrompt();
        String issueCommentsContext = fetchIssueCommentsContext(owner, repo, threadNumber);
        // The specification is not part of the persisted history, so after a compaction a
        // follow-up would carry the whole discussion and no task at all. Re-read the issue the
        // session implements — not the PR the comment may sit on — on every follow-up.
        String userMessage  = promptBuilder.buildContinuationPrompt(
                session.getIssueTitle(), fetchIssueBody(owner, repo, issueNumber),
                commentBody, issueCommentsContext);

        log.info("Requesting AI to continue implementation for issue #{}", issueNumber);
        // The branch, the commit and the context belong to the issue; the replies stay on the
        // thread the comment arrived on, which is the pull request when it is one.
        AgentRunContext ctx = AgentRunContext.forFollowUp(
                session, owner, repo, issueNumber, threadNumber, workspace, workingBranch);
        // runToolImplementationLoop handles: AI call, context rounds, tool execution, retries
        ToolImplementationLoopResult implementationResult = runToolImplementationLoop(
                ctx, userMessage, systemPrompt);
        boolean success = implementationResult.success();
        String selectedContextBranch = implementationResult.selectedBranch();

        // Answer-only follow-up. The session keeps PR_CREATED when it already
        // has a pull request: an answer to a question must not erase that state.
        if (implementationResult.answer() != null) {
            sessionService.setStatus(session, session.getPrNumber() != null
                    ? AgentSession.AgentSessionStatus.PR_CREATED
                    : AgentSession.AgentSessionStatus.ANSWERED);
            notificationService.postAnswerComment(owner, repo, threadNumber,
                    implementationResult.answer().text());
            log.info("Answered follow-up on issue #{} without repository changes", issueNumber);
            return;
        }

        if (!success) {
            sessionService.setStatus(session, AgentSession.AgentSessionStatus.PR_CREATED);
            repositoryClient.postIssueComment(owner, repo, threadNumber,
                    "🤖 **AI Agent**: Validation failed and I couldn't fix the issues. " +
                    "Please check the tool output above and provide more guidance.");
            return;
        }

        // Commit and push
        boolean createNew = (branchName == null);
        if (createNew) {
            branchName = agentConfig.getBranchPrefix() + "issue-" + issueNumber;
            sessionService.setBranchName(session, branchName);
        }
        String commitMessage = String.format("agent: follow-up for #%d", issueNumber);
        boolean pushed = workspace.commitAndPush(branchName, commitMessage, createNew);
        if (!pushed) {
            repositoryClient.postIssueComment(owner, repo, threadNumber,
                    "🤖 **AI Agent**: Tool execution succeeded but pushing changes failed.");
            return;
        }

        // Create PR if not yet existing. Track the effective PR number in a
        // local: setPrNumber persists to the DB but does not mutate our
        // detached session, so session.getPrNumber() would read stale below.
        ImplementationPlan latestPlan = implementationResult.plan();
        Long prNumber = session.getPrNumber();
        if (prNumber == null) {
            String prTitle = String.format("AI Agent: %s (fixes #%d)", session.getIssueTitle(), issueNumber);
            String prBody = promptBuilder.buildPrBody(issueNumber, latestPlan != null ? latestPlan
                    : ImplementationPlan.builder().summary("Automated implementation").build());
            prNumber = repositoryClient.createPullRequest(owner, repo, prTitle, prBody,
                    branchName, createNew ? selectedContextBranch : defaultBranch);
            sessionService.setPrNumber(session, prNumber);
        }

        sessionService.setStatus(session, AgentSession.AgentSessionStatus.PR_CREATED);
        notificationService.postFollowUpSuccessComment(owner, repo, threadNumber,
                latestPlan, prNumber);
        log.info("Successfully applied follow-up changes for issue #{}", issueNumber);
    }

    // ---- helpers ---------------------------------------------------------

    /**
     * Body of the issue a session implements, for the follow-up prompt. Best effort: a provider
     * that cannot answer leaves the specification block empty instead of failing the run.
     */
    private String fetchIssueBody(String owner, String repo, Long issueNumber) {
        if (issueNumber == null) {
            return "";
        }
        try {
            Map<String, Object> details = repositoryClient.getIssueDetails(owner, repo, issueNumber);
            Object body = details != null ? details.get("body") : null;
            return body != null ? body.toString() : "";
        } catch (Exception e) {
            log.warn("Failed to fetch issue #{} for the follow-up prompt: {}", issueNumber, e.getMessage());
            return "";
        }
    }

    private String fetchIssueCommentsContext(String owner, String repo, Long issueNumber) {
        try {
            List<Map<String, Object>> issueComments = repositoryClient.getIssueComments(owner, repo, issueNumber);
            List<Map<String, Object>> humanIssueComments = filterBotAuthoredComments(owner, issueComments);
            log.info("Fetched {} issue comments for issue #{} in {}/{}",
                    issueComments != null ? issueComments.size() : 0, issueNumber, owner, repo);
            if (issueComments != null && humanIssueComments.size() != issueComments.size()) {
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
     * Drops the comments the bot itself wrote, recognised by the author's id: {@code id} on
     * Gitea, GitHub and GitLab, {@code account_id} on Bitbucket. When the bot's account cannot be
     * resolved, nothing is dropped.
     */
    private List<Map<String, Object>> filterBotAuthoredComments(String owner, List<Map<String, Object>> issueComments) {
        if (issueComments == null || issueComments.isEmpty()) {
            return List.of();
        }
        String botId;
        try {
            botId = repositoryPlatform.getUser(owner).id();
        } catch (RuntimeException e) {
            log.warn("Could not resolve the bot account, keeping all issue comments in context: {}", e.getMessage());
            return issueComments;
        }
        return issueComments.stream()
                .filter(comment -> !botId.equals(extractCommentAuthorId(comment)))
                .toList();
    }

    private String extractCommentAuthorId(Map<String, Object> comment) {
        if (comment == null) {
            return null;
        }
        String user = extractActorId(comment.get("user"));
        return user != null ? user : extractActorId(comment.get("author"));
    }

    private String extractActorId(Object actor) {
        if (actor instanceof Map<?, ?> actorMap) {
            for (String key : List.of("account_id", "id")) {
                String id = WebhookPayload.Owner.of(actorMap.get(key), null).getId();
                if (id != null) {
                    return id;
                }
            }
        }
        return null;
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
                org.remus.giteabot.agent.shared.SystemPromptAssembler.PromptKind.ISSUE_AGENT);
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
    }

}
