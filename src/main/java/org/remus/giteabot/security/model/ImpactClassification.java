package org.remus.giteabot.security.model;

/**
 * What a pull request does to one vulnerability at one location, as stored in
 * {@code cve_impact_entries}. The comment lists the classes in this order.
 */
public enum ImpactClassification {
    /** Found in head only: a new package, or a version change into an affected range. */
    INTRODUCED_BY_DEPENDENCY,
    /** Found in both with the same version; the PR adds a call path to the vulnerable code (AI). */
    NEWLY_REACHABLE,
    /** Found in both; the PR changed the version, but the new one is still affected. */
    STILL_AFFECTED,
    /** Found in base only; the package is still present in head with another version. */
    FIXED_BY_UPGRADE,
    /** Found in base only; the package is gone from that location in head. */
    FIXED_BY_REMOVAL,
    /** Found in both with the same version; the PR removes the call path or adds a mitigation (AI). */
    MITIGATED_IN_CODE,
    /** An AI verdict without valid evidence, or a candidate that was not assessed. */
    NEEDS_HUMAN,
    /** Found in both, nothing relevant changed; only counted. */
    UNCHANGED;

    /** Whether the PR makes the software affected (the classes a formal decision can block on). */
    public boolean isIntroduction() {
        return this == INTRODUCED_BY_DEPENDENCY || this == NEWLY_REACHABLE;
    }

    /** Whether the PR removes the vulnerability from that location. */
    public boolean isFix() {
        return this == FIXED_BY_UPGRADE || this == FIXED_BY_REMOVAL || this == MITIGATED_IN_CODE;
    }
}
