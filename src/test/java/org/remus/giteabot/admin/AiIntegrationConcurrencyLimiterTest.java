package org.remus.giteabot.admin;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.remus.giteabot.workflowrun.model.WorkflowRunCancelRequested;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AiIntegrationConcurrencyLimiterTest {

    private final AiUsageService aiUsageService = mock(AiUsageService.class);
    private final AiIntegrationConcurrencyLimiter limiter = new AiIntegrationConcurrencyLimiter(aiUsageService);

    private static AiIntegration integration(long id, int limit) {
        AiIntegration integration = new AiIntegration();
        integration.setId(id);
        integration.setParallelWorkerLimit(limit);
        return integration;
    }

    @Test
    void returnsTheActionResultWhenTheIntegrationIsUnlimited() {
        assertEquals("ok", limiter.withPermit(integration(1L, 0), () -> "ok"));
    }

    @Test
    void runsWithoutACapWhenTheLimitIsZero() throws Exception {
        int max = maxConcurrency(0, 4);
        assertTrue(max > 1, "limit 0 must allow parallel execution, observed max=" + max);
    }

    @Test
    void limitOneSerialisesJobsOfTheSameIntegration() throws Exception {
        assertEquals(1, maxConcurrency(1, 4));
    }

    @Test
    void limitNCapsConcurrentJobs() throws Exception {
        int max = maxConcurrency(2, 6);
        assertTrue(max <= 2, "at most 2 jobs may run at the same time, observed " + max);
    }

    @Test
    void twoJobsRunTogetherUnderALimitOfTwo() throws Exception {
        CountDownLatch bothInside = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        Runnable job = () -> limiter.runWithPermit(integration(1L, 2), () -> {
            bothInside.countDown();
            await(release);
        });
        Thread first = new Thread(job);
        Thread second = new Thread(job);
        first.start();
        second.start();

        assertTrue(bothInside.await(5, TimeUnit.SECONDS),
                "two jobs must run concurrently under a limit of 2");
        release.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first job thread must have finished");
        assertFalse(second.isAlive(), "the second job thread must have finished");
    }

    @Test
    void queuedJobStartsWhenASlotFreesUp() throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondInside = new CountDownLatch(1);

        Thread first = new Thread(() -> limiter.runWithPermit(integration(1L, 1), () -> {
            firstInside.countDown();
            await(releaseFirst);
        }));
        first.start();
        assertTrue(firstInside.await(5, TimeUnit.SECONDS), "first job must start");

        Thread second = new Thread(() -> limiter.runWithPermit(integration(1L, 1), secondInside::countDown));
        second.start();
        assertFalse(secondInside.await(200, TimeUnit.MILLISECONDS),
                "the second job must wait for a free slot");

        releaseFirst.countDown();
        assertTrue(secondInside.await(5, TimeUnit.SECONDS),
                "the queued job must start once the running one releases its slot");
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first job thread must have finished");
        assertFalse(second.isAlive(), "the second job thread must have finished");
    }

    @Test
    void aJobThatGetsASlotRightAwayIsNotReportedAsQueued() {
        limiter.runWithPermit(integration(1L, 1), () -> { });

        verifyNoInteractions(aiUsageService);
    }

    @Test
    void aJobThatHasToWaitIsReportedAsQueuedAndThenAdmitted() throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondInside = new CountDownLatch(1);
        Thread first = new Thread(() -> limiter.runWithPermit(integration(1L, 1), () -> {
            firstInside.countDown();
            await(releaseFirst);
        }));
        first.start();
        assertTrue(firstInside.await(5, TimeUnit.SECONDS));

        Thread second = new Thread(() -> limiter.runWithPermit(integration(1L, 1), secondInside::countDown));
        second.start();
        // The second job is reported as queued before it waits, and not admitted while it waits.
        verify(aiUsageService, timeout(5000)).runQueued();
        assertFalse(secondInside.await(200, TimeUnit.MILLISECONDS));
        verify(aiUsageService, never()).runAdmitted();

        releaseFirst.countDown();
        assertTrue(secondInside.await(5, TimeUnit.SECONDS));
        first.join(5000);
        second.join(5000);
        InOrder order = inOrder(aiUsageService);
        order.verify(aiUsageService).runQueued();
        order.verify(aiUsageService).runAdmitted();
    }

    @Test
    void differentIntegrationsDoNotBlockEachOther() throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondInside = new CountDownLatch(1);

        Thread first = new Thread(() -> limiter.runWithPermit(integration(1L, 1), () -> {
            firstInside.countDown();
            await(releaseFirst);
        }));
        first.start();
        assertTrue(firstInside.await(5, TimeUnit.SECONDS), "first job must start");

        Thread second = new Thread(() -> limiter.runWithPermit(integration(2L, 1), secondInside::countDown));
        second.start();
        assertTrue(secondInside.await(5, TimeUnit.SECONDS),
                "another integration's job must not be blocked by this integration's limit");

        releaseFirst.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first job thread must have finished");
        assertFalse(second.isAlive(), "the second job thread must have finished");
    }

    @Test
    void aNullIntegrationRunsWithoutACap() {
        assertEquals("ok", limiter.withPermit(null, () -> "ok"));
    }

    @Test
    void anUnsavedIntegrationRunsWithoutACap() {
        AiIntegration unsaved = new AiIntegration();
        unsaved.setParallelWorkerLimit(1);
        assertNotNull(limiter.withPermit(unsaved, () -> "ok"));
    }

    @Test
    void aRaisedLimitTakesEffectForSubsequentJobs() throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AiIntegration integration = integration(1L, 1);

        Thread first = new Thread(() -> limiter.runWithPermit(integration, () -> {
            firstInside.countDown();
            await(releaseFirst);
        }));
        first.start();
        assertTrue(firstInside.await(5, TimeUnit.SECONDS), "first job must start");

        integration.setParallelWorkerLimit(2);
        CountDownLatch secondInside = new CountDownLatch(1);
        Thread second = new Thread(() -> limiter.runWithPermit(integration, secondInside::countDown));
        second.start();
        assertTrue(secondInside.await(5, TimeUnit.SECONDS),
                "the raised limit must make a second slot available immediately");

        releaseFirst.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive(), "the first job thread must have finished");
        assertFalse(second.isAlive(), "the second job thread must have finished");
    }

    @Test
    void loweringTheLimitDoesNotAdmitExtraJobs() throws Exception {
        CountDownLatch bothInside = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AiIntegration integration = integration(1L, 2);
        Runnable job = () -> limiter.runWithPermit(integration, () -> {
            bothInside.countDown();
            await(release);
        });
        Thread first = new Thread(job);
        Thread second = new Thread(job);
        first.start();
        second.start();
        assertTrue(bothInside.await(5, TimeUnit.SECONDS), "both jobs must run under a limit of 2");

        // Lower the cap while both jobs hold their slot: neither is displaced, and
        // no third job may slip in on a freshly permitted pool.
        integration.setParallelWorkerLimit(1);
        CountDownLatch thirdInside = new CountDownLatch(1);
        Thread third = new Thread(() -> limiter.runWithPermit(integration, thirdInside::countDown));
        third.start();
        assertFalse(thirdInside.await(200, TimeUnit.MILLISECONDS),
                "lowering the limit to 1 must not let a third job start while two are running");

        release.countDown();
        assertTrue(thirdInside.await(5, TimeUnit.SECONDS),
                "the third job must start once a slot frees up");
        first.join(5000);
        second.join(5000);
        third.join(5000);
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertFalse(third.isAlive());
    }

    @Test
    void anInterruptedWaitIsCancelledInsteadOfRunning() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AiIntegration integration = integration(1L, 1);
        Thread holder = new Thread(() -> limiter.runWithPermit(integration, () -> {
            holding.countDown();
            await(release);
        }));
        holder.start();
        assertTrue(holding.await(5, TimeUnit.SECONDS), "the first job must hold the only slot");

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicInteger ran = new AtomicInteger();
        Thread waiting = new Thread(() -> {
            try {
                limiter.runWithPermit(integration, ran::incrementAndGet);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waiting.start();
        waiting.interrupt();
        waiting.join(5000);
        assertFalse(waiting.isAlive());
        assertTrue(thrown.get() instanceof WorkflowCancelledException,
                "an interrupted wait must surface as a cancellation, was: " + thrown.get());
        assertTrue(waiting.isInterrupted(), "the interrupt flag must be restored");
        assertEquals(0, ran.get(), "the action must not run without a permit");

        release.countDown();
        holder.join(5000);
        assertFalse(holder.isAlive());
    }

    /**
     * Stop agent (#764): a queued job whose run an operator cancelled leaves the queue at once, never
     * runs and takes no slot, so the next job still gets the slot once it frees up.
     */
    @Test
    void aCancelledQueuedJobLeavesTheQueueRightAwayAndNeverRuns() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AiIntegration integration = integration(1L, 1);
        Thread holder = new Thread(() -> limiter.runWithPermit(integration, () -> {
            holding.countDown();
            await(release);
        }));
        holder.start();
        assertTrue(holding.await(5, TimeUnit.SECONDS), "the first job must hold the only slot");

        AtomicBoolean cancelRequested = new AtomicBoolean();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicInteger ran = new AtomicInteger();
        Thread waiting = new Thread(() -> {
            try (AuditRun ignored = TestAuditRuns.openCancellable(cancelRequested::get)) {
                limiter.runWithPermit(integration, ran::incrementAndGet);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waiting.start();
        verify(aiUsageService, timeout(5000)).runQueued();

        cancelRequested.set(true);
        limiter.onCancelRequested(new WorkflowRunCancelRequested(1L));
        waiting.join(5000);

        assertFalse(waiting.isAlive(), "the cancelled job must leave the queue while the slot is still taken");
        assertTrue(thrown.get() instanceof WorkflowRunCancelledException,
                "the cancelled job must end as cancelled, was: " + thrown.get());
        assertEquals(0, ran.get(), "a cancelled queued job never runs");
        verify(aiUsageService, never()).runAdmitted();

        release.countDown();
        holder.join(5000);
        assertEquals("next", limiter.withPermit(integration, () -> "next"),
                "the cancelled job must not have taken the slot");
    }

    /** A job whose run was cancelled just as it got its slot gives the slot back without running. */
    @Test
    void aJobCancelledAsItGetsItsSlotDoesNotRun() throws Exception {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AiIntegration integration = integration(1L, 1);
        Thread holder = new Thread(() -> limiter.runWithPermit(integration, () -> {
            holding.countDown();
            await(release);
        }));
        holder.start();
        assertTrue(holding.await(5, TimeUnit.SECONDS), "the first job must hold the only slot");

        AtomicBoolean cancelRequested = new AtomicBoolean();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicInteger ran = new AtomicInteger();
        Thread waiting = new Thread(() -> {
            try (AuditRun ignored = TestAuditRuns.openCancellable(cancelRequested::get)) {
                limiter.runWithPermit(integration, ran::incrementAndGet);
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waiting.start();
        verify(aiUsageService, timeout(5000)).runQueued();
        // No wake-up: the waiter only sees the cancellation once the slot frees up.
        cancelRequested.set(true);
        release.countDown();
        holder.join(5000);
        waiting.join(5000);

        assertTrue(thrown.get() instanceof WorkflowRunCancelledException,
                "the cancelled job must end as cancelled, was: " + thrown.get());
        assertEquals(0, ran.get());
        assertEquals("next", limiter.withPermit(integration, () -> "next"),
                "the cancelled job must have given its slot back");
    }

    /** Runs {@code tasks} jobs of one integration concurrently and returns the peak concurrency. */
    private int maxConcurrency(int limit, int tasks) throws Exception {
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(tasks);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                futures.add(pool.submit(() -> {
                    await(start);
                    limiter.runWithPermit(integration(1L, limit), () -> {
                        int now = concurrent.incrementAndGet();
                        maxConcurrent.accumulateAndGet(now, Math::max);
                        sleep(40);
                        concurrent.decrementAndGet();
                    });
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        return maxConcurrent.get();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
