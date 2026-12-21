package org.remus.giteabot.workflowrun;

import org.remus.giteabot.prworkflow.WorkflowCancelledException;

/**
 * Thrown when the operator cancelled the workflow run this thread is executing on the Workflow
 * runs page. The running agent loop checks the request at the next round boundary and unwinds
 * through it, so the workflow publishes nothing after the cancellation point.
 *
 * <p>It extends {@link WorkflowCancelledException}, which every caller already handles as "this
 * run ends without a failure": no error is recorded against the bot, no {@code FAILED} metric is
 * emitted and the AI error counts stay untouched. Unlike a run that is superseded by a newer one,
 * the audit run row is already {@link org.remus.giteabot.workflowrun.model.RunStatus#CANCELLED} —
 * the cancel request wrote it — so the unwinding workflow never marks it failed.</p>
 */
public class RunCancelledByUserException extends WorkflowCancelledException {

    /** The message carried by every operator cancellation. */
    public static final String MESSAGE = "Cancelled by the operator";

    public RunCancelledByUserException() {
        super(MESSAGE);
    }
}
