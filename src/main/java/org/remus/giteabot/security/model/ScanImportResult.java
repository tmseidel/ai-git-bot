package org.remus.giteabot.security.model;

/**
 * Outcome of importing one report.
 *
 * @param outcome  what happened
 * @param scanId   the stored (or already stored) scan; {@code null} on {@link Outcome#CONFLICT}
 * @param findings number of stored occurrences of that scan
 */
public record ScanImportResult(Outcome outcome, Long scanId, int findings) {

    public enum Outcome {
        /** A new scan was stored. */
        CREATED,
        /** The same report (same digest) was already stored for this run and role. */
        DUPLICATE,
        /** A different report was already stored for this run and role. */
        CONFLICT
    }
}
