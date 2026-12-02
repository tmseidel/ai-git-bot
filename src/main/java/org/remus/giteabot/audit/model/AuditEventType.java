package org.remus.giteabot.audit.model;

/** All audit event types the product emits. */
public enum AuditEventType {
    /** Workflow lifecycle — implemented. */
    PR_WORKFLOW_RUN_STARTED,
    PR_WORKFLOW_STEP_APPENDED,
    PR_WORKFLOW_RUN_COMPLETED,


    /** Agent tool-call tracing — implemented. */
    TOOL_CALL_EXECUTED,

    /** Review — implemented. */
    REVIEW_COMPLETED,
    REVIEW_FAILED,

    /** Finding posted as part of a review — implemented (v1: one event per posted review). */
    FINDING_POSTED
}
