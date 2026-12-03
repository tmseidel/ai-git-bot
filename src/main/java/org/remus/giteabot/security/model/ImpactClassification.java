package org.remus.giteabot.security.model;

/**
 * The verdict on one vulnerability finding of a pull request's head scan, as stored in
 * {@code cve_impact_entries}: does the pull request's change alter the exposure? The comment lists
 * the classes in this order.
 */
public enum ImpactClassification {
    /**
     * The change makes the software affected: it adds a call path into the vulnerable component,
     * enables the affected feature, removes a mitigation, or adds / changes the dependency into a
     * vulnerable version.
     */
    AFFECTED_BY_CHANGE,
    /** The change removes the call path or adds an effective mitigation. */
    MITIGATED_BY_CHANGE,
    /** An AI verdict without valid evidence, or a candidate the AI could not assess (failure, budget). */
    NEEDS_HUMAN,
    /** The change does not alter the exposure; only counted. */
    NOT_AFFECTED,
    /** A candidate beyond {@code maxAiFindings}, so never given to the AI; only counted. */
    NOT_ANALYSED
}
