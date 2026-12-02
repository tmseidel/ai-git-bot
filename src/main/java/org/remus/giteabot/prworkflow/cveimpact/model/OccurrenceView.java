package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.Set;

/**
 * One stored finding as the comparison sees it.
 *
 * @param occurrenceId     the {@code vulnerability_occurrences} row
 * @param vulnerabilityId  its catalogue row
 * @param ids              the catalogue row's primary ID and aliases
 * @param packageKey       package identity without version (lower case)
 * @param packageName      the package name (without namespace), for display and manifest lookups
 * @param manifestPath     location
 * @param installedVersion installed version; may be {@code null}
 * @param severity         reported severity
 */
public record OccurrenceView(Long occurrenceId,
                             Long vulnerabilityId,
                             Set<String> ids,
                             String packageKey,
                             String packageName,
                             String manifestPath,
                             String installedVersion,
                             VulnerabilitySeverity severity) {

    public OccurrenceView {
        ids = ids == null ? Set.of() : Set.copyOf(ids);
        severity = severity == null ? VulnerabilitySeverity.UNKNOWN : severity;
    }

    /** Whether both describe the same vulnerability (same catalogue row, or a shared ID / alias). */
    public boolean sameVulnerability(OccurrenceView other) {
        if (vulnerabilityId != null && vulnerabilityId.equals(other.vulnerabilityId)) {
            return true;
        }
        return ids.stream().anyMatch(other.ids::contains);
    }

    /** Whether both sit in the same package at the same location. */
    public boolean sameLocation(OccurrenceView other) {
        return packageKey.equals(other.packageKey) && manifestPath.equals(other.manifestPath);
    }
}
