package org.remus.giteabot.workflowrun;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.AiIntegrationConcurrencyLimiter;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.model.AuditTrigger;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.aiusage.AiInteractionRepository;
import org.remus.giteabot.aiusage.AiToolCallRepository;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;
import org.remus.giteabot.workflowrun.model.CancelOutcome;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stop agent (#764) against the Flyway schema: what a cancel request does to a queued, a running
 * and a finished run, that a repeated request changes nothing, how the cancelled run ends, that a
 * queued run leaves the AI integration's queue without running, and that the agent session of a
 * cancelled run is released.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:workflow-run-cancellation;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.defer-datasource-initialization=false", "spring.sql.init.mode=never"
})
@ActiveProfiles("test")
class WorkflowRunCancellationTest {

    private static final AuditTrigger TRIGGER = new AuditTrigger(3L, "bot", "claude", "gitea",
            "owner", "repo", TriggerKind.ISSUE, 12L);
    private static final AtomicLong ISSUES = new AtomicLong(7_640);

    @Autowired private AiUsageService usageService;
    @Autowired private WorkflowRunCancellationService cancellationService;
    @Autowired private WorkflowRunRepository runRepository;
    @Autowired private AiInteractionRepository interactionRepository;
    @Autowired private AiToolCallRepository toolCallRepository;
    @Autowired private AiIntegrationConcurrencyLimiter limiter;
    @Autowired private AgentSessionService sessionService;

    @BeforeEach
    void clean() {
        toolCallRepository.deleteAllInBatch();
        interactionRepository.deleteAllInBatch();
        runRepository.deleteAllInBatch();
    }

    @AfterEach
    void clearContext() {
        AiAuditContext.clear();
    }

    @Test
    void aQueuedRunIsCancelledAtOnceAndKeepsThatStateWhenItsThreadEndsIt() {
        Long runId;
        Instant endedAt;
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            usageService.runQueued();
            runId = run.getRunId();

            assertThat(cancellationService.cancel(runId)).isEqualTo(CancelOutcome.CANCELLED);

            WorkflowRun cancelled = runRepository.findById(runId).orElseThrow();
            assertThat(cancelled.getState()).isEqualTo(RunStatus.CANCELLED);
            assertThat(cancelled.getEndedAt()).isNotNull();
            assertThat(run.isCancelRequested()).isTrue();
            assertThat(cancelled.getErrorMessage()).isNull();
            endedAt = cancelled.getEndedAt();
            // The waiting thread sees the cancellation, as the orchestrator records it.
            assertThatThrownBy(WorkflowRunCancelledException::throwIfRequested)
                    .isInstanceOf(WorkflowRunCancelledException.class);
            run.fail("Cancelled: by an operator");
        }

