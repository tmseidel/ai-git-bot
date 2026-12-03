package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanStatus;

/**
 * What the comment says about the scan.
 *
 * @param scanId        the scan row
 * @param branch        the scanned branch; may be {@code null}
 * @param commitSha     the commit the scan was expected to cover
 * @param commitMatches whether the report named that commit; {@code null} when it named none
 * @param toolName      scanner; may be {@code null}
 * @param toolVersion   scanner version; may be {@code null}
 * @param format        report format
 * @param status        complete or partial
 * @param findingCount  stored findings
 * @param skippedCount  malformed findings that were skipped
 */
public record CveImpactScanInfo(Long scanId,
                                String branch,
                                String commitSha,
                                Boolean commitMatches,
                                String toolName,
                                String toolVersion,
                                ReportFormat format,
                                ScanStatus status,
                                int findingCount,
                                int skippedCount) {
}
