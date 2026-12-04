package org.remus.giteabot.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.ScanImportResult;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.security.report.ReportText;
import org.remus.giteabot.util.TextSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Stores one parsed report as a {@link SecurityScan} with its {@link VulnerabilityOccurrence}s and
 * keeps the {@link Vulnerability} catalogue up to date — in one transaction, so a failed import
 * leaves no partial rows.
 *
 * <p>The catalogue is deduplicated across aliases: a finding is filed under an existing row whose
 * primary ID or aliases share any of its IDs; the row's primary ID becomes the CVE once one is
 * known, its other IDs become aliases. Severity and CVSS score keep the highest value any scan
 * reported.</p>
 *
 * <p>Idempotent per run: the same report (same digest) again is a
 * {@link ScanImportResult.Outcome#DUPLICATE}, a different one a
 * {@link ScanImportResult.Outcome#CONFLICT}; neither writes anything.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecurityScanImportService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final SecurityScanRepository scanRepository;
    private final VulnerabilityRepository vulnerabilityRepository;
    private final VulnerabilityOccurrenceRepository occurrenceRepository;

    /** The scan already stored for this run, compared by digest; empty when there is none. */
    @Transactional(readOnly = true)
    public Optional<ScanImportResult> existing(ScanImportRequest request) {
        if (request.prWorkflowRunId() == null) {
            return Optional.empty();
        }
        return scanRepository.findByPrWorkflowRunId(request.prWorkflowRunId())
                .map(scan -> scan.getReportDigest().equals(request.reportDigest())
                        ? new ScanImportResult(ScanImportResult.Outcome.DUPLICATE, scan.getId(), scan.getFindingCount())
                        : new ScanImportResult(ScanImportResult.Outcome.CONFLICT, null, 0));
    }

    @Transactional
    public ScanImportResult importReport(ScanImportRequest request, ParsedScanReport report) {
        var existing = existing(request);
        if (existing.isPresent()) {
            return existing.get();
        }
        Instant now = Instant.now();
        SecurityScan scan = new SecurityScan();
        scan.setGitIntegrationId(request.gitIntegrationId());
        scan.setBotId(request.botId());
        scan.setRepoOwner(request.repoOwner());
        scan.setRepoName(request.repoName());
        scan.setProviderRepositoryId(request.providerRepositoryId());
        scan.setPrNumber(request.prNumber());
        scan.setPrWorkflowRunId(request.prWorkflowRunId());
        scan.setBranch(TextSupport.truncate(request.branch(), 255));
        scan.setCommitSha(request.commitSha());
        scan.setReportedCommitSha(report.reportedCommitSha());
        scan.setCommitMatches(commitMatches(request.commitSha(), report.reportedCommitSha()));
        scan.setToolName(report.toolName());
        scan.setToolVersion(report.toolVersion());
        scan.setReportFormat(report.format());
        scan.setReportDigest(request.reportDigest());
        scan.setStatus(report.truncated() ? ScanStatus.PARTIAL : ScanStatus.COMPLETE);
        scan.setSkippedCount(report.skippedCount());
        scan.setScannedAt(report.scannedAt());
        scan.setReceivedAt(now);
        scan = scanRepository.save(scan);

        Map<String, Vulnerability> catalogue = new HashMap<>();
        Set<String> stored = new HashSet<>();
        int count = 0;
        for (ScanFinding finding : report.findings()) {
            Vulnerability vulnerability = catalogue(finding, catalogue, now);
            String key = vulnerability.getId() + "|" + finding.purl() + "|" + finding.manifestPath();
            if (!stored.add(key)) {
                continue; // two report IDs resolved to one catalogue row at the same location
            }
            VulnerabilityOccurrence occurrence = new VulnerabilityOccurrence();
            occurrence.setScanId(scan.getId());
            occurrence.setVulnerabilityId(vulnerability.getId());
            occurrence.setEcosystem(finding.ecosystem());
            occurrence.setPackageNamespace(finding.packageNamespace());
            occurrence.setPackageName(finding.packageName());
            occurrence.setPurl(finding.purl());
            occurrence.setInstalledVersion(finding.installedVersion());
            occurrence.setFixedVersionsJson(finding.fixedVersions().isEmpty() ? null : toJson(finding.fixedVersions()));
            occurrence.setManifestPath(finding.manifestPath());
            occurrence.setDependencyScope(finding.dependencyScope());
            occurrence.setDirect(finding.direct());
            occurrence.setSeverityReported(finding.severity());
            occurrence.setAnalysisState(finding.analysisState());
            occurrenceRepository.save(occurrence);
            count++;
        }
        scan.setFindingCount(count);
        scanRepository.save(scan);
        log.info("Imported scan of {}@{} for run id={} ({} {}): {} finding(s), {} skipped{}",
                request.branch(), request.commitSha(), request.prWorkflowRunId(), report.format(), report.toolName(), count,
                report.skippedCount(), report.truncated() ? ", PARTIAL" : "");
        return new ScanImportResult(ScanImportResult.Outcome.CREATED, scan.getId(), count);
    }

    /** The catalogue row of a finding, created or merged; cached per import by every ID it carries. */
    private Vulnerability catalogue(ScanFinding finding, Map<String, Vulnerability> cache, Instant now) {
        Set<String> ids = finding.allIds();
        Vulnerability row = null;
        for (String id : ids) {
            row = cache.get(id);
            if (row != null) {
                break;
            }
        }
        if (row == null) {
            row = find(ids);
        }
        if (row == null) {
            row = new Vulnerability();
            row.setPrimaryId(ReportText.primaryOf(ids));
            row.setSeverity(VulnerabilitySeverity.UNKNOWN);
            row.setFirstSeenAt(now);
        }
        merge(row, finding, now);
        row = vulnerabilityRepository.save(row);
        cache.put(row.getPrimaryId(), row);
        for (String id : aliases(row)) {
            cache.put(id, row);
        }
        for (String id : ids) {
            cache.put(id, row);
        }
        return row;
    }

    private Vulnerability find(Set<String> ids) {
        List<Vulnerability> byPrimary = vulnerabilityRepository.findByPrimaryIdIn(ids);
        if (!byPrimary.isEmpty()) {
            return byPrimary.stream()
                    .min(Comparator.comparingInt(v -> rank(v.getPrimaryId())))
                    .orElseThrow();
        }
        for (String id : ids) {
            for (Vulnerability candidate : vulnerabilityRepository.findByAliasesJsonContaining("\"" + id + "\"")) {
                if (aliases(candidate).contains(id)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private void merge(Vulnerability row, ScanFinding finding, Instant now) {
        Set<String> all = new LinkedHashSet<>();
        all.add(row.getPrimaryId());
        all.addAll(aliases(row));
        all.addAll(finding.allIds());
        // Prefer a CVE as the primary ID, unless another catalogue row already owns it.
        String preferred = ReportText.primaryOf(all);
        if (!preferred.equals(row.getPrimaryId())
                && rank(preferred) < rank(row.getPrimaryId())
                && vulnerabilityRepository.findByPrimaryId(preferred).isEmpty()) {
            row.setPrimaryId(preferred);
        }
        all.remove(row.getPrimaryId());
        row.setAliasesJson(all.isEmpty() ? null : toJson(new ArrayList<>(all)));
        if (row.getTitle() == null && finding.title() != null) {
            row.setTitle(finding.title());
        }
        row.setSeverity(VulnerabilitySeverity.max(row.getSeverity(), finding.severity()));
        if (finding.cvssScore() != null
                && (row.getCvssScore() == null || finding.cvssScore().compareTo(row.getCvssScore()) > 0)) {
            row.setCvssScore(finding.cvssScore());
            row.setCvssVector(finding.cvssVector());
        } else if (row.getCvssVector() == null && finding.cvssVector() != null) {
            row.setCvssVector(finding.cvssVector());
        }
        if (finding.publishedAt() != null
                && (row.getPublishedAt() == null || finding.publishedAt().isBefore(row.getPublishedAt()))) {
            row.setPublishedAt(finding.publishedAt());
        }
        List<String> references = new ArrayList<>(fromJson(row.getReferencesJson()));
        for (String reference : finding.references()) {
            if (!references.contains(reference) && references.size() < 20) {
                references.add(reference);
            }
        }
        row.setReferencesJson(references.isEmpty() ? null : toJson(references));
        row.setLastSeenAt(now);
    }

    /** The aliases of a catalogue row (its primary ID excluded). */
    public static List<String> aliases(Vulnerability vulnerability) {
        return fromJson(vulnerability.getAliasesJson());
    }

    /** A JSON string array, or the empty list for {@code null} / unreadable values. */
    public static List<String> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> values = JSON.readValue(json, STRING_LIST);
            return values == null ? List.of() : values;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String toJson(List<String> values) {
        return JSON.writeValueAsString(values);
    }

    private static int rank(String id) {
        if (id == null) {
            return 3;
        }
        if (id.startsWith("CVE-")) {
            return 0;
        }
        return id.startsWith("GHSA-") ? 1 : 2;
    }

    /** {@code null} when the report names no commit; otherwise whether it is the expected one (prefix match). */
    static Boolean commitMatches(String expected, String reported) {
        if (reported == null || reported.isBlank()) {
            return null;
        }
        if (expected == null || expected.isBlank()) {
            return false;
        }
        String a = expected.strip().toLowerCase(Locale.ROOT);
        String b = reported.strip().toLowerCase(Locale.ROOT);
        return a.startsWith(b) || b.startsWith(a);
    }
}
