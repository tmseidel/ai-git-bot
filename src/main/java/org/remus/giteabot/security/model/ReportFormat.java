package org.remus.giteabot.security.model;

/** Formats of uploaded scan reports, detected from the document's root keys. */
public enum ReportFormat {
    /** SARIF 2.1.0 (Trivy, Grype, osv-scanner, Snyk). */
    SARIF,
    /** CycloneDX 1.4–1.6 JSON with a {@code vulnerabilities} array. */
    CYCLONEDX,
    /** osv-scanner's native JSON output. */
    OSV_JSON
}
