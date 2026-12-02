package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

/**
 * One stored impact entry with the catalogue and occurrence data the comment shows.
 *
 * @param reference      public reference, e.g. {@code O1234-V3}
 * @param classification outcome class
 * @param decidedBy      comparison or AI
 * @param vulnerabilityId catalogue primary ID (CVE preferred)
 * @param aliases        further IDs
 * @param title          catalogue title (report text); may be {@code null}
 * @param severity       catalogue severity (highest reported)
 * @param referenceUrl   first advisory URL ({@code http(s)} only); may be {@code null}
 * @param packageName    package display name (with namespace)
 * @param manifestPath   location
 * @param baseVersion    version in base; {@code null} when absent there
 * @param headVersion    version in head; {@code null} when absent there
 * @param fixedVersions  versions that fix it, as reported
 * @param reasoning      server-written explanation; may be {@code null}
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
                           String baseVersion,
                           String headVersion,
                           List<String> fixedVersions,
                           String reasoning) {

    public CveImpactRow {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        fixedVersions = fixedVersions == null ? List.of() : List.copyOf(fixedVersions);
    }
}
