package org.remus.giteabot.workflowrun;

import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;

/**
 * Thrown when an operator cancelled the current workflow run on the Workflow runs page (#764).
 *
 * <p>The agent loops check for a cancellation at their round boundaries
 * ({@link #throwIfRequested}); a run waiting for its AI integration's slot checks it while it
 * waits. Being a {@link WorkflowCancelledException}, it passes every handler that already lets a
 * cancelled run end without publishing anything; the orchestrators tell it apart from a superseded
 * run by its type. The run then ends as {@code CANCELLED}, not as failed.</p>
 */
public class WorkflowRunCancelledException extends WorkflowCancelledException {

    public WorkflowRunCancelledException(Long runId) {
        super("Workflow run " + runId + " was cancelled by an operator");
    }

    /**
     * Stops the open run of this thread when an operator asked to cancel it: marks it cancelled and
     * throws. A no-op without an open, stored run.
     *
     * @throws WorkflowRunCancelledException when a cancellation was requested
     */
    public static void throwIfRequested() {
        AuditRun run = AiAuditContext.currentRun();
        if (run != null && run.isCancelRequested()) {
            run.markCancelled();
            throw new WorkflowRunCancelledException(run.getRunId());
        }
    }
}
