package org.remus.giteabot.prworkflow.cveimpact;

import org.remus.giteabot.prworkflow.WorkflowParamName;

/**
 * Compile-time-safe identifiers of the {@link CveImpactWorkflow} parameters. The {@link #key()} is
 * what is persisted in {@code workflow_selection_params.name}.
 */
public enum CveImpactParam implements WorkflowParamName {

    /** Name of the {@code CI_ACTION_CVE_REPORT} deployment target that runs the scan job. */
    CVE_REPORT_TARGET("cveReportTarget"),

    /** Globs; when every changed file matches, no CI job is dispatched. */
    SKIP_PATH_PATTERNS("skipPathPatterns"),

    /** Lowest severity listed in the comment; lower rows are only counted. */
    MIN_SEVERITY("minSeverity"),

    /** Upper bound per uploaded report, in bytes. */
    MAX_REPORT_BYTES("maxReportBytes"),

    /** Post a "no change in vulnerabilities" comment when nothing changed. */
    COMMENT_WHEN_UNAFFECTED("commentWhenUnaffected"),

    /** Cap on the candidates the AI assesses per run. */
    MAX_AI_FINDINGS("maxAiFindings"),

    /** Cap on the AI agent's explore/verdict rounds. */
    MAX_TOOL_ROUNDS("maxToolRounds"),

    /** {@code none} or {@code request-changes-on-affected}. */
    FORMAL_DECISION("formalDecision"),

    /** Lowest severity of an affected finding that requests changes. */
    DECISION_MIN_SEVERITY("decisionMinSeverity");

    private final String key;

    CveImpactParam(String key) {
        this.key = key;
    }

    @Override
    public String key() {
        return key;
    }
}
