package org.remus.giteabot.admin;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.remus.giteabot.workflowrun.model.WorkflowRunCancelRequested;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * JVM-local, per-{@link AiIntegration} concurrency control for AI job execution.
 *
 * <p>Every AI integration carries a {@code parallelWorkerLimit}: {@code 0} (the
 * default) means unlimited parallel execution — the historical behaviour — while
 * {@code 1..20} caps how many jobs of that integration may run at the same time.
 * {@link #withPermit} blocks the calling thread until a slot is free, so excess
 * jobs queue instead of being dropped or failing. Different integrations use
 * different permit pools and never block each other.</p>
 *
 * <p>A job that has to wait is reported to the {@link AiUsageService}: its workflow run is
 * {@code QUEUED} while it waits and becomes {@code RUNNING} once it gets its slot, so the backlog
 * behind the limit is visible on the workflow runs page. A job that gets a slot right away is not
 * reported. Both reports are made outside the gate's lock.</p>
 *
 * <p>A waiting job whose run an operator cancelled (#764) leaves the queue without taking a slot and
 * without running: the cancellation wakes every waiter ({@link #onCancelRequested}), and each
 * re-checks its own run's stored state before it waits again.</p>
 *
 * <p>Because the affected work runs on virtual threads by default (the
 * {@code @Async} webhook entrypoints in {@code BotWebhookService}), waiting on a
 * slot costs one cheap thread, not a platform-thread-pool slot.</p>
 *
 * <h2>Scope and limitations</h2>
 * <ul>
 *     <li><strong>Single-instance only.</strong> Like
 *     {@code PrWorkflowRunLockManager} the permits live in this JVM, so a
 *     multi-instance deployment applies the limit per instance.</li>
 *     <li><strong>The capacity is adjusted in place, never rebuilt.</strong> One
 *     gate per integration lives for the life of the process, so the in-flight
 *     count survives a limit change: lowering {@code 2 -> 1} while two jobs run
 *     makes the next job wait until one of them finishes instead of starting a
 *     third, and a running job is never displaced.</li>
 *     <li>The limit is read from the {@link AiIntegration} instance the caller
 *     passes in, which is the entity the job was dispatched with. Reading it
 *     through the entity keeps the hot path free of a database round-trip; a
 *     caller holding a stale copy therefore applies the value it knows for the
 *     duration of that call.</li>
 *     <li>Gate entries stay until {@link #forget(Long)} is called for a deleted
 *     integration, so the map is bounded by the number of integrations.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class AiIntegrationConcurrencyLimiter {

    private final ConcurrentMap<Long, Gate> gates = new ConcurrentHashMap<>();
    private final AiUsageService aiUsageService;

    /**
     * Runs {@code action} while holding one concurrency slot for
     * {@code integration}, returning its result. Blocks until a slot becomes
     * available when the integration's limit is reached (queuing the job); runs
     * immediately when the limit is {@code 0} / negative or the integration is
     * unknown / unsaved.
     *
     * @throws WorkflowCancelledException when the wait is interrupted: a job
     *         whose application is shutting down must neither run without a
     *         permit nor be recorded as a failed run
     * @throws WorkflowRunCancelledException when an operator cancelled the
     *         run while it waited: it never runs
     */
    public <T> T withPermit(AiIntegration integration, Supplier<T> action) {
        Gate gate = gateFor(integration);
        if (gate == null) {
            return action.get();
        }
        boolean waited = !gate.tryAcquire();
        if (waited) {
            aiUsageService.runQueued();
            gate.acquire(WorkflowRunCancelledException::throwIfRequested);
            aiUsageService.runAdmitted();
        }
        try {
            if (waited) {
                // Cancelled between getting the slot and being marked as running.
                WorkflowRunCancelledException.throwIfRequested();
            }
            return action.get();
        } finally {
            gate.release();
        }
    }

    /** {@link #withPermit(AiIntegration, Supplier)} for an action with no result. */
    public void runWithPermit(AiIntegration integration, Runnable action) {
        withPermit(integration, () -> {
            action.run();
            return null;
        });
    }

    /**
     * An operator cancelled a run: wakes every waiting job so a cancelled one leaves the queue now
     * instead of when a slot frees up.
     */
    @EventListener
    public void onCancelRequested(WorkflowRunCancelRequested event) {
        gates.values().forEach(Gate::wakeAll);
    }

    /** Drops the permit pool of an integration that no longer exists. */
    public void forget(Long integrationId) {
        if (integrationId != null) {
            gates.remove(integrationId);
        }
    }

    /**
     * The permit pool for {@code integration}, or {@code null} when the caller
     * has no persisted integration to key it by. The pool outlives limit
     * changes — only its capacity is updated.
     */
    private Gate gateFor(AiIntegration integration) {
        if (integration == null || integration.getId() == null) {
            return null;
        }
        Gate gate = gates.computeIfAbsent(integration.getId(), id -> new Gate());
        gate.applyLimit(integration.getParallelWorkerLimit());
        return gate;
    }

    /**
     * One integration's permit pool. A lock/condition pair rather than a
     * {@link java.util.concurrent.Semaphore}, because the capacity has to be
     * adjustable without handing out a fresh, fully permitted pool while older
     * jobs are still holding theirs.
     */
    private static final class Gate {

        private final ReentrantLock lock = new ReentrantLock(true);
        private final Condition slotReleased = lock.newCondition();
        /** Guarded by {@link #lock}; {@code <= 0} means unlimited. */
        private int limit;
        /** Guarded by {@link #lock}; jobs currently holding a slot. */
        private int inFlight;

        void applyLimit(int newLimit) {
            lock.lock();
            try {
                if (limit != newLimit) {
                    limit = newLimit;
                    // A raised (or lifted) cap may admit waiters right away.
                    slotReleased.signalAll();
                }
            } finally {
                lock.unlock();
            }
        }

        /** Takes a slot if one is free right now; never waits. */
        boolean tryAcquire() {
            lock.lock();
            try {
                if (limit > 0 && inFlight >= limit) {
                    return false;
                }
                inFlight++;
                return true;
            } finally {
                lock.unlock();
            }
        }

        /**
         * Waits for a slot. {@code cancellationCheck} runs before every wait and throws to leave
         * the queue; the wake-up that reached this waiter is then passed on.
         */
        void acquire(Runnable cancellationCheck) {
            lock.lock();
            try {
                while (limit > 0 && inFlight >= limit) {
                    try {
                        cancellationCheck.run();
                    } catch (RuntimeException cancelled) {
                        slotReleased.signal();
                        throw cancelled;
                    }
                    slotReleased.await();
                }
                inFlight++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new WorkflowCancelledException(
                        "Interrupted while waiting for a free AI integration concurrency slot");
            } finally {
                lock.unlock();
            }
        }

        /** Wakes every waiter, so each re-checks whether its run was cancelled. */
        void wakeAll() {
            lock.lock();
            try {
                slotReleased.signalAll();
            } finally {
                lock.unlock();
            }
        }

        void release() {
            lock.lock();
            try {
                inFlight--;
                slotReleased.signal();
            } finally {
                lock.unlock();
            }
        }
    }
}
