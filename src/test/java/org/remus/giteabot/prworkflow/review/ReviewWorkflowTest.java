package org.remus.giteabot.prworkflow.review;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.ReviewChunkingProperties;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.prworkflow.model.WorkflowResultStatus;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.PostReviewAction;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.event.WebhookPayloads.pullRequestPayload;

/**
 * Verifies that {@link ReviewWorkflow} preserves the legacy behaviour of
 * {@code BotWebhookService#reviewPullRequest(Bot, WebhookPayload)} byte-for-byte:
 * delegate to {@link CodeReviewService}, then forward the
 * {@link org.remus.giteabot.admin.entity.GitIntegration#getPostReviewAction()} if and
 * only if a review was actually posted.
 */
@ExtendWith(MockitoExtension.class)
class ReviewWorkflowTest {

    @Mock private CodeReviewServiceFactory factory;
    @Mock private RepositoryPlatformFactory repositoryPlatformFactory;
    @Mock private WorkflowSelectionService selectionService;
    @Mock private ReviewChunkingProperties chunkingProperties;
    @Mock private RepositoryApiClient repoClient;
    @Mock private CodeReviewService codeReviewService;

    private ReviewWorkflow workflow;

    @BeforeEach
    void setUp() {
        lenient().when(chunkingProperties.getMaxDiffCharsPerChunk()).thenReturn(120_000);
        lenient().when(chunkingProperties.getMaxDiffChunks()).thenReturn(8);
        lenient().when(chunkingProperties.getRetryTruncatedChunkChars()).thenReturn(60_000);

        workflow = new ReviewWorkflow(factory, repositoryPlatformFactory, selectionService, chunkingProperties);
        lenient().when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repoClient);
        lenient().when(factory.create(any(Bot.class), eq(repoClient),
                anyInt(), anyInt(), anyInt(), any())).thenReturn(codeReviewService);
        lenient().when(selectionService.resolveParams(any(), any())).thenReturn(Map.of());
    }

    @Test
    void identifiesAsReviewCategory() {
        assertEquals(ReviewWorkflow.KEY, workflow.key());
        assertEquals("PR Review", workflow.displayName());
        assertEquals(PrWorkflowCategory.REVIEW, workflow.category());
    }

    @Test
    void successWhenCodeReviewServicePostedReview() {
        Bot bot = botWith(PostReviewAction.NONE);
        WebhookPayload payload = pullRequestPayload("acme", "web", 7L);
        when(codeReviewService.reviewPullRequest(eq(payload), eq(null))).thenReturn(true);

        WorkflowResult result = workflow.run(ctx(bot, payload));

        assertEquals(WorkflowResultStatus.SUCCESS, result.status());
        verify(repoClient).postReviewAction(eq("acme"), eq("web"), eq(7L), eq(PostReviewAction.NONE));
    }

    @Test
    void skippedWhenCodeReviewServiceReportedNoReview() {
        Bot bot = botWith(PostReviewAction.APPROVE);
        WebhookPayload payload = pullRequestPayload("acme", "web", 8L);
        when(codeReviewService.reviewPullRequest(eq(payload), eq(null))).thenReturn(false);

        WorkflowResult result = workflow.run(ctx(bot, payload));

        assertEquals(WorkflowResultStatus.SKIPPED, result.status());
        verify(repoClient, never()).postReviewAction(any(), any(), anyLong(), any());
    }

    @Test
    void reviewFailureIsExposedInsteadOfBeingReportedAsSkipped() {
        Bot bot = botWith(PostReviewAction.APPROVE);
        WebhookPayload payload = pullRequestPayload("acme", "web", 9L);
        IllegalStateException aiFailure = new IllegalStateException("All 1 chunk(s) failed during review");
        when(codeReviewService.reviewPullRequest(payload, null)).thenThrow(aiFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> workflow.run(ctx(bot, payload)));

        assertEquals(aiFailure, thrown);
        verify(repoClient, never()).postReviewAction(any(), any(), anyLong(), any());
    }

    @Test
    void botCommandFailureIsExposedInsteadOfReturningSuccess() {
        Bot bot = botWith(PostReviewAction.NONE);
        WebhookPayload payload = pullRequestPayload("acme", "web", 10L);
        IllegalStateException writeFailure = new IllegalStateException("comment write failed");
        doThrow(writeFailure).when(codeReviewService).handleBotCommand(payload, null);
        PrWorkflowContext context = new PrWorkflowContext(
                bot,
                payload,
                1L,
                (name, log) -> { },
                () -> false,
                Map.of(ReviewWorkflow.HINT_REVIEW_ACTION, ReviewWorkflow.ACTION_BOT_COMMAND));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> workflow.run(context));

        assertEquals(writeFailure, thrown);
    }

    private static PrWorkflowContext ctx(Bot bot, WebhookPayload payload) {
        return new PrWorkflowContext(bot, payload, 1L, (name, log) -> { /* no-op */ },
                () -> false /* never cancelled */);
    }

    private static PrWorkflowContext cancelledCtx(Bot bot, WebhookPayload payload) {
        return new PrWorkflowContext(bot, payload, 1L, (name, log) -> { /* no-op */ },
                () -> true /* always cancelled */);
    }

    @Test
    void abortsBeforeInvokingCodeReviewWhenRunSuperseded() {
        Bot bot = botWith(PostReviewAction.APPROVE);
        WebhookPayload payload = pullRequestPayload("acme", "web", 9L);

        assertThrows(WorkflowCancelledException.class,
                () -> workflow.run(cancelledCtx(bot, payload)));

        // CodeReviewService must not even be invoked when the run is already superseded.
        verify(codeReviewService, never()).reviewPullRequest(any(), any());
        verify(repoClient, never()).postReviewAction(any(), any(), anyLong(), any());
    }

    private static Bot botWith(PostReviewAction action) {
        Bot bot = new Bot();
        bot.setId(1L);
        bot.setName("ai_bot");
        org.remus.giteabot.admin.entity.GitIntegration git = new org.remus.giteabot.admin.entity.GitIntegration();
        git.setPostReviewAction(action);
        bot.setGitIntegration(git);
        return bot;
    }
}
