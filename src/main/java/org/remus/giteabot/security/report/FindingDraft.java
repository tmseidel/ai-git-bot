package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.PackageCoordinates;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Mutable collector a parser fills while reading one finding; {@link #toFinding()} normalises it
 * and rejects it when the vulnerability ID or the package is missing.
 */
final class FindingDraft {

    final Set<String> ids = new LinkedHashSet<>();
    String primaryId;
    String title;
    VulnerabilitySeverity severity = VulnerabilitySeverity.UNKNOWN;
    BigDecimal cvssScore;
    String cvssVector;
    Instant publishedAt;
    final Set<String> references = new LinkedHashSet<>();
    String ecosystem;
    String packageNamespace;
    String packageName;
    String purl;
    String installedVersion;
    final List<String> fixedVersions = new ArrayList<>();
    String manifestPath;
    String dependencyScope;
    Boolean direct;
    String analysisState;

    void addId(String id) {
        String normalized = ReportText.normalizeId(id);
        if (normalized != null) {
            ids.add(normalized);
        }
    }

    void addIdsIn(String text) {
        ids.addAll(ReportText.idsIn(text));
    }

    void addReference(String url) {
        String safe = ReportText.httpUrl(url);
        if (safe != null && references.size() < ReportText.MAX_REFERENCES) {
            references.add(safe);
        }
    }

    void addFixedVersion(String version) {
        String clipped = ReportText.clipLine(version, ReportText.MAX_VERSION);
        if (clipped != null && !fixedVersions.contains(clipped)
                && fixedVersions.size() < ReportText.MAX_FIXED_VERSIONS) {
            fixedVersions.add(clipped);
        }
    }

    void raiseSeverity(VulnerabilitySeverity candidate) {
        severity = VulnerabilitySeverity.max(severity, candidate);
    }

    void raiseScore(BigDecimal score, String vector) {
        if (score == null || score.signum() <= 0 || score.compareTo(BigDecimal.TEN) > 0) {
            return;
        }
        if (cvssScore == null || score.compareTo(cvssScore) > 0) {
            cvssScore = score.setScale(1, RoundingMode.HALF_UP);
            cvssVector = ReportText.clipLine(vector, 255);
        }
    }

    /** Takes package identity from a purl unless the parser already set it. */
    void applyPurl(String rawPurl) {
        PackageCoordinates coordinates = ReportText.parsePurl(rawPurl);
        if (coordinates == null) {
            return;
        }
        purl = rawPurl.strip();
        if (ecosystem == null) {
            ecosystem = coordinates.type();
        }
        if (packageName == null) {
            packageNamespace = coordinates.namespace();
            packageName = coordinates.name();
        }
        if (installedVersion == null) {
            installedVersion = coordinates.version();
        }
    }

    /** Sets name (and namespace) from a scanner's full package name like {@code group:artifact}. */
    void applyFullName(String fullName) {
        if (fullName == null || fullName.isBlank() || packageName != null) {
            return;
        }
        String type = ecosystem != null ? ecosystem : ReportText.ecosystemOfManifest(manifestPath);
        String[] parts = ReportText.splitName(type, fullName);
        packageNamespace = parts[0];
        packageName = parts[1];
    }

    /** The normalised finding, or {@code null} when it lacks a vulnerability ID or a package. */
    ScanFinding toFinding() {
        String id = primaryId != null ? ReportText.normalizeId(primaryId) : ReportText.primaryOf(ids);
        if (id == null || packageName == null || packageName.isBlank()) {
            return null;
        }
        Set<String> aliases = new LinkedHashSet<>(ids);
        aliases.remove(id);
        aliases.removeIf(alias -> alias == null || alias.length() > ReportText.MAX_ID);
        String manifest = manifestPath == null ? ReportText.UNKNOWN_LOCATION : manifestPath;
        String type = ecosystem != null ? ecosystem : ReportText.ecosystemOfManifest(manifest);
        String name = ReportText.clipLine(packageName, ReportText.MAX_NAME);
        String namespace = ReportText.clipLine(packageNamespace, ReportText.MAX_NAME);
        String version = ReportText.clipLine(installedVersion, ReportText.MAX_VERSION);
        String packageUrl = purl != null ? ReportText.clipLine(purl, ReportText.MAX_PURL)
                : ReportText.buildPurl(type, namespace, name, version);
        return new ScanFinding(
                ReportText.clip(id, ReportText.MAX_ID),
                aliases,
                ReportText.clipLine(title, ReportText.MAX_TITLE),
                severity,
                cvssScore,
                cvssVector,
                publishedAt,
                List.copyOf(references),
                type,
                namespace,
                name,
                packageUrl,
                version,
                fixedVersions,
                manifest,
                dependencyScope,
                direct,
                ReportText.clipLine(analysisState, 32));
    }
}
