package org.remus.giteabot.security.model;

/** Completeness of a stored scan. */
public enum ScanStatus {
    /** Every finding of the report was imported (malformed ones are counted as skipped). */
    COMPLETE,
    /**
     * The report exceeded the finding limit and was cut off. A partial scan never proves that a
     * vulnerability is gone.
     */
    PARTIAL
}
