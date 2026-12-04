package org.remus.giteabot.security.model;

/** Who decided a {@link ImpactClassification}. */
public enum ImpactDecider {
    /** The AI assessment (positive verdicts with verified evidence). */
    AI,
    /** The workflow itself: a candidate that was not assessed (limit, AI failure, no checkout). */
    SYSTEM
}
