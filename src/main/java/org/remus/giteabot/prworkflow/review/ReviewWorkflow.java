package org.remus.giteabot.prworkflow.review;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.ReviewChunkingProperties;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrWorkflow;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowParamField;
import org.remus.giteabot.prworkflow.model.WorkflowParamsSchema;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Unified {@link PrWorkflow} for all PR review interactions — both the
 * automated diff review on PR open/update and the conversational follow-ups
 * (bot commands, inline review comments, review submissions, PR closed).
 *
 * <p>Dispatched by {@link org.remus.giteabot.prworkflow.PrWorkflowOrchestrator}
 * with a {@link PrWorkflowContext#hint(String) hint} keyed by
 * {@value #HINT_REVIEW_ACTION} that selects the handler:</p>
 *
 * <ul>
 *     <li>{@value #ACTION_REVIEW} (default) — automated PR diff review</li>
 *     <li>{@value #ACTION_BOT_COMMAND} — conversational @-mention response</li>
 *     <li>{@value #ACTION_INLINE_COMMENT} — inline review comment response</li>
 *     <li>{@value #ACTION_REVIEW_SUBMITTED} — process pending review comments</li>
 *     <li>{@value #ACTION_PR_CLOSED} — clean up review session</li>
 * </ul>
 *
 * <p>Always registered as the {@code "review"} workflow and enabled by
 * default for every bot.</p>
 */
@Slf4j
@Component
public class ReviewWorkflow implements PrWorkflow {

    /** Public, stable identifier referenced by config rows and metrics tags. */
    public static final String KEY = "review";

    /** Hint key for selecting the review action. */
    public static final String HINT_REVIEW_ACTION = "review.action";

    /** Action constants for {@link #HINT_REVIEW_ACTION}. */
    public static final String ACTION_REVIEW = "review";
    public static final String ACTION_BOT_COMMAND = "botCommand";
    public static final String ACTION_INLINE_COMMENT = "inlineComment";
    public static final String ACTION_REVIEW_SUBMITTED = "reviewSubmitted";
    public static final String ACTION_PR_CLOSED = "prClosed";

    private final CodeReviewServiceFactory codeReviewServiceFactory;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final WorkflowSelectionService selectionService;
    private final ReviewChunkingProperties chunkingProperties;

    public ReviewWorkflow(CodeReviewServiceFactory codeReviewServiceFactory,
                          RepositoryPlatformFactory repositoryPlatformFactory,
                          @Lazy WorkflowSelectionService selectionService,
                          ReviewChunkingProperties chunkingProperties) {
        this.codeReviewServiceFactory = codeReviewServiceFactory;
        this.repositoryPlatformFactory = repositoryPlatformFactory;
        this.selectionService = selectionService;
        this.chunkingProperties = chunkingProperties;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String displayName() {
        return "PR Review";
    }

    @Override
    public String description() {
        return "Posts an AI code review as a single PR comment whenever a pull request is opened "
                + "or updated, responds to @-mentions and inline review comments with conversational "
                + "follow-ups, and optionally approves or requests changes after each review.";
    }

    @Override
    public WorkflowParamsSchema paramsSchema() {
        return WorkflowParamsSchema.of(
                new WorkflowParamField(ReviewParam.MAX_DIFF_CHARS_PER_CHUNK,
                        "Max diff chars per chunk",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(chunkingProperties.getMaxDiffCharsPerChunk()),
                        "Maximum characters per diff chunk before splitting. The full PR diff is "
                                + "split into chunks of this size for review."),
                new WorkflowParamField(ReviewParam.MAX_DIFF_CHUNKS,
                        "Max diff chunks",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(chunkingProperties.getMaxDiffChunks()),
                        "Maximum number of diff chunks to review. Further chunks beyond this limit "
                                + "are skipped."),
                new WorkflowParamField(ReviewParam.RETRY_TRUNCATED_CHUNK_CHARS,
                        "Retry truncated chunk chars",
                        WorkflowParamField.ParamType.INTEGER, false,
                        String.valueOf(chunkingProperties.getRetryTruncatedChunkChars()),
                        "When a chunk is too large for the model's context window (prompt-too-long "
                                + "error), the chunk is truncated to this many characters and retried "
                                + "once."),
                new WorkflowParamField(ReviewParam.EXCLUDED_FILE_PATTERNS,
                        "Excluded file patterns",
                        WorkflowParamField.ParamType.TEXT, false,
                        "",
                        "Comma-separated glob or filename patterns for files to exclude from the "
                                + "review diff (e.g. *.lock, *.min.js, package-lock.json, **/generated/**). "
                                + "Matching file sections are stripped before the diff is sent to the AI, "
                                + "reducing token usage and noise. Leave blank to review all files."),
                new WorkflowParamField(ReviewParam.POST_REVIEW_ACTION,
                        "Post-review action",
                        false,
                        PostReviewAction.NONE.name(),
                        "Formal review state the bot submits after every review it posts, whatever "
                                + "the review says. Supported by GitHub, Gitea, GitLab and Azure DevOps.",
                        List.of(new WorkflowParamField.EnumOption(PostReviewAction.NONE.name(), "None",
                                        "Only the review comment is posted (default)."),
                                new WorkflowParamField.EnumOption(PostReviewAction.APPROVE.name(), "Approve",
                                        "Approve the pull request after every review."),
                                new WorkflowParamField.EnumOption(PostReviewAction.REQUEST_CHANGES.name(),
                                        "Request changes",
                                        "Request changes on the pull request after every review."))));
    }

    @Override
    public PrWorkflowCategory category() {
        return PrWorkflowCategory.REVIEW;
    }

    @Override
    public WorkflowResult run(PrWorkflowContext context) {
        String action = context.hint(HINT_REVIEW_ACTION);
        if (action == null || action.isEmpty()) {
            action = ACTION_REVIEW;
        }

        // Resolve chunking params once — all handlers pass the same values
        // to the factory so every CodeReviewService has consistent configuration.
        Bot bot = context.bot();
        Map<String, Object> params = resolveWorkflowParams(bot);
        int maxDiffCharsPerChunk = ReviewParam.MAX_DIFF_CHARS_PER_CHUNK.readInt(params,
                chunkingProperties.getMaxDiffCharsPerChunk());
        int maxDiffChunks = ReviewParam.MAX_DIFF_CHUNKS.readInt(params, chunkingProperties.getMaxDiffChunks());
        int retryTruncatedChunkChars = ReviewParam.RETRY_TRUNCATED_CHUNK_CHARS.readInt(params,
                chunkingProperties.getRetryTruncatedChunkChars());
        String excludedFilePatterns = strParam(params, ReviewParam.EXCLUDED_FILE_PATTERNS, "");
        PostReviewAction postReviewAction = ReviewParam.POST_REVIEW_ACTION.readEnum(params,
                PostReviewAction.class, PostReviewAction.NONE);

        return switch (action) {
            case ACTION_REVIEW -> doReview(context, maxDiffCharsPerChunk, maxDiffChunks,
                    retryTruncatedChunkChars, excludedFilePatterns, postReviewAction);
            case ACTION_BOT_COMMAND -> doBotCommand(context, maxDiffCharsPerChunk, maxDiffChunks,
                    retryTruncatedChunkChars, excludedFilePatterns);
            case ACTION_INLINE_COMMENT -> doInlineComment(context, maxDiffCharsPerChunk, maxDiffChunks,
                    retryTruncatedChunkChars, excludedFilePatterns);
            case ACTION_REVIEW_SUBMITTED -> doReviewSubmitted(context, maxDiffCharsPerChunk, maxDiffChunks,
                    retryTruncatedChunkChars, excludedFilePatterns);
            case ACTION_PR_CLOSED -> doPrClosed(context, maxDiffCharsPerChunk, maxDiffChunks,
                    retryTruncatedChunkChars, excludedFilePatterns);
            default -> WorkflowResult.skipped("Unknown review action: " + action);
        };
    }

    private Map<String, Object> resolveWorkflowParams(Bot bot) {
        if (bot.getWorkflowConfiguration() == null) {
            return Map.of();
        }
        return selectionService.resolveParams(bot.getWorkflowConfiguration().getId(), KEY);
    }

    /** Automated PR diff review on open/update. */
    private WorkflowResult doReview(PrWorkflowContext context,
                                    int maxDiffCharsPerChunk, int maxDiffChunks,
                                    int retryTruncatedChunkChars, String excludedFilePatterns,
                                    PostReviewAction postReviewAction) {
        Bot bot = context.bot();
        WebhookPayload payload = context.payload();
        RepositoryApiClient repositoryClient = repositoryPlatformFactory.getApiClient(bot.getGitIntegration());

        context.requireActive("before invoking CodeReviewService.reviewPullRequest");

        boolean reviewed = codeReviewServiceFactory.create(bot, repositoryClient,
                        maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars, excludedFilePatterns)
                .reviewPullRequest(payload, null, postReviewAction);

        context.appendStep("review", !reviewed ? "Skipped — no diff or no eligible content"
                : postReviewAction == PostReviewAction.NONE ? "Posted review comment for PR"
                : "Posted review for PR with post-review action " + postReviewAction);

        return reviewed
                ? WorkflowResult.success("Review posted")
                : WorkflowResult.skipped("No diff or no eligible content");
    }

    /** Conversational bot command (@-mention in PR comment). */
    private WorkflowResult doBotCommand(PrWorkflowContext context,
                                        int maxDiffCharsPerChunk, int maxDiffChunks,
                                        int retryTruncatedChunkChars, String excludedFilePatterns) {
        CodeReviewService service = codeReviewServiceFactory.create(context.bot(),
                repositoryPlatformFactory.getApiClient(context.bot().getGitIntegration()),
                maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars, excludedFilePatterns);
        service.handleBotCommand(context.payload(), null);
        return WorkflowResult.success("Bot command handled");
    }

    /** Inline review comment response. */
    private WorkflowResult doInlineComment(PrWorkflowContext context,
                                           int maxDiffCharsPerChunk, int maxDiffChunks,
                                           int retryTruncatedChunkChars, String excludedFilePatterns) {
        CodeReviewService service = codeReviewServiceFactory.create(context.bot(),
                repositoryPlatformFactory.getApiClient(context.bot().getGitIntegration()),
                maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars, excludedFilePatterns);
        service.handleInlineComment(context.payload(), null);
        return WorkflowResult.success("Inline comment handled");
    }

    /** Review submitted event — processes pending review comments mentioning the bot. */
    private WorkflowResult doReviewSubmitted(PrWorkflowContext context,
                                             int maxDiffCharsPerChunk, int maxDiffChunks,
                                             int retryTruncatedChunkChars, String excludedFilePatterns) {
        CodeReviewService service = codeReviewServiceFactory.create(context.bot(),
                repositoryPlatformFactory.getApiClient(context.bot().getGitIntegration()),
                maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars, excludedFilePatterns);
        service.handleReviewSubmitted(context.payload(), null);
        return WorkflowResult.success("Review submitted handled");
    }

    /** PR closed — cleans up the review session. */
    private WorkflowResult doPrClosed(PrWorkflowContext context,
                                      int maxDiffCharsPerChunk, int maxDiffChunks,
                                      int retryTruncatedChunkChars, String excludedFilePatterns) {
        CodeReviewService service = codeReviewServiceFactory.create(context.bot(),
                repositoryPlatformFactory.getApiClient(context.bot().getGitIntegration()),
                maxDiffCharsPerChunk, maxDiffChunks, retryTruncatedChunkChars, excludedFilePatterns);
        service.handlePrClosed(context.payload());
        return WorkflowResult.success("PR closed handled");
    }

    private static String strParam(Map<String, Object> params, ReviewParam name, String fallback) {
        Object raw = params.get(name.key());
        if (raw instanceof String s && !s.isBlank()) {
            return s;
        }
        return fallback;
    }
}
