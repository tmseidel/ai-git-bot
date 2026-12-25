package org.remus.giteabot.agent.tools.model;

/**
 * Classification of a tool the AI agent can invoke. The canonical lookup is
 * {@link org.remus.giteabot.agent.tools.ToolCatalog#kindOf(String)} — code should not duplicate this taxonomy
 * by maintaining its own constant lists or {@code is*Tool} checks.
 */
public enum ToolKind {

    /**
     * Read-only repository exploration (rg, cat, find, tree, git-log, …) plus the
     * special {@code branch-switcher} workspace operation. Results are silent —
     * never posted as public comments.
     */
    CONTEXT,

    /**
     * Workspace-mutating file tools (write-file, patch-file, mkdir, delete-file, move-file).
     * Silent.
     */
    FILE,

    /**
     * External validation tools (mvn, npm, gradle, …) configured via
     * {@code AgentConfigProperties.validation.available-tools}. Results ARE
     * posted as comments.
     */
    VALIDATION,

    /**
     * A tool exposed by an MCP server (name prefix {@code mcp:}). Silent.
     */
    MCP,

    /**
     * Repository API helpers used by the writer agent (get-issue, search-issues).
     * Silent.
     */
    REPOSITORY,

    /**
     * Tools used by the {@code E2ETestWorkflow} agents (planner, author, runner):
     * {@code pr-test-write}, {@code pr-test-run}, {@code preview-url},
     * {@code preview-status}, {@code attach-artifact}. Operate exclusively inside
     * the sandboxed {@link org.remus.giteabot.prworkflow.e2e.workspace.PrTestWorkspaceManager}
     * workspace or against the preview deployment — never the repository workspace.
     * Test-runner output is surfaced as a public comment (mapped onto the
     * VALIDATION display bucket); the others stay silent.
     */
    PR_WORKFLOW,

    /**
     * The agent's own control surface: tools that steer one run rather than touch the
     * repository. {@code execute-code} is the only member, and it is dispatched before the
     * tool families because it runs a program that calls back into them. Silent, like the
     * rest of the agent's bookkeeping.
     */
    AGENT_CONTROL,

    /**
     * The agentic-review submission protocol: {@code review-upsert-finding},
     * {@code review-remove-finding}, {@code review-get-draft}, {@code review-set-assessment},
     * {@code review-complete} and, for follow-up reviews, {@code review-resolve-finding}. These tools mutate only the current review draft through
     * {@code ReviewSubmissionToolExecutor}; they never touch the workspace, so the generic
     * repository router must refuse rather than execute them. Silent.
     */
    REVIEW_OUTPUT,

    /**
     * Read-only access to the reviews this bot already published on the pull request:
     * {@code review-lookup}. A follow-up runs in a fresh session, so without this an agent cannot
     * resolve a reference the user cites ({@code O3-F1}) or find the finding they describe. It reads
     * only stored records inside the run's own scope and never touches the workspace, so the generic
     * repository router must refuse it. Silent.
     */
    REVIEW_CONTEXT,

    /**
     * Tool name is not configured for the current agent role.
     */
    UNKNOWN
}
