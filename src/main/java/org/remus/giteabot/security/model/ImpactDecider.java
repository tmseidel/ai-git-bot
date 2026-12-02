package org.remus.giteabot.security.model;

/** Who decided a {@link ImpactClassification}. */
public enum ImpactDecider {
    /** The deterministic base/head comparison of scanner output. */
    COMPARISON,
    /** The AI reachability assessment (with evidence). */
    AI
}
