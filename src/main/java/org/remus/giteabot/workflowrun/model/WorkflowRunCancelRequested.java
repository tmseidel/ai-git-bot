package org.remus.giteabot.workflowrun.model;

/**
 * Published when an operator cancelled a workflow run, so runs waiting for an AI integration's slot
 * wake up and see the cancellation right away.
 */
public record WorkflowRunCancelRequested(long runId) {
}
