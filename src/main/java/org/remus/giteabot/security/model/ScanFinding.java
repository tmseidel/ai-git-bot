package org.remus.giteabot.security.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One vulnerability finding of an uploaded report, normalised across report formats. All text
 * comes from the report and is untrusted: the parsers truncate it and keep only {@code http(s)}
 * references.
 *
 * @param vulnerabilityId  the scanner's ID for the vulnerability (CVE, GHSA, GO, PYSEC, ...)
 * @param aliases          further IDs of the same vulnerability; never {@code null}
 * @param title            short description; may be {@code null}
 * @param severity         reported severity; never {@code null}
 * @param cvssScore        highest reported CVSS base score; may be {@code null}
 * @param cvssVector       CVSS vector of that score; may be {@code null}
 * @param publishedAt      publication date; may be {@code null}
 * @param references       advisory URLs ({@code http(s)} only); never {@code null}
 * @param ecosystem        package ecosystem / purl type ({@code npm}, {@code maven}, ...); may be {@code null}
 * @param packageNamespace purl namespace (Maven group, npm scope, Go module prefix); may be {@code null}
 * @param packageName      package name without namespace and version
 * @param purl             package URL including the version
 * @param installedVersion the affected installed version; may be {@code null}
 * @param fixedVersions    versions that fix it; never {@code null}
 * @param manifestPath     repository-relative manifest / lock file the package was found in
 * @param dependencyScope  {@code runtime}, {@code dev}, {@code test} or {@code unknown}
 * @param direct           whether it is a direct dependency; {@code null} when unknown
 * @param analysisState    the report's own analysis state (e.g. CycloneDX VEX); may be {@code null}
 */
public record ScanFinding(
        String vulnerabilityId,
        Set<String> aliases,
        String title,
        VulnerabilitySeverity severity,
        BigDecimal cvssScore,
        String cvssVector,
        Instant publishedAt,
        List<String> references,
        String ecosystem,
        String packageNamespace,
        String packageName,
        String purl,
        String installedVersion,
        List<String> fixedVersions,
        String manifestPath,
        String dependencyScope,
        Boolean direct,
        String analysisState) {

    public ScanFinding {
        aliases = aliases == null ? Set.of() : Set.copyOf(aliases);
        references = references == null ? List.of() : List.copyOf(references);
        fixedVersions = fixedVersions == null ? List.of() : List.copyOf(fixedVersions);
        severity = severity == null ? VulnerabilitySeverity.UNKNOWN : severity;
        dependencyScope = dependencyScope == null ? "unknown" : dependencyScope;
    }

    /** The vulnerability ID followed by its aliases, without duplicates. */
    public Set<String> allIds() {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(vulnerabilityId);
        ids.addAll(aliases);
        return ids;
    }

    /** The comparison key of the package: see {@link #packageKey(String, String, String)}. */
    public String packageKey() {
        return packageKey(ecosystem, packageNamespace, packageName);
    }

    /**
     * Package identity without version, lower-cased: {@code group:artifact} for Maven,
     * {@code namespace/name} otherwise, the plain name without a namespace.
     */
    public static String packageKey(String ecosystem, String namespace, String name) {
        String base = name == null ? "" : name;
        if (namespace != null && !namespace.isBlank()) {
            String separator = "maven".equalsIgnoreCase(ecosystem) ? ":" : "/";
            base = namespace + separator + base;
        }
        return base.toLowerCase(Locale.ROOT);
    }
}
