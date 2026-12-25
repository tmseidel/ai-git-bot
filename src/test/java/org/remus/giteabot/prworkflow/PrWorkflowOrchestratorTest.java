package org.remus.giteabot.prworkflow;

import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.aiusage.AiUsageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.AiRetryContext;
import org.remus.giteabot.audit.PrAuditEventService;
import org.remus.giteabot.audit.entity.PrAuditEvent;
import org.remus.giteabot.audit.model.AuditEventType;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.eventhook.model.EventHookEventType;
import org.remus.giteabot.notification.WorkflowRetryNotices;
import org.remus.giteabot.notification.RunCancellationNotices;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowCategory;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.remus.giteabot.prworkflow.model.WorkflowResult;
import org.remus.giteabot.prworkflow.model.WorkflowResultStatus;
import org.remus.giteabot.prworkflow.review.ReviewWorkflow;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.admin.TestBots.withIntegrations;
import static org.remus.giteabot.event.WebhookPayloads.pullRequestPayload;

@ExtendWith(MockitoExtension.class)
class PrWorkflowOrchestratorTest {

    @Mock private PrWorkflowRunService runService;
    @Mock private PrWorkflowMetrics metrics;
    @Mock private PrAuditEventService auditService;
    @Mock private EventHookPublisher eventHookPublisher;
    @Mock private WorkflowRetryNotices retryNotices;
    @Mock private RunCancellationNotices cancellationNotices;
    @Mock private AiUsageService aiUsageService;

    private final PrWorkflowRunLockManager lockManager = new PrWorkflowRunLockManager();

    @BeforeEach
    void setUp() {
        lenient().when(runService.isActive(anyLong())).thenReturn(true);
        lenient().when(aiUsageService.openRun(any(), any()))
                .thenAnswer(inv -> TestAuditRuns.openUnstored(inv.getArgument(0), inv.getArgument(1)));
    }

    @AfterEach
    void clearRetryContext() {
        AiRetryContext.clear();
    }

    private PrWorkflowOrchestrator newOrchestrator(PrWorkflow... workflows) {
        PrWorkflowRegistry registry = new PrWorkflowRegistry(List.of(workflows));
        return new PrWorkflowOrchestrator(registry, runService, metrics, lockManager,
                Mockito.mock(WorkflowSelectionService.class), auditService,
                eventHookPublisher, retryNotices, new AiIntegrationConcurrencyLimiter(aiUsageService), aiUsageService,
                cancellationNotices);
    }

    /** Makes the mocked notice component install a real notice, as production does. */
    private void stubNoticeInstallation() {
        doAnswer(invocation -> {
            AiRetryContext.install(new AiRetryContext.Notice("test-wf", body -> { }));
            return null;
        }).when(retryNotices).installForPullRequest(any(), any(), any(), any(), any());
    }

    private PrWorkflow successWorkflow() {
        return workflowWithResult(new WorkflowResult(WorkflowResultStatus.SUCCESS, "done"));
    }

    private PrWorkflow skippedWorkflow() {
        return workflowWithResult(new WorkflowResult(WorkflowResultStatus.SKIPPED, "nothing to do"));
    }

    private PrWorkflow throwingWorkflow(RuntimeException ex) {
        return new PrWorkflow() {
            @Override
            public String key() {
                return "test-wf";
            }

            @Override
            public String displayName() {
                return "Test";
            }

            @Override
            public PrWorkflowCategory category() {
                return PrWorkflowCategory.REVIEW;
            }

            @Override
            public WorkflowResult run(PrWorkflowContext ctx) {
                throw ex;
            }
        };
    }

