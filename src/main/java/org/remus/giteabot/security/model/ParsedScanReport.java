package org.remus.giteabot.security.model;

import java.time.Instant;
import java.util.List;

/**
 * A parsed scan report.
 *
 * @param format            detected format
 * @param toolName          scanner name; may be {@code null}
 * @param toolVersion       scanner version; may be {@code null}
 * @param reportedCommitSha commit the report names (e.g. SARIF {@code versionControlProvenance});
 *                          {@code null} when it names none
 * @param scannedAt         when the scan ran, if the report says; may be {@code null}
 * @param findings          the findings that could be read
 * @param skippedCount      malformed findings that were skipped
 * @param truncated         {@code true} when the report had more findings than the import limit
 */
public record ParsedScanReport(
        ReportFormat format,
        String toolName,
        String toolVersion,
        String reportedCommitSha,
        Instant scannedAt,
        List<ScanFinding> findings,
        int skippedCount,
        boolean truncated) {

    public ParsedScanReport {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }
}
