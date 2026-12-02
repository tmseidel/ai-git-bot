package org.remus.giteabot.prworkflow.cveimpact.model;

/**
 * Outcome of one report upload, mapped onto the HTTP response by the upload endpoint.
 *
 * @param status   what happened
 * @param scanId   the stored scan, when there is one
 * @param findings stored findings of that scan
 * @param message  explanation for error statuses; never contains the run secret
 */
public record ReportIntakeResult(Status status, Long scanId, int findings, String message) {

    public enum Status {
        /** 202: a new scan was stored. */
        ACCEPTED,
        /** 200: the same report was already stored for this run and role. */
        ALREADY_RECEIVED,
        /** 401: unknown run, wrong secret or wrong signature. */
        UNAUTHORIZED,
        /** 409: the run is terminal, or a different report was stored for the role. */
        CONFLICT,
        /** 413: the body exceeds the configured limit. */
        TOO_LARGE,
        /** 400: unknown role, unreadable report, or a run that is not a CVE scan. */
        BAD_REQUEST
    }

    public static ReportIntakeResult of(Status status, String message) {
        return new ReportIntakeResult(status, null, 0, message);
    }
}