    private PrWorkflow workflowWithResult(WorkflowResult result) {
        return new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) { return result; }
        };
    }

    @Test
    void runDelegatesToWorkflowAndPersistsSuccess() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(1L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(1L, PrWorkflowRunStatus.SUCCESS));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(successWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 1), "test-wf");

        assertEquals(PrWorkflowRunStatus.SUCCESS, result.getStatus());
        verify(runService).complete(eq(1L), eq(PrWorkflowRunStatus.SUCCESS), eq("done"));
    }

    @Test
    void runMapsSkippedToSuccessStatus() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(2L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(2L, PrWorkflowRunStatus.SUCCESS));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(skippedWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 2), "test-wf");

        assertEquals(PrWorkflowRunStatus.SUCCESS, result.getStatus());
    }

    @Test
    void everyRunIsOpenedThroughTheAuditRecorderBeforeTheWorkflowRuns() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(2L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(2L, PrWorkflowRunStatus.SUCCESS));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(skippedWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        orchestrator.run(bot, pullRequestPayload("o", "r", 2), "test-wf");

        var order = Mockito.inOrder(aiUsageService, runService);
        order.verify(aiUsageService).openRun(eq("test-wf"), any());
        order.verify(runService).start(anyLong(), any(), any(), anyLong(), any());
        assertNull(AiAuditContext.currentRun(), "the run must be closed afterwards");
    }

    @Test
    void runCapturesExceptionAsFailedAndRethrows() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(3L));
        stubNoticeInstallation();

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new IllegalStateException("boom")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        assertThrows(IllegalStateException.class, () ->
                orchestrator.run(bot, pullRequestPayload("o", "r", 3), "test-wf"));

        assertNull(AiRetryContext.notice(), "retry-notice context must not leak into the next task");
    }

    @Test
    void runPointsRetryNoticesAtThePullRequestAndClearsThemAfterwards() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(7L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(7L, PrWorkflowRunStatus.SUCCESS));
        stubNoticeInstallation();

        AtomicReference<AiRetryContext.Notice> duringRun = new AtomicReference<>();
        PrWorkflow capturing = new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                duringRun.set(AiRetryContext.notice());
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "done");
            }
        };
        PrWorkflowOrchestrator orchestrator = newOrchestrator(capturing);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        orchestrator.run(bot, pullRequestPayload("o", "r", 7), "test-wf");

        verify(retryNotices).installForPullRequest(bot, "test-wf", "o", "r", 7L);
        assertNotNull(duringRun.get(), "the notice must be installed before the workflow runs");
        assertNull(AiRetryContext.notice());
    }

    @Test
    void runNoticeInstallationFailureStillClearsTheRetryContext() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(11L));
        doAnswer(invocation -> {
            AiRetryContext.install(new AiRetryContext.Notice("test-wf", body -> { }));
            throw new IllegalStateException("notice target blew up");
        }).when(retryNotices).installForPullRequest(any(), any(), any(), any(), any());

        PrWorkflowOrchestrator orchestrator = newOrchestrator(successWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);

        assertThrows(IllegalStateException.class, () ->
                orchestrator.run(bot, pullRequestPayload("o", "r", 11), "test-wf"));

        assertNull(AiRetryContext.notice(), "retry-notice context must not leak into the next task");
    }

    @Test
    void runThrowsOnUnknownWorkflow() {
        PrWorkflowOrchestrator orchestrator = newOrchestrator();
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        assertThrows(IllegalArgumentException.class, () ->
                orchestrator.run(bot, pullRequestPayload("o", "r", 1), "nonexistent"));
    }

    @Test
    void runThrowsWhenPayloadMissesRepositoryIdentity() {
        PrWorkflowOrchestrator orchestrator = newOrchestrator(successWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        assertThrows(IllegalArgumentException.class, () ->
                orchestrator.run(bot, new WebhookPayload(), "test-wf"));
    }

    @Test
    void runHoldsLockAcrossStartSoConcurrentDeliveriesAreSerialised() throws Exception {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(4L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(4L, PrWorkflowRunStatus.SUCCESS));

        AtomicReference<Long> firstRunId = new AtomicReference<>();
        PrWorkflow slowWf = new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                firstRunId.set(ctx.runId());
                try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "slow");
            }
        };
        PrWorkflowOrchestrator orchestrator = newOrchestrator(slowWf);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        Thread t1 = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 5), "test-wf"));
        t1.start();
        Thread.sleep(20);
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(5L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(5L, PrWorkflowRunStatus.SUCCESS));
        PrWorkflowRun result2 = orchestrator.run(bot, pullRequestPayload("o", "r", 5), "test-wf");
        t1.join();
        assertNotNull(firstRunId.get());
        assertEquals(PrWorkflowRunStatus.SUCCESS, result2.getStatus());
    }

    @Test
    void runHandlesWorkflowCancelledExceptionAsCancelledNotFailed() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(6L));
        lenient().when(runService.isActive(anyLong())).thenReturn(false);
        when(runService.getById(6L)).thenReturn(runWithIdAndStatus(6L, PrWorkflowRunStatus.CANCELLED));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new WorkflowCancelledException("superseded")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 6), "test-wf");

        assertEquals(PrWorkflowRunStatus.CANCELLED, result.getStatus());
    }

    @Test
    void aWorkflowThatCancelsItselfEndsItsRunAsCancelled() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(16L));
        lenient().when(runService.isActive(anyLong())).thenReturn(true);
        when(runService.getById(16L)).thenReturn(runWithIdAndStatus(16L, PrWorkflowRunStatus.CANCELLED));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new WorkflowCancelledException("the pull request head moved")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 16), "test-wf");

        // Not superseded, so nothing else ends the run: without this it would stay RUNNING (#692).
        verify(runService).complete(eq(16L), eq(PrWorkflowRunStatus.CANCELLED),
                eq("Cancelled: the pull request head moved"));
        assertEquals(PrWorkflowRunStatus.CANCELLED, result.getStatus());
    }

    /** Stop agent (#764): an operator's cancellation ends the run as CANCELLED_BY_USER with a note. */
    @Test
    void aRunCancelledByAnOperatorEndsAsCancelledByUserAndTellsThePullRequest() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(17L));
        when(runService.getById(17L)).thenReturn(runWithIdAndStatus(17L, PrWorkflowRunStatus.CANCELLED_BY_USER));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new WorkflowRunCancelledException(5L)));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 17), "test-wf");

        verify(runService).complete(eq(17L), eq(PrWorkflowRunStatus.CANCELLED_BY_USER), any());
        verify(cancellationNotices).postForPullRequest(bot, "test-wf", "o", "r", 17L);
        verify(metrics).recordRun(eq("test-wf"), eq(PrWorkflowRunStatus.CANCELLED_BY_USER), any());
        verify(metrics, never()).recordRun(any(), eq(PrWorkflowRunStatus.FAILED), any());
        assertEquals(PrWorkflowRunStatus.CANCELLED_BY_USER, result.getStatus());
    }

    @Test
    void aSupersededRunPostsNoOperatorNote() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(18L));
        when(runService.getById(18L)).thenReturn(runWithIdAndStatus(18L, PrWorkflowRunStatus.CANCELLED));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new WorkflowCancelledException("superseded")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        orchestrator.run(bot, pullRequestPayload("o", "r", 18), "test-wf");

        verify(runService).complete(eq(18L), eq(PrWorkflowRunStatus.CANCELLED), any());
        verify(cancellationNotices, never()).postForPullRequest(any(), any(), any(), any(), any());
    }

    @Test
    void runReportsCancelledMetricWhenSupersededDuringExecution() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(7L));
        when(runService.getById(7L)).thenReturn(runWithIdAndStatus(7L, PrWorkflowRunStatus.CANCELLED));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(
                throwingWorkflow(new WorkflowCancelledException("superseded")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        PrWorkflowRun result = orchestrator.run(bot, pullRequestPayload("o", "r", 7), "test-wf");

        assertEquals(PrWorkflowRunStatus.CANCELLED, result.getStatus());
    }

    @Test
    void runEmitsReviewCompletedAndFindingPostedAuditEventsForReviewWorkflow() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(8L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(8L, PrWorkflowRunStatus.SUCCESS));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(successWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        bot.setName("test-bot");

        orchestrator.run(bot, pullRequestPayload("o", "r", 8), "test-wf");

        ArgumentCaptor<PrAuditEvent> captor =
                ArgumentCaptor.forClass(PrAuditEvent.class);
        verify(auditService, Mockito.atLeast(2)).record(captor.capture());
        var emitted = captor.getAllValues().stream()
                .filter(e -> e.getEventType() == AuditEventType.REVIEW_COMPLETED
                        || e.getEventType() == AuditEventType.FINDING_POSTED)
                .toList();
        assertEquals(2, emitted.size());
        assertEquals(AuditEventType.REVIEW_COMPLETED, emitted.get(0).getEventType());
        assertEquals(AuditEventType.FINDING_POSTED, emitted.get(1).getEventType());
    }

    @Test
    void runPublishesStartedAndCompletedEventHookEvents() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(9L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(9L, PrWorkflowRunStatus.SUCCESS));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(successWorkflow());
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        bot.setName("test-bot");

        orchestrator.run(bot, pullRequestPayload("o", "r", 9), "test-wf");

        verify(eventHookPublisher).publish(eq(EventHookEventType.PR_WORKFLOW_STARTED), eq(bot),
                eq("o"), eq("r"), eq(9L), ArgumentMatchers.isNull(),
                ArgumentMatchers.argThat(data ->
                        "test-wf".equals(data.get("workflowKey"))
                                && Long.valueOf(9L).equals(data.get("runId"))
                                && "webhook".equals(data.get("trigger"))));
        verify(eventHookPublisher).publish(eq(EventHookEventType.PR_WORKFLOW_COMPLETED), eq(bot),
                eq("o"), eq("r"), eq(9L), ArgumentMatchers.isNull(),
                ArgumentMatchers.argThat(data ->
                        "SUCCESS".equals(data.get("status"))
                                && Long.valueOf(9L).equals(data.get("runId"))
                                && data.get("durationMs") instanceof Long));
    }

    @Test
    void runPublishesFailedEventHookEventOnException() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(10L));

        PrWorkflowOrchestrator orchestrator = newOrchestrator(throwingWorkflow(new RuntimeException("boom")));
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        bot.setName("test-bot");

        assertThrows(RuntimeException.class,
                () -> orchestrator.run(bot, pullRequestPayload("o", "r", 10), "test-wf"));

        verify(eventHookPublisher).publish(eq(EventHookEventType.PR_WORKFLOW_FAILED), eq(bot),
                eq("o"), eq("r"), eq(10L), ArgumentMatchers.isNull(),
                ArgumentMatchers.argThat(data ->
                        "test-wf".equals(data.get("workflowKey"))
                                && Long.valueOf(10L).equals(data.get("runId"))
                                && String.valueOf(data.get("error")).contains("boom")));
    }

    @Test
    void runSerialisesConcurrentJobsOfALimitedIntegration() throws Exception {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(20L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(20L, PrWorkflowRunStatus.SUCCESS));

        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        PrWorkflow tracked = new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                int now = concurrent.incrementAndGet();
                maxConcurrent.accumulateAndGet(now, Math::max);
                try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                concurrent.decrementAndGet();
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "ok");
            }
        };
        PrWorkflowOrchestrator orchestrator = newOrchestrator(tracked);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        AiIntegration integration = new AiIntegration();
        integration.setId(9L);
        integration.setParallelWorkerLimit(1);
        bot.setAiIntegration(integration);

        Thread first = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 1), "test-wf"));
        Thread second = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 2), "test-wf"));
        first.start();
        second.start();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first run thread must have finished");
        assertFalse(second.isAlive(), "the second run thread must have finished");

        assertEquals(1, maxConcurrent.get(), "jobs of a limited integration must run one at a time");
    }

    @Test
    void aQueuedRunIsNotCreatedBeforeASlotIsFree() throws Exception {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(21L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(21L, PrWorkflowRunStatus.SUCCESS));

        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PrWorkflow blocking = new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                inside.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "ok");
            }
        };
        PrWorkflowOrchestrator orchestrator = newOrchestrator(blocking);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        AiIntegration integration = new AiIntegration();
        integration.setId(9L);
        integration.setParallelWorkerLimit(1);
        bot.setAiIntegration(integration);

        Thread first = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 1), "test-wf"));
        first.start();
        assertTrue(inside.await(5, TimeUnit.SECONDS), "the first run must reach the workflow");

        // The second job reports itself as queued with its workflow run already open, so the
        // workflow runs page shows it as QUEUED while it waits.
        AtomicReference<String> queuedRunType = new AtomicReference<>();
        doAnswer(invocation -> {
            AuditRun open = AiAuditContext.currentRun();
            queuedRunType.set(open != null ? open.getWorkflowType() : null);
            return null;
        }).when(aiUsageService).runQueued();

        Thread second = new Thread(() -> orchestrator.run(bot, payloadFor("o", "r", 2), "test-wf"));
        second.start();
        // While the second job waits for a slot there must be no PR run row (and with
        // it no RUNNING status, STARTED audit event or started webhook).
        verify(aiUsageService, timeout(5000)).runQueued();
        Thread.sleep(200);
        verify(runService, times(1)).start(anyLong(), any(), any(), anyLong(), any());
        assertEquals("test-wf", queuedRunType.get());
        verify(aiUsageService, never()).runAdmitted();

        release.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first run thread must have finished");
        assertFalse(second.isAlive(), "the second run thread must have finished");
        verify(runService, times(2)).start(anyLong(), any(), any(), anyLong(), any());
        verify(aiUsageService).runAdmitted();
    }

    /**
     * A workflow that waits for something other than AI (e.g. {@code cve-impact} waiting for CI)
     * does not hold the integration's only slot, so another workflow of the bot runs meanwhile.
     */
    @Test
    void aWorkflowThatDoesNotHoldThePermitLeavesTheSlotToOthers() throws Exception {
        when(runService.start(anyLong(), any(), any(), anyLong(), any()))
                .thenReturn(runWithId(30L), runWithId(31L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(30L, PrWorkflowRunStatus.SUCCESS));

        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PrWorkflow waitsForCi = new PrWorkflow() {
            @Override public String key() { return "waits-for-ci"; }
            @Override public String displayName() { return "Waits"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.SECURITY; }
            @Override public boolean holdsAiPermitForWholeRun() { return false; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                waiting.countDown();
                try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "ok");
            }
        };
        CountDownLatch reviewed = new CountDownLatch(1);
        PrWorkflow review = new PrWorkflow() {
            @Override public String key() { return "test-wf"; }
            @Override public String displayName() { return "Test"; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.REVIEW; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                reviewed.countDown();
                return new WorkflowResult(WorkflowResultStatus.SUCCESS, "ok");
            }
        };
        PrWorkflowOrchestrator orchestrator = newOrchestrator(waitsForCi, review);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        AiIntegration integration = new AiIntegration();
        integration.setId(9L);
        integration.setParallelWorkerLimit(1);
        bot.setAiIntegration(integration);

        Thread first = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 1), "waits-for-ci"));
        first.start();
        assertTrue(waiting.await(5, TimeUnit.SECONDS), "the waiting workflow must be running");

        Thread second = new Thread(() -> orchestrator.run(bot, pullRequestPayload("o", "r", 1), "test-wf"));
        second.start();
        assertTrue(reviewed.await(5, TimeUnit.SECONDS),
                "the second workflow must get the only slot while the first one waits");
        verify(aiUsageService, never()).runQueued();

        release.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first run thread must have finished");
        assertFalse(second.isAlive(), "the second run thread must have finished");
    }

    private static PrWorkflowRun runWithId(long id) {
        PrWorkflowRun run = new PrWorkflowRun();
        run.setId(id);
        run.setBotId(1L);
        run.setRepoOwner("o");
        run.setRepoName("r");
        run.setPrNumber(1L);
        run.setWorkflowKey("test-wf");
        run.setStatus(PrWorkflowRunStatus.RUNNING);
        run.setStartedAt(Instant.now());
        return run;
    }

    private static PrWorkflowRun runWithIdAndStatus(long id, PrWorkflowRunStatus status) {
        PrWorkflowRun run = runWithId(id);
        run.setStatus(status);
        return run;
    }

    @Test
    void isWorkflowEnabled_withoutConfiguration_onlyTheReviewWorkflowIsEnabled() {
        WorkflowSelectionService selection = Mockito.mock(WorkflowSelectionService.class);
        Bot bot = new Bot();

        assertTrue(PrWorkflowOrchestrator.isWorkflowEnabled(bot, ReviewWorkflow.KEY, selection));
        assertFalse(PrWorkflowOrchestrator.isWorkflowEnabled(bot, "unit-test-author", selection));
        assertFalse(PrWorkflowOrchestrator.isWorkflowEnabled(null, ReviewWorkflow.KEY, selection));
        assertFalse(PrWorkflowOrchestrator.isWorkflowEnabled(bot, null, selection));
    }

    @Test
    void isWorkflowEnabled_withConfiguration_checksTheEnabledKeysAndTreatsALookupFailureAsDisabled() {
        WorkflowSelectionService selection = Mockito.mock(WorkflowSelectionService.class);
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(7L);
        Bot bot = new Bot();
        bot.setWorkflowConfiguration(configuration);
        when(selection.enabledWorkflowKeys(7L)).thenReturn(List.of("unit-test-author"));

        assertTrue(PrWorkflowOrchestrator.isWorkflowEnabled(bot, "unit-test-author", selection));
        assertFalse(PrWorkflowOrchestrator.isWorkflowEnabled(bot, ReviewWorkflow.KEY, selection));

        when(selection.enabledWorkflowKeys(7L)).thenThrow(new IllegalStateException("db down"));
        assertFalse(PrWorkflowOrchestrator.isWorkflowEnabled(bot, "unit-test-author", selection));
    }

    @Test
    void runAllStartsOnlyTheWorkflowsThatRunOnTheTrigger() {
        when(runService.start(anyLong(), any(), any(), anyLong(), any())).thenReturn(runWithId(1L));
        when(runService.complete(anyLong(), any(), any()))
                .thenReturn(runWithIdAndStatus(1L, PrWorkflowRunStatus.SUCCESS));
        List<String> ran = new ArrayList<>();
        PrWorkflow everyTrigger = recordingWorkflow("every-trigger", ran, null);
        PrWorkflow assignedOnly = recordingWorkflow("assigned-only", ran, WebhookEventKind.PR_ASSIGNED);
        WorkflowSelectionService selection = Mockito.mock(WorkflowSelectionService.class);
        when(selection.enabledWorkflowKeys(7L)).thenReturn(List.of("every-trigger", "assigned-only"));
        PrWorkflowOrchestrator orchestrator = new PrWorkflowOrchestrator(
                new PrWorkflowRegistry(List.of(everyTrigger, assignedOnly)), runService, metrics, lockManager,
                selection, auditService, eventHookPublisher, retryNotices,
                new AiIntegrationConcurrencyLimiter(aiUsageService), aiUsageService, cancellationNotices);
        WorkflowConfiguration configuration = new WorkflowConfiguration();
        configuration.setId(7L);
        Bot bot = new Bot();
        withIntegrations(bot);
        bot.setId(1L);
        bot.setWorkflowConfiguration(configuration);

        for (WebhookEventKind trigger : List.of(WebhookEventKind.PR_OPENED, WebhookEventKind.PR_SYNCHRONIZED,
                WebhookEventKind.PR_REVIEWER_ADDED, WebhookEventKind.PR_COMMENT)) {
            ran.clear();
            orchestrator.runAll(bot, pullRequestPayload("o", "r", 1), trigger);
            assertEquals(List.of("every-trigger"), ran, () -> "trigger " + trigger);
        }
        ran.clear();
        orchestrator.runAll(bot, pullRequestPayload("o", "r", 1), WebhookEventKind.PR_ASSIGNED);
        assertEquals(List.of("every-trigger", "assigned-only"), ran);
    }

    /** A workflow that records its runs; {@code onlyOn} restricts its automatic trigger, {@code null} keeps all. */
    private static PrWorkflow recordingWorkflow(String key, List<String> ran, WebhookEventKind onlyOn) {
        return new PrWorkflow() {
            @Override public String key() { return key; }
            @Override public String displayName() { return key; }
            @Override public PrWorkflowCategory category() { return PrWorkflowCategory.CUSTOM; }
            @Override public boolean runsOn(WebhookEventKind trigger) { return onlyOn == null || onlyOn == trigger; }
            @Override public WorkflowResult run(PrWorkflowContext ctx) {
                ran.add(key);
                return WorkflowResult.success("done");
            }
        };
    }

    private static WebhookPayload payloadFor(String owner, String repo, long prNumber) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        WebhookPayload.Owner user = new WebhookPayload.Owner();
        user.setLogin(owner);
        repository.setOwner(user);
        repository.setName(repo);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(prNumber);
        payload.setPullRequest(pr);
        return payload;
    }

}
