package org.remus.giteabot.prworkflow.model;

import org.remus.giteabot.prworkflow.PrWorkflow;

/**
 * Outcome of one {@link PrWorkflow#run(PrWorkflowContext)} invocation. Maps
 * directly onto the persisted {@link PrWorkflowRunStatus} but is intentionally
 * narrower so workflow implementations cannot produce intermediate or
 * orchestrator-only states (such as {@link PrWorkflowRunStatus#CANCELLED}).
 */
public enum WorkflowResultStatus {
    /** Workflow finished successfully. */
    SUCCESS,
    /** Workflow finished but produced a negative outcome (e.g. tests failed). */
    FAILED,
    /**
     * Workflow was a no-op for this event (e.g. bot type incompatible,
     * payload not eligible). The orchestrator records the run but does
     * not surface it as an error in metrics.
     */
    SKIPPED
}