        WorkflowRun ended = runRepository.findById(runId).orElseThrow();
        assertThat(ended.getState()).isEqualTo(RunStatus.CANCELLED);
        assertThat(ended.getErrorMessage()).isNull();
        assertThat(ended.getEndedAt()).isEqualTo(endedAt);
    }

    @Test
    void aRunningRunIsAskedToStopAndEndsAsCancelledWithoutAnError() {
        Long runId;
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            runId = run.getRunId();
            assertThat(run.isCancelRequested()).isFalse();

            assertThat(cancellationService.cancel(runId)).isEqualTo(CancelOutcome.REQUESTED);

            // Still running until the loop reaches its next round boundary.
            WorkflowRun requested = runRepository.findById(runId).orElseThrow();
            assertThat(requested.getState()).isEqualTo(RunStatus.RUNNING);
            assertThat(requested.getEndedAt()).isNull();
            assertThat(cancellationService.requestedRunIds()).containsExactly(runId);
            assertThat(run.isCancelRequested()).isTrue();
            assertThatThrownBy(WorkflowRunCancelledException::throwIfRequested)
                    .isInstanceOf(WorkflowRunCancelledException.class);
            // The orchestrators record a cancellation as a failure message; it must not stick.
            run.fail("Cancelled: by an operator");
        }

        WorkflowRun ended = runRepository.findById(runId).orElseThrow();
        // The request is forgotten once the run has ended.
        assertThat(cancellationService.requestedRunIds()).isEmpty();
        assertThat(ended.getState()).isEqualTo(RunStatus.CANCELLED);
        assertThat(ended.getEndedAt()).isNotNull();
        assertThat(ended.getErrorMessage()).isNull();
        assertThat(runRepository.countByState(RunStatus.ERROR)).isZero();
        assertThat(usageService.countErrorsSince(Instant.EPOCH)).isZero();
    }

    @Test
    void aRepeatedRequestChangesNothing() {
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            assertThat(cancellationService.cancel(run.getRunId())).isEqualTo(CancelOutcome.REQUESTED);

            assertThat(cancellationService.cancel(run.getRunId())).isEqualTo(CancelOutcome.ALREADY_REQUESTED);

            WorkflowRun stillRunning = runRepository.findById(run.getRunId()).orElseThrow();
            assertThat(stillRunning.getState()).isEqualTo(RunStatus.RUNNING);
            assertThat(stillRunning.getEndedAt()).isNull();
        }
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            usageService.runQueued();
            assertThat(cancellationService.cancel(run.getRunId())).isEqualTo(CancelOutcome.CANCELLED);
            WorkflowRun first = runRepository.findById(run.getRunId()).orElseThrow();

            assertThat(cancellationService.cancel(run.getRunId())).isEqualTo(CancelOutcome.FINISHED);

            WorkflowRun second = runRepository.findById(run.getRunId()).orElseThrow();
            assertThat(second.getEndedAt()).isEqualTo(first.getEndedAt());
            assertThat(second.getState()).isEqualTo(RunStatus.CANCELLED);
        }
    }

    @Test
    void aFinishedRunIsNeverRewritten() {
        Long succeeded;
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            succeeded = run.getRunId();
        }
        Long failed;
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            failed = run.getRunId();
            run.fail("boom");
        }

        assertThat(cancellationService.cancel(succeeded)).isEqualTo(CancelOutcome.FINISHED);
        assertThat(cancellationService.cancel(failed)).isEqualTo(CancelOutcome.FINISHED);

        WorkflowRun stillSucceeded = runRepository.findById(succeeded).orElseThrow();
        assertThat(stillSucceeded.getState()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(cancellationService.requestedRunIds()).isEmpty();
        WorkflowRun stillFailed = runRepository.findById(failed).orElseThrow();
        assertThat(stillFailed.getState()).isEqualTo(RunStatus.ERROR);
        assertThat(stillFailed.getErrorMessage()).isEqualTo("boom");
    }

    @Test
    void anUnknownRunIsNotFound() {
        assertThat(cancellationService.cancel(987_654L)).isEqualTo(CancelOutcome.NOT_FOUND);
    }

    @Test
    void clearingUsageRemovesCancelledRunsLikeOtherFinishedRuns() {
        Long runId;
        try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
            usageService.runQueued();
            runId = run.getRunId();
            cancellationService.cancel(runId);
        }

        usageService.clearUsage();

        assertThat(runRepository.findById(runId)).isEmpty();
    }

    /** A queued job leaves the AI integration's queue as soon as it is cancelled and never runs. */
    @Test
    void aCancelledQueuedJobLeavesTheQueueWithoutRunning() throws Exception {
        AiIntegration integration = new AiIntegration();
        integration.setId(7_641L);
        integration.setParallelWorkerLimit(1);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> limiter.runWithPermit(integration, () -> {
            holding.countDown();
            awaitQuietly(release);
        }));
        holder.start();
        assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();

        AtomicReference<Long> runId = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicInteger ran = new AtomicInteger();
        Thread waiting = new Thread(() -> {
            try (AuditRun run = usageService.openRun("issue-writer", TRIGGER)) {
                runId.set(run.getRunId());
                limiter.runWithPermit(integration, ran::incrementAndGet);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waiting.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ((runId.get() == null || runRepository.findById(runId.get()).orElseThrow().getState() != RunStatus.QUEUED)
                && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }

        try {
            assertThat(cancellationService.cancel(runId.get())).isEqualTo(CancelOutcome.CANCELLED);
            waiting.join(5000);
            assertThat(waiting.isAlive()).as("the cancelled job leaves the queue while the slot is taken").isFalse();
        } finally {
            release.countDown();
            holder.join(5000);
        }
        assertThat(thrown.get()).isInstanceOf(WorkflowRunCancelledException.class);
        assertThat(ran).hasValue(0);
        assertThat(runRepository.findById(runId.get()).orElseThrow().getState()).isEqualTo(RunStatus.CANCELLED);
    }

    /** The session a cancelled assignment run created goes, so a new run of the issue can start. */
    @Test
    void cancellingAnAssignmentRunReleasesTheIssueForANewRun() {
        long issue = ISSUES.incrementAndGet();
        AgentSession session = sessionService.createSession("owner", "repo", issue, "title",
                AgentSession.AgentSessionType.WRITER, "alice");

        sessionService.deleteUnpublishedSession(session);

        assertThat(sessionService.getSessionByIssue("owner", "repo", issue)).isEmpty();
        // No leftover row: the next run creates its own session without "session already exists".
        AgentSession next = sessionService.createSession("owner", "repo", issue, "title");
        assertThat(next.getId()).isNotNull();
    }

    /** A session whose run already published (an issue or a pull request) is kept. */
    @Test
    void aSessionThatAlreadyPublishedIsKept() {
        long issue = ISSUES.incrementAndGet();
        AgentSession session = sessionService.createSession("owner", "repo", issue, "title");
        sessionService.setPrNumber(session, 99L);

        sessionService.deleteUnpublishedSession(session);

        assertThat(sessionService.getSessionByIssue("owner", "repo", issue)).isPresent();
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
