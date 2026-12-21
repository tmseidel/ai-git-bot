package org.remus.giteabot.workflowrun.model;

import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.util.Set;

/** Status of a {@link WorkflowRun} and of each of its AI interactions. */
public enum RunStatus {
    /** Waiting for a free slot of its AI integration (parallel worker limit); runs only. */
    QUEUED,
    /** Still in progress. */
    RUNNING,
    SUCCEEDED,
    ERROR,
    /** Stopped by the operator from the Workflow runs page; not a failure. */
    CANCELLED;

    /** A run in one of these states is still in progress. */
    public static final Set<RunStatus> ACTIVE = Set.of(QUEUED, RUNNING);

    /** A run in one of these states has ended. */
    public static final Set<RunStatus> FINISHED = Set.of(SUCCEEDED, ERROR, CANCELLED);
}
