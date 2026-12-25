package org.remus.giteabot.prworkflow.agentreview;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.codeexecution.PythonExecutionService;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.ToolExecutionService;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.ReviewCommentProperties;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.learning.feedback.FeedbackHint;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewContext;
import org.remus.giteabot.prworkflow.agentreview.model.AgentReviewLearningSettings;
import org.remus.giteabot.prworkflow.agentreview.model.InlineCommentMode;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.review.structured.ReviewLinkStyle;
import org.remus.giteabot.review.structured.ReviewLinkStyles;
import org.remus.giteabot.review.structured.ReviewLookupToolExecutor;
import org.remus.giteabot.review.structured.ReviewSnapshotService;
import org.remus.giteabot.review.structured.ReviewSubmissionToolExecutor;
import org.remus.giteabot.review.structured.StructuredReviewService;
import org.remus.giteabot.util.TextSupport;

import java.util.function.Consumer;

/**
 * Entry point of the agentic PR-review workflow. Not a Spring singleton — instances are created
 * per-bot by {@link AgentReviewServiceFactory} with the bot's own
 * {@link org.remus.giteabot.ai.AiClient} and {@link RepositoryApiClient}.
 *
 * <p>Generation and publication are separate: {@link AgentReviewExecution} runs the read-only
 * agent until it finalizes a structured review, and {@link ReviewPublisher} renders and posts that
 * stored record. Nothing is published from model prose, so the comment is reproducible from the
 * database and the formal decision is computed from persisted findings.</p>
 *
 * <p>Curated lessons reach the run only through the explicit {@link AgentReviewLessons} argument;
 * a run whose lessons are revoked before publication is cancelled, not published.</p>
 */
@Slf4j
public class AgentReviewService {

    /**
     * Operator-configured severity thresholds for the deterministic formal review decision. A
     * {@code null} value means that severity is ignored.
     */
    public record SeverityThresholds(Integer blocker, Integer medium, Integer low) {
    }

    /** Distinguishes a posted review or clarification from a no-op and a failed attempt. */
    public enum ReviewResult {
        POSTED,
        NO_DIFF,
        /**
         * The review was generated and stored but deliberately not posted — the run was cancelled, the
         * review had already been published or an earlier delivery is unresolved. Distinguishing this from {@link #FAILED} keeps a
         * correct suppression from looking like a broken workflow run. A head that moved during the
         * review cancels the run instead ({@link HeadMovedException}).
         */
        SUPPRESSED,
        FAILED
    }

    private final Bot bot;
    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    private final ReviewPublisher publisher;
    private final ReviewCommentProperties commentProperties;
    private final AgentReviewExecution execution;

    public AgentReviewService(AgentReviewContext context,
                              AgentSessionService sessionService,
                              ToolExecutionService toolExecutionService,
                              ToolCatalog toolCatalog,
                              WorkspaceService workspaceService,
                              AgentConfigProperties agentConfig,
                              McpOrchestrationService mcpOrchestrationService,
                              Bot bot,
                              EventHookPublisher eventHookPublisher,
                              PythonExecutionService pythonExecution,
                              StructuredReviewService reviewService,
                              ReviewSubmissionToolExecutor submissionExecutor,
                              ReviewSnapshotService snapshotService,
                              ReviewLookupToolExecutor reviewLookup,
                              ReviewCommentProperties commentProperties,
                              ReviewPublisher publisher,
                              AgentReviewLessons lessons) {
        this.bot = bot;
        this.repositoryPlatform = context.repositoryPlatform();
        this.repositoryClient = repositoryPlatform.getClient();
        this.publisher = publisher;
        this.commentProperties = commentProperties;
        this.execution = new AgentReviewExecution(context, sessionService, toolExecutionService,
                toolCatalog, workspaceService, agentConfig, mcpOrchestrationService, bot,
                reviewService, submissionExecutor, snapshotService, reviewLookup,
                pythonExecution, lessons);
    }

