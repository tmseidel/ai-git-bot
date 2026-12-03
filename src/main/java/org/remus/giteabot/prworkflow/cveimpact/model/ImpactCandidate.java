package org.remus.giteabot.prworkflow.cveimpact.model;

import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

/**
 * One finding of the pull request's head scan as the candidate selection and the AI assessment see
 * it. All values come from the stored scan rows, never from the model.
 *
 * @param occurrenceId     the {@code vulnerability_occurrences} row
 * @param catalogueId      its {@code vulnerabilities} row
 * @param reference        public reference ({@code O1234-V3}); {@code null} until the output is stored
 * @param ordinal          entry ordinal within the output; the scan order before that
 * @param vulnerabilityId  catalogue primary ID (CVE preferred)
 * @param aliases          further IDs
 * @param title            catalogue title (report text, untrusted); may be {@code null}
 * @param severity         catalogue severity
 * @param ecosystem        purl type ({@code maven}, {@code npm}, ...); may be {@code null}
 * @param packageNamespace namespace / group; may be {@code null}
 * @param packageName      package name
 * @param version          installed version
 * @param manifestPath     location
 */
public record ImpactCandidate(Long occurrenceId,
                              Long catalogueId,
                              String reference,
                              int ordinal,
                              String vulnerabilityId,
                              List<String> aliases,
                              String title,
                              VulnerabilitySeverity severity,
                              String ecosystem,
                              String packageNamespace,
                              String packageName,
                              String version,
                              String manifestPath) {

    public ImpactCandidate {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        severity = severity == null ? VulnerabilitySeverity.UNKNOWN : severity;
    }

    /** This candidate as stored under {@code reference} with entry {@code ordinal}. */
    public ImpactCandidate withReference(String reference, int ordinal) {
        return new ImpactCandidate(occurrenceId, catalogueId, reference, ordinal, vulnerabilityId, aliases, title,
                severity, ecosystem, packageNamespace, packageName, version, manifestPath);
    }

    /** Package display name: {@code group:artifact} for Maven, {@code namespace/name} otherwise. */
    public String displayPackage() {
        if (packageNamespace == null || packageNamespace.isBlank()) {
            return packageName;
        }
        return packageNamespace + ("maven".equalsIgnoreCase(ecosystem) ? ":" : "/") + packageName;
    }
}
