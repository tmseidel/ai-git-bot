package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

/**
 * One stored verdict with the catalogue and occurrence data the comment shows.
 *
 * @param reference       public reference, e.g. {@code O1234-V3}
 * @param classification  the verdict
 * @param decidedBy       AI or the workflow
 * @param vulnerabilityId catalogue primary ID (CVE preferred)
 * @param aliases         further IDs
 * @param title           catalogue title (report text); may be {@code null}
 * @param severity        catalogue severity (highest reported)
 * @param referenceUrl    first advisory URL ({@code http(s)} only); may be {@code null}
 * @param packageName     package display name (with namespace)
 * @param manifestPath    location
 * @param version         installed version in the head commit; may be {@code null}
 * @param fixedVersions   versions that fix it, as reported
 * @param reasoning       explanation: model-written for AI verdicts, server-written otherwise; may be
 *                        {@code null}
 * @param evidence        verified source locations of an AI verdict; empty otherwise
 */
public record CveImpactRow(String reference,
                           ImpactClassification classification,
                           ImpactDecider decidedBy,
                           String vulnerabilityId,
                           List<String> aliases,
                           String title,
                           VulnerabilitySeverity severity,
                           String referenceUrl,
                           String packageName,
                           String manifestPath,
                           String version,
                           List<String> fixedVersions,
                           String reasoning,
                           List<EvidenceLocation> evidence) {

    public CveImpactRow {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        fixedVersions = fixedVersions == null ? List.of() : List.copyOf(fixedVersions);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
