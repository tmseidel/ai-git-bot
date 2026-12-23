package org.remus.giteabot.issueworkflow;

import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.ai.TestAuditRuns;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.BotService;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.AiRetryContext;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.eventhook.model.EventHookEventType;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.notification.RunCancellationNotices;
import org.remus.giteabot.notification.WorkflowRetryNotices;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.admin.TestBots.withIntegrations;

@ExtendWith(MockitoExtension.class)
class IssueWorkflowOrchestratorTest {

    @Mock private WorkflowSelectionService workflowSelectionService;
    @Mock private BotService botService;
    @Mock private EventHookPublisher eventHookPublisher;
    @Mock private WorkflowRetryNotices retryNotices;
    @Mock private RunCancellationNotices cancellationNotices;
    @Mock private CommentAcknowledgement commentAcknowledgement;
    @Mock private AiUsageService aiUsageService;

    private IssueWorkflowOrchestrator orchestrator;
    private RecordingWorkflow recording;
    private Bot bot;

    /** Fake workflow that records the contexts it was called with. */
    private static class RecordingWorkflow implements IssueWorkflow {
        final List<IssueWorkflowContext> assigned = new ArrayList<>();
        final List<IssueWorkflowContext> comments = new ArrayList<>();
        RuntimeException failOnAssigned;

        @Override public String key() { return "issue-x"; }
        @Override public String displayName() { return "X"; }

        @Override
        public void onIssueAssigned(IssueWorkflowContext context) {
            assigned.add(context);
            if (failOnAssigned != null) {
                throw failOnAssigned;
            }
        }

        @Override
        public void onIssueComment(IssueWorkflowContext context) {
            comments.add(context);
        }
    }

    private IssueWorkflowOrchestrator newOrchestrator(IssueWorkflow workflow, AiIntegrationConcurrencyLimiter limiter) {
        return new IssueWorkflowOrchestrator(new IssueWorkflowRegistry(List.of(workflow)),
                workflowSelectionService, botService, eventHookPublisher,
                retryNotices, commentAcknowledgement, limiter, aiUsageService, cancellationNotices);
    }

    @BeforeEach
    void setUp() {
        recording = new RecordingWorkflow();
        lenient().when(aiUsageService.openRun(any(), any()))
                .thenAnswer(inv -> TestAuditRuns.openUnstored(inv.getArgument(0), inv.getArgument(1)));
        orchestrator = newOrchestrator(recording, new AiIntegrationConcurrencyLimiter(aiUsageService));
        bot = new Bot();
        withIntegrations(bot);
        bot.setName("test-bot");
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(5L);
        configuration.setName("issue-cfg");
        bot.setIssueWorkflowConfiguration(configuration);
        lenient().when(workflowSelectionService.enabledWorkflowKeys(5L))
                .thenReturn(List.of("issue-x"));
        lenient().when(workflowSelectionService.resolveParams(5L, "issue-x"))
                .thenReturn(Map.of("k", "v"));
    }

    @Test
    void runAssigned_doesNotReportACancelledWaitAsAFailure() throws Exception {
        AiIntegration integration = new AiIntegration();
        integration.setId(3L);
        integration.setParallelWorkerLimit(1);
        bot.setAiIntegration(integration);
        AiIntegrationConcurrencyLimiter limiter = new AiIntegrationConcurrencyLimiter(aiUsageService);
        IssueWorkflowOrchestrator limitedOrchestrator = newOrchestrator(recording, limiter);

        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> limiter.runWithPermit(integration, () -> {
            holding.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }));
        holder.start();
        assertTrue(holding.await(5, TimeUnit.SECONDS), "the first job must hold the only slot");

        Thread waiting = new Thread(() -> limitedOrchestrator.runAssigned(bot, issuePayload()));
        waiting.start();
        Thread.sleep(150);
        waiting.interrupt();
        waiting.join(5000);
        assertFalse(waiting.isAlive());

        release.countDown();
        holder.join(5000);
        assertFalse(holder.isAlive(), "the slot holder must have finished");

        // A cancelled wait is not a workflow failure: the workflow never ran, no
        // STARTED/FAILED event went out and no error is recorded against the bot.
        assertEquals(0, recording.assigned.size(), "the workflow must not run without a slot");
        verify(botService, never()).recordError(any(), any());
        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    @AfterEach
    void clearRetryContext() {
        AiRetryContext.clear();
    }

