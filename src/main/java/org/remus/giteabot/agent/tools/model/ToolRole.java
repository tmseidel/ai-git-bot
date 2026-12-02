package org.remus.giteabot.agent.tools.model;

/**
 * Which agent role(s) may invoke a tool.
 *
 * <p>{@code PR_WORKFLOW} covers the agentic PR-workflow agents (E2E test,
 * unit-test author, readme-sync). Tools tagged with this role are of kind
 * {@link ToolKind#PR_WORKFLOW} and trigger a workflow-internal call inside
 * the bot rather than being general-purpose repository tools.</p>
 *
 * <p>{@code REVIEW} must be explicitly assigned to each read-only built-in.
 * Context classification or WRITER membership alone never grants review access.</p>
 *
 * <p>{@code REVIEW_OUTPUT} is the agentic-review submission protocol
 * ({@link ToolKind#REVIEW_OUTPUT}). It is advertised to every agentic review
 * regardless of the operator's exploration selection, and it is deliberately not
 * part of the bot tool configuration: a protocol tool is not a repository
 * capability an operator can grant or revoke.</p>
 */
public enum ToolRole { CODING, WRITER, REVIEW, PR_WORKFLOW, REVIEW_OUTPUT, REVIEW_CONTEXT }
