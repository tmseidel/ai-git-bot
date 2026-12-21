package org.remus.giteabot.ai;

import org.remus.giteabot.ai.model.AuditTrigger;

/**
 * Thread-local context that correlates AI interactions with what caused them: the open
 * {@link AuditRun workflow run} of the current thread. It receives the AI interactions and tool
 * calls.
 *
 * <p>The PR and issue workflow orchestrators open a run per workflow (through
 * {@code AiUsageService.openRun}, which also stores it) and close it with try-with-resources.
 * Runs do not nest: workflows run one after another, and every AI call of a webhook task is made
 * inside one of them. {@link AiAuditContextClearingTaskDecorator} clears the context after every
 * async task, so a run left open can never outlive its task.</p>
 */
public final class AiAuditContext {

    private static final ThreadLocal<AuditRun> CURRENT = new ThreadLocal<>();

    private AiAuditContext() {
    }

    /**
     * Opens a workflow run on this thread and stores it through {@code sink} right away. It receives
     * the AI interactions until it is closed. A run the sink could not store stays open but records
     * nothing.
     *
     * @param workflowType the workflow key (e.g. {@code agentic-review})
     * @param trigger      the bot and the pull request / issue it works on
     * @param sink         stores the run and, once it is stored, what happens to it
     */
    public static AuditRun openRun(String workflowType, AuditTrigger trigger, AuditRun.Sink sink) {
        AuditRun run = new AuditRun(workflowType, trigger);
        CURRENT.set(run);
        Long runId = sink.runStarted(run);
        if (runId != null) {
            run.attach(runId, sink);
        }
        return run;
    }

    /** The open run, or {@code null}. */
    public static AuditRun currentRun() {
        return CURRENT.get();
    }

    /** Called by {@link AuditRun#close()}: forgets the run if it is still the open one. */
    static void removeRun(AuditRun run) {
        if (CURRENT.get() == run) {
            CURRENT.remove();
        }
    }

    /** Starts a logical AI call in the open run (see {@link AuditRun#beginCall}). */
    public static void beginCall() {
        AuditRun run = CURRENT.get();
        if (run != null) {
            run.beginCall();
        }
    }

    /** The next AI call repeats the previous one and keeps its round number. */
    public static void markRetry() {
        AuditRun run = CURRENT.get();
        if (run != null) {
            run.markRetry();
        }
    }

    /** The agent loop of the open run ran out of rounds. */
    public static void markRoundLimitReached() {
        AuditRun run = CURRENT.get();
        if (run != null) {
            run.markRoundLimitReached();
        }
    }

    /**
     * Whether the operator cancelled the open run. The agent loop asks this before starting its
     * next round; {@code false} when no stored run is open.
     */
    public static boolean isCancellationRequested() {
        AuditRun run = CURRENT.get();
        return run != null && run.cancelRequested();
    }

    /** Closes the open run, if any (persisting its end), and clears the context. */
    public static void clear() {
        AuditRun run = CURRENT.get();
        if (run != null) {
            run.close();
        }
        CURRENT.remove();
    }
}
