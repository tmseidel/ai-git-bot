package org.remus.giteabot.workflowrun.model;

/** What a cancel request on the Workflow runs page did to the run. */
public enum CancelOutcome {
    /** The run was queued: it is cancelled now and never calls the AI. */
    CANCELLED,
    /** The run is running: it stops at its next round boundary. */
    REQUESTED,
    /** A cancellation had already been requested; nothing changed. */
    ALREADY_REQUESTED,
    /** The run has already ended; nothing changed. */
    FINISHED,
    /** There is no such run. */
    NOT_FOUND
}