    /**
     * Runs an agentic review for the PR described by {@code payload} and publishes the review the
     * model recorded through the review tools.
     *
     * @param enableFormalDecision  when true, the operator's criteria are added to the prompt and a
     *                              formal review action is computed from the persisted severity
     *                              totals
     * @param inlineComments        what to post on the changed lines
     * @param enableProgressComments whether to create and update a pull-request progress comment
     * @return whether a review was posted, no diff was available, or the review failed
     * @throws HeadMovedException when commits were pushed while the review ran: the review is stored
     *                            but not posted, and the pull request gets a notice instead
     */
    public ReviewResult reviewPullRequest(WebhookPayload payload,
                                         boolean enableFormalDecision,
                                         InlineCommentMode inlineComments,
                                         SeverityThresholds severityThresholds,
                                         Long runId,
                                         Consumer<AgentRunContext.ToolCallRecord> toolCallConsumer,
                                         boolean enableProgressComments,
                                         AgentReviewLearningSettings learningSettings) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getPullRequest().getNumber();
        // A finalized review hands its progress comment over: only publication decides whether the
        // run completed or was cancelled.
        ReviewProgress progress = null;
        ReviewProgress.Status progressEnd = ReviewProgress.Status.FAILED;
        try {
            AgentReviewExecution.Result result = execution.review(payload,
                    new AgentReviewExecution.Options(enableFormalDecision,
                            enableProgressComments, runId, toolCallConsumer,
                            learningSettings == null
                                    ? AgentReviewLearningSettings.DISABLED : learningSettings));
            progress = result.progress();
            Completion completion = switch (result.outcome()) {
                case NO_DIFF -> new Completion(ReviewResult.NO_DIFF, ReviewProgress.Status.COMPLETED);
                case FAILED -> new Completion(ReviewResult.FAILED, ReviewProgress.Status.FAILED);
                case FINALIZED -> publish(owner, repo, prNumber, result,
                        enableFormalDecision, inlineComments, severityThresholds, learningSettings);
            };
            if (result.guidance() != null) {
                // Suppressed right before publication: the run ends cancelled, like one revoked
                // between rounds. The finalized review stays stored.
                result.guidance().revokedReason().ifPresent(reason -> {
                    throw new GuidanceRevokedException("Agentic review " + result.reference()
                            + " was not published: " + reason, reason);
                });
            }
            progressEnd = completion.progress();
            return completion.result();
        } catch (WorkflowCancelledException e) {
            progressEnd = ReviewProgress.Status.CANCELLED;
            throw e;
        } catch (Exception e) {
            log.error("Agentic review failed for PR #{} in {}/{}: {}", prNumber, owner, repo,
                    e.getMessage(), e);
            postErrorComment(owner, repo, prNumber, "review.agent.stage.agenticReview",
                    "review.error.reviewFailed", e);
            return ReviewResult.FAILED;
        } finally {
            if (progress != null) {
                progress.finish(progressEnd);
            }
        }
    }

    /**
     * How a review run ended: the result for the workflow and the state its progress comment shows.
     * A review that was not posted is only reported as cancelled when the run itself was cancelled;
     * one already on the pull request or blocked by an unresolved delivery completed.
     */
    private record Completion(ReviewResult result, ReviewProgress.Status progress) {
    }

    private Completion publish(String owner, String repo, Long prNumber,
                               AgentReviewExecution.Result result, boolean enableFormalDecision,
                               InlineCommentMode inlineComments,
                               SeverityThresholds thresholds,
                               AgentReviewLearningSettings learningSettings) {
        try {
            ReviewPublisher.Publication publication = publisher.publish(
                    new ReviewPublisher.PublicationRequest(
                            repositoryClient, bot, owner, repo, prNumber, result.reference(),
                             enableFormalDecision, thresholds, linkStyle(owner, repo, result.reviewedHeadSha()),
                             providerName(), "pull_request_review", result.reviewedHeadSha(),
                            () -> currentHeadSha(owner, repo, prNumber),
                            () -> Thread.currentThread().isInterrupted()
                                    || (result.guidance() != null
                                    && result.guidance().recheck().isPresent()),
                            learningSettings.feedbackEnabled()
                                    ? FeedbackHint.forReview(
                                            mention(owner), result.reference(), bot.getLanguage())
                                    : null,
                            inlineComments));
            return switch (publication.outcome()) {
                case PUBLISHED -> new Completion(ReviewResult.POSTED, ReviewProgress.Status.COMPLETED);
                case CANCELLED -> {
                    log.warn("Agentic review {} was not published: {}", result.reference(),
                            publication.reason());
                    yield new Completion(ReviewResult.SUPPRESSED, ReviewProgress.Status.CANCELLED);
                }
                case SUPPRESSED, UNRESOLVED -> {
                    log.warn("Agentic review {} was not published: {}", result.reference(),
                            publication.reason());
                    yield new Completion(ReviewResult.SUPPRESSED, ReviewProgress.Status.COMPLETED);
                }
                case HEAD_MOVED -> {
                    log.warn("Agentic review {} was not published: {}", result.reference(),
                            publication.reason());
                    postHeadMovedNotice(owner, repo, prNumber, result.reviewedHeadSha(),
                            publication.currentHeadSha());
                    throw new HeadMovedException("Agentic review " + result.reference()
                            + " was not published: " + publication.reason());
                }
                case ALREADY_PUBLISHED -> {
                    log.info("Agentic review {} was not published again: {}", result.reference(),
                            publication.reason());
                    yield new Completion(ReviewResult.SUPPRESSED, ReviewProgress.Status.COMPLETED);
                }
            };
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (Exception e) {
            log.error("Publishing agentic review {} failed for PR #{} in {}/{}: {}",
                    result.reference(), prNumber, owner, repo, e.getMessage(), e);
            postErrorComment(owner, repo, prNumber, "review.agent.stage.agenticReview",
                    "review.error.publicationFailed", e);
            return new Completion(ReviewResult.FAILED, ReviewProgress.Status.FAILED);
        }
    }

    /**
     * Source links for the published comment, when the provider addresses a line anchor. A missing
     * head sha or an unsupported provider degrades to plain paths, never to a guessed URL.
     */
    private ReviewLinkStyle linkStyle(String owner, String repo, String reviewedHeadSha) {
        return ReviewLinkStyles.forProvider(
                bot.getGitIntegration() != null ? bot.getGitIntegration().getProviderType() : null,
                repositoryPlatform, owner, repo, reviewedHeadSha);
    }

    /**
     * The alias of the account the bot's token authenticates as, or {@code null} when that account
     * cannot be resolved; the feedback hint then goes without a mention.
     */
    private String mention(String owner) {
        try {
            return new BotIdentity(repositoryPlatform.getUser(owner)).alias();
        } catch (IllegalStateException e) {
            log.debug("Bot account unavailable for the feedback hint: {}", e.getMessage());
            return null;
        }
    }

    private String providerName() {
        return bot.getGitIntegration() != null
                ? bot.getGitIntegration().getProviderType().name() : "UNKNOWN";
    }

    /**
     * The pull request's current head, asked of the provider right before publication. An
     * unreadable answer means "cannot verify", not "changed": the publication then proceeds, because
     * refusing every review on a flaky API call would be worse.
     */
    private String currentHeadSha(String owner, String repo, Long prNumber) {
        return PrPayloadHydrator.resolveHeadSha(repositoryClient, owner, repo,
                prNumber == null ? 0 : prNumber);
    }

    /** A clarification without learned guidance. */
    public ReviewResult answerClarification(WebhookPayload payload, String userQuestion,
                                           boolean enableProgressComments) {
        return answerClarification(payload, userQuestion, enableProgressComments,
                AgentReviewLearningSettings.DISABLED);
    }

    /**
     * Answers a clarification question about a previously-reviewed PR. Formal review decisions are
     * not applicable, and the answer cannot modify the published review. Lessons valid right now are
     * selected afresh for the answer when the settings use them.
     */
    public ReviewResult answerClarification(WebhookPayload payload, String userQuestion,
                                           boolean enableProgressComments,
                                           AgentReviewLearningSettings learningSettings) {
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        Long prNumber = payload.getPullRequest().getNumber();
        log.info("Answering clarification for PR #{} in {}/{}: {}", prNumber, owner, repo,
                userQuestion.length() > 120 ? userQuestion.substring(0, 117) + "..." : userQuestion);
        try {
            AgentReviewExecution.Answer answer = execution.answerClarification(payload, userQuestion,
                    enableProgressComments,
                    learningSettings == null ? AgentReviewLearningSettings.DISABLED : learningSettings);
            if (answer.outcome() == AgentReviewExecution.AnswerOutcome.NO_DIFF) {
                return ReviewResult.NO_DIFF;
            }
            if (answer.outcome() == AgentReviewExecution.AnswerOutcome.FAILED
                    || answer.text() == null || answer.text().isBlank()) {
                log.warn("Clarification for PR #{} produced no answer", prNumber);
                return ReviewResult.FAILED;
            }
            repositoryClient.postPullRequestComment(owner, repo, prNumber,
                    formatClarification(answer.text()));
            log.info("Clarification answered for PR #{} in {}/{}", prNumber, owner, repo);
            return ReviewResult.POSTED;
        } catch (GuidanceRevokedException e) {
            // The answer is withheld like a review would be, but a question is not review evidence:
            // the person who asked is told why nothing came and that asking again will work.
            log.warn("Clarification for PR #{} in {}/{} withheld: {}", prNumber, owner, repo,
                    e.reason());
            postNotice(owner, repo, prNumber, "review.agent.stage.clarification",
                    text("review.notice.clarificationWithheld",
                            TextSupport.abbreviate(TextSupport.nullToEmpty(e.reason()), 300)));
            throw e;
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (Exception e) {
            log.error("Clarification failed for PR #{} in {}/{}: {}", prNumber, owner, repo,
                    e.getMessage(), e);
            postErrorComment(owner, repo, prNumber, "review.agent.stage.clarification",
                    "review.error.clarificationFailed", e);
            return ReviewResult.FAILED;
        }
    }

    private String formatClarification(String answer) {
        String heading = "## 🤖 " + text("review.followUp.title") + "\n\n";
        String footer = commentProperties.getClarificationFooter();
        if (footer == null || footer.isBlank()) {
            return heading + answer;
        }
        return heading + answer + "\n\n---\n\n" + footer.strip();
    }

    /** A fixed text in the bot's response language (#687); English when it has none. */
    private String text(String key, Object... args) {
        return BotLanguages.text(bot == null ? null : bot.getLanguage(), key, args);
    }

    /**
     * Tells the pull request why no review comes. Posted as a review comment, so a pending review
     * request for the bot is answered and the platform stops showing the review as outstanding. A
     * failure to post it is logged only: the run is cancelled either way.
     */
    private void postHeadMovedNotice(String owner, String repo, Long prNumber, String reviewedHead,
                                     String currentHead) {
        String body = "ℹ️ **" + text("review.agent.heading", text("review.agent.stage.agenticReview"))
                + "**: " + text("review.notice.headMoved", shortSha(reviewedHead), shortSha(currentHead));
        try {
            repositoryClient.postReviewComment(owner, repo, prNumber, body);
        } catch (RuntimeException postError) {
            log.warn("Failed to post the head-moved notice on PR #{} in {}/{}: {}",
                    prNumber, owner, repo, postError.getMessage());
        }
    }

    private static String shortSha(String sha) {
        String value = TextSupport.nullToEmpty(sha);
        return value.length() > 12 ? value.substring(0, 12) : value;
    }

    /** A plain one-line notice on the pull request; a failure to post it is logged only. */
    private void postNotice(String owner, String repo, Long prNumber, String stageKey,
                            String message) {
        if (owner == null || repo == null || prNumber == null) {
            return;
        }
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber,
                    "ℹ️ **" + text("review.agent.heading", text(stageKey)) + "**: " + message);
        } catch (RuntimeException postError) {
            log.warn("Failed to post notice on PR #{} in {}/{}: {}",
                    prNumber, owner, repo, postError.getMessage());
        }
    }

    /**
     * @param stageKey   message key of the stage named in the heading
     * @param messageKey message key of the explanation for the reader
     */
    private void postErrorComment(String owner, String repo, Long prNumber,
                                  String stageKey, String messageKey, Throwable error) {
        if (owner == null || repo == null || prNumber == null) {
            return;
        }
        String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        String body = String.format("""
                ⚠️ **%s**: %s

                %s
                ```
                %s
                ```

                _%s_
                """, text("review.agent.heading", text(stageKey)), text(messageKey),
                text("review.error.details"),
                TextSupport.abbreviate(TextSupport.nullToEmpty(reason), 1500),
                text("review.error.checkLogs"));
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException postError) {
            log.warn("Failed to post error comment on PR #{} in {}/{}: {}",
                    prNumber, owner, repo, postError.getMessage());
        }
    }
}
