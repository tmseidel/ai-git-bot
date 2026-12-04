package org.remus.giteabot.security.report;

import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Accumulates the findings of one report: counts malformed ones as skipped, merges duplicates of
 * the same vulnerability, package and location (their aliases are united), and stops importing at
 * the finding limit.
 */
final class FindingCollector {

    private final int maxFindings;
    private final Map<String, ScanFinding> findings = new LinkedHashMap<>();
    private int skipped;
    private boolean truncated;

    FindingCollector(int maxFindings) {
        this.maxFindings = Math.max(0, maxFindings);
    }

    void add(FindingDraft draft) {
        ScanFinding finding;
        try {
            finding = draft.toFinding();
        } catch (RuntimeException e) {
            finding = null;
        }
        if (finding == null) {
            skipped++;
            return;
        }
        String key = finding.vulnerabilityId() + "|" + finding.purl() + "|" + finding.manifestPath();
        ScanFinding existing = findings.get(key);
        if (existing != null) {
            findings.put(key, merge(existing, finding));
            return;
        }
        if (findings.size() >= maxFindings) {
            truncated = true;
            return;
        }
        findings.put(key, finding);
    }

    /** Counts a finding the parser could not even read as a draft. */
    void skip() {
        skipped++;
    }

    ParsedScanReport toReport(ReportFormat format, String toolName, String toolVersion,
                              String reportedCommitSha, Instant scannedAt) {
        return new ParsedScanReport(format,
                ReportText.clipLine(toolName, ReportText.MAX_TOOL),
                ReportText.clipLine(toolVersion, ReportText.MAX_TOOL_VERSION),
                ReportText.isCommitSha(reportedCommitSha) ? reportedCommitSha.strip() : null,
                scannedAt,
                new ArrayList<>(findings.values()),
                skipped,
                truncated);
    }

    private static ScanFinding merge(ScanFinding a, ScanFinding b) {
        Set<String> aliases = new LinkedHashSet<>(a.aliases());
        aliases.addAll(b.aliases());
        aliases.remove(a.vulnerabilityId());
        List<String> references = new ArrayList<>(a.references());
        b.references().stream().filter(r -> !references.contains(r)).forEach(references::add);
        List<String> fixed = new ArrayList<>(a.fixedVersions());
        b.fixedVersions().stream().filter(v -> !fixed.contains(v)).forEach(fixed::add);
        return new ScanFinding(a.vulnerabilityId(), aliases,
                a.title() != null ? a.title() : b.title(),
                VulnerabilitySeverity.max(a.severity(), b.severity()),
                a.cvssScore() != null ? a.cvssScore() : b.cvssScore(),
                a.cvssVector() != null ? a.cvssVector() : b.cvssVector(),
                a.publishedAt() != null ? a.publishedAt() : b.publishedAt(),
                references.subList(0, Math.min(references.size(), ReportText.MAX_REFERENCES)),
                a.ecosystem(), a.packageNamespace(), a.packageName(), a.purl(), a.installedVersion(),
                fixed, a.manifestPath(), a.dependencyScope(),
                a.direct() != null ? a.direct() : b.direct(),
                a.analysisState() != null ? a.analysisState() : b.analysisState());
    }
}