    private static WebhookPayload issuePayload() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("Test");
        repository.setOwner(owner);
        payload.setRepository(repository);
        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(12L);
        issue.setTitle("Vague issue");
        payload.setIssue(issue);
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(77L));
        payload.setComment(comment);
        return payload;
    }

    @Test
    void runAssigned_invokesWorkflowWithContext_andPublishesStartedThenCompleted() {
        WebhookPayload payload = issuePayload();

        orchestrator.runAssigned(bot, payload);

        assertEquals(1, recording.assigned.size());
        IssueWorkflowContext context = recording.assigned.getFirst();
        assertSame(bot, context.bot());
        assertSame(payload, context.payload());
        assertEquals("v", context.params().get("k"));

        var order = inOrder(eventHookPublisher);
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_STARTED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> Long.valueOf(12L).equals(data.get("issueNumber"))
                        && "Vague issue".equals(data.get("issueTitle"))));
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> !data.containsKey("error")));
    }

    @Test
    void runAssigned_workflowThrows_recordsErrorAndPublishesFailed() {
        recording.failOnAssigned = new RuntimeException("boom");
        WebhookPayload payload = issuePayload();

        orchestrator.runAssigned(bot, payload);

        verify(botService).recordError(bot, "boom");
        verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_FAILED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> "boom".equals(data.get("error"))));
        verify(eventHookPublisher, never()).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                any(), any(), any(), any(), any(), anyMap());
    }

    /** Stop agent (#764): an operator's cancellation is no failure, and the issue gets a short note. */
    @Test
    void runAssigned_cancelledByAnOperator_postsTheNoteAndRecordsNoFailure() {
        recording.failOnAssigned = new WorkflowRunCancelledException(9L);

        orchestrator.runAssigned(bot, issuePayload());

        verify(cancellationNotices).postForIssue(bot, "issue-x", "Test", "my-repo", 12L);
        verify(botService, never()).recordError(any(), any());
        verify(eventHookPublisher, never()).publish(eq(EventHookEventType.ISSUE_ASSIGNMENT_FAILED),
                any(), any(), any(), any(), any(), anyMap());
        verify(eventHookPublisher, never()).publish(eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    void runComment_cancelledByAnOperator_postsTheNoteAndRecordsNoFailure() {
        RecordingWorkflow cancelled = new RecordingWorkflow() {
            @Override public void onIssueComment(IssueWorkflowContext context) {
                throw new WorkflowRunCancelledException(9L);
            }
        };
        orchestrator = newOrchestrator(cancelled, new AiIntegrationConcurrencyLimiter(aiUsageService));

        orchestrator.runComment(bot, issuePayload());

        verify(cancellationNotices).postForIssue(bot, "issue-x", "Test", "my-repo", 12L);
        verify(botService, never()).recordError(any(), any());
    }

    /** Another cancellation (shutdown, superseded) posts no operator note. */
    @Test
    void runAssigned_cancelledOtherwise_postsNoNote() {
        recording.failOnAssigned = new WorkflowCancelledException("shutting down");

        orchestrator.runAssigned(bot, issuePayload());

        verify(cancellationNotices, never()).postForIssue(any(), any(), any(), any(), any());
    }

    @Test
    void runAssignedAndRunComment_openEachRunThroughTheAuditRecorder() {
        orchestrator.runAssigned(bot, issuePayload());
        orchestrator.runComment(bot, issuePayload());

        verify(aiUsageService, times(2)).openRun(eq("issue-x"), any());
    }

    @Test
    void runAssigned_nullConfiguration_isSilentNoOp() {
        bot.setIssueWorkflowConfiguration(null);

        orchestrator.runAssigned(bot, issuePayload());

        assertEquals(0, recording.assigned.size());
        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    void runAssigned_emptyKeys_isSilentNoOp() {
        when(workflowSelectionService.enabledWorkflowKeys(5L)).thenReturn(List.of());

        orchestrator.runAssigned(bot, issuePayload());

        assertEquals(0, recording.assigned.size());
    }

    @Test
    void runAssigned_unregisteredKey_isSkipped() {
        when(workflowSelectionService.enabledWorkflowKeys(5L))
                .thenReturn(List.of("issue-ghost"));

        orchestrator.runAssigned(bot, issuePayload());

        assertEquals(0, recording.assigned.size());
    }

    @Test
    void runComment_invokesWorkflow_andPublishesNoEvents() {
        WebhookPayload payload = issuePayload();

        orchestrator.runComment(bot, payload);

        assertEquals(1, recording.comments.size());
        assertSame(bot, recording.comments.getFirst().bot());
        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    void runComment_acknowledgesTheTriggeringComment() {
        WebhookPayload payload = issuePayload();

        orchestrator.runComment(bot, payload);

        verify(commentAcknowledgement).acknowledge(bot, payload);
    }

    /** A workflow that ignores comments, like issue triage. */
    private static class CommentIgnoringWorkflow extends RecordingWorkflow {
        @Override public String key() { return "issue-y"; }
        @Override public boolean handlesComments() { return false; }
    }

    @Test
    void runComment_skipsWorkflowsThatIgnoreComments() {
        CommentIgnoringWorkflow ignoring = new CommentIgnoringWorkflow();
        orchestrator = new IssueWorkflowOrchestrator(new IssueWorkflowRegistry(List.of(recording, ignoring)),
                workflowSelectionService, botService, eventHookPublisher, retryNotices, commentAcknowledgement,
                new AiIntegrationConcurrencyLimiter(aiUsageService), aiUsageService, cancellationNotices);
        when(workflowSelectionService.enabledWorkflowKeys(5L)).thenReturn(List.of("issue-x", "issue-y"));
        WebhookPayload payload = issuePayload();

        orchestrator.runComment(bot, payload);

        assertEquals(1, recording.comments.size());
        assertTrue(ignoring.comments.isEmpty(), "a workflow that ignores comments must not run for one");
        verify(aiUsageService).openRun(eq("issue-x"), any());
        verify(aiUsageService, never()).openRun(eq("issue-y"), any());
        verify(commentAcknowledgement).acknowledge(bot, payload);
    }

    @Test
    void runComment_onlyWorkflowsThatIgnoreComments_noRunAndNoAcknowledgement() {
        CommentIgnoringWorkflow ignoring = new CommentIgnoringWorkflow();
        orchestrator = newOrchestrator(ignoring, new AiIntegrationConcurrencyLimiter(aiUsageService));
        when(workflowSelectionService.enabledWorkflowKeys(5L)).thenReturn(List.of("issue-y"));

        orchestrator.runComment(bot, issuePayload());

        assertTrue(ignoring.comments.isEmpty());
        verify(aiUsageService, never()).openRun(any(), any());
        verify(commentAcknowledgement, never()).acknowledge(any(), any());
    }

    @Test
    void runAssigned_stillRunsWorkflowsThatIgnoreComments() {
        CommentIgnoringWorkflow ignoring = new CommentIgnoringWorkflow();
        orchestrator = newOrchestrator(ignoring, new AiIntegrationConcurrencyLimiter(aiUsageService));
        when(workflowSelectionService.enabledWorkflowKeys(5L)).thenReturn(List.of("issue-y"));

        orchestrator.runAssigned(bot, issuePayload());

        assertEquals(1, ignoring.assigned.size());
        verify(aiUsageService).openRun(eq("issue-y"), any());
    }

    @Test
    void runComment_noWorkflowsResolved_noAcknowledgement() {
        when(workflowSelectionService.enabledWorkflowKeys(5L)).thenReturn(List.of());

        orchestrator.runComment(bot, issuePayload());

        verify(commentAcknowledgement, never()).acknowledge(any(), any());
    }

    @Test
    void runComment_workflowThrows_recordsErrorOnly() {
        RecordingWorkflow failing = new RecordingWorkflow() {
            @Override public void onIssueComment(IssueWorkflowContext context) {
                throw new RuntimeException("comment boom");
            }
        };
        orchestrator = newOrchestrator(failing, new AiIntegrationConcurrencyLimiter(aiUsageService));

        orchestrator.runComment(bot, issuePayload());

        verify(botService).recordError(bot, "comment boom");
        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    void runComment_pointsRetryNoticesAtTheIssueAndClearsThemAfterwards() {
        doAnswer(invocation -> {
            AiRetryContext.install(new AiRetryContext.Notice("issue-x", body -> { }));
            return null;
        }).when(retryNotices).installForIssue(any(), any(), any(), any(), any());

        orchestrator.runComment(bot, issuePayload());

        verify(retryNotices).installForIssue(bot, "issue-x", "Test", "my-repo", 12L);
        assertNull(AiRetryContext.notice(), "retry-notice context must not leak into the next task");
    }

    @Test
    void runComment_noticeInstallationFailure_stillClearsTheRetryContext() {
        doAnswer(invocation -> {
            AiRetryContext.install(new AiRetryContext.Notice("issue-x", body -> { }));
            throw new IllegalStateException("notice target blew up");
        }).when(retryNotices).installForIssue(any(), any(), any(), any(), any());

        orchestrator.runComment(bot, issuePayload());

        verify(botService).recordError(bot, "notice target blew up");
        assertNull(AiRetryContext.notice(), "retry-notice context must not leak into the next task");
    }

    @Test
    void runAssigned_pointsRetryNoticesAtTheIssue() {
        orchestrator.runAssigned(bot, issuePayload());

        verify(retryNotices).installForIssue(bot, "issue-x", "Test", "my-repo", 12L);
    }

    @Test
    void runAssigned_payloadWithoutIssueIdentity_forwardsIncompleteTarget() {
        WebhookPayload payload = issuePayload();
        payload.setIssue(null);

        orchestrator.runAssigned(bot, payload);

        assertEquals(1, recording.assigned.size());
        verify(retryNotices).installForIssue(bot, "issue-x", "Test", "my-repo", null);
    }
}
