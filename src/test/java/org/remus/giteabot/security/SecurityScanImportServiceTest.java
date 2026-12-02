package org.remus.giteabot.security;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.entity.Vulnerability;
import org.remus.giteabot.security.entity.VulnerabilityOccurrence;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.ScanImportResult;
import org.remus.giteabot.security.model.ScanRole;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class SecurityScanImportServiceTest {

    private static final AtomicLong RUN_IDS = new AtomicLong(900_000);

    @Autowired private SecurityScanImportService importService;
    @Autowired private SecurityScanRepository scanRepository;
    @Autowired private VulnerabilityRepository vulnerabilityRepository;
    @Autowired private VulnerabilityOccurrenceRepository occurrenceRepository;

    private static ScanImportRequest request(long runId, ScanRole role, String digest) {
        return new ScanImportRequest(1L, 2L, "acme", "web", null, 42L, runId, role, "abc1234def", digest);
    }

    private static ScanFinding finding(String id, Set<String> aliases, String pkg, String version, String manifest,
                                       VulnerabilitySeverity severity) {
        return new ScanFinding(id, aliases, "title of " + id, severity, new BigDecimal("7.2"), null, null,
                List.of("https://example.org/" + id), "npm", null, pkg, "pkg:npm/" + pkg + "@" + version, version,
                List.of(), manifest, null, null, null);
    }

    private static ParsedScanReport report(List<ScanFinding> findings) {
        return new ParsedScanReport(ReportFormat.SARIF, "Trivy", "0.57.0", "abc1234", null, findings, 1, false);
    }

    @Test
    void everyFindingBecomesOneOccurrenceAndAliasesShareOneCatalogueRow() {
        String cve = "CVE-2031-" + RUN_IDS.incrementAndGet();
        String ghsa = "GHSA-" + suffix();
        long baseRun = RUN_IDS.incrementAndGet();
        long headRun = RUN_IDS.incrementAndGet();

        ScanImportResult base = importService.importReport(request(baseRun, ScanRole.BASE, "d1"), report(List.of(
                finding(cve, Set.of(), "lodash", "4.17.20", "package-lock.json", VulnerabilitySeverity.HIGH),
                finding(cve, Set.of(), "lodash", "4.17.20", "web/package-lock.json", VulnerabilitySeverity.HIGH))));
        ScanImportResult head = importService.importReport(request(headRun, ScanRole.HEAD, "d2"), report(List.of(
                finding(ghsa, Set.of(cve), "lodash", "4.17.20", "package-lock.json", VulnerabilitySeverity.CRITICAL))));

        assertThat(base.outcome()).isEqualTo(ScanImportResult.Outcome.CREATED);
        assertThat(base.findings()).isEqualTo(2);
        List<VulnerabilityOccurrence> baseRows = occurrenceRepository.findByScanIdOrderByIdAsc(base.scanId());
        assertThat(baseRows).hasSize(2).allSatisfy(o -> {
            assertThat(o.getPurl()).isEqualTo("pkg:npm/lodash@4.17.20");
            assertThat(o.getManifestPath()).isNotBlank();
        });
        List<VulnerabilityOccurrence> headRows = occurrenceRepository.findByScanIdOrderByIdAsc(head.scanId());
        assertThat(headRows).singleElement()
                .satisfies(o -> assertThat(o.getVulnerabilityId()).isEqualTo(baseRows.getFirst().getVulnerabilityId()));

        Vulnerability row = vulnerabilityRepository.findById(baseRows.getFirst().getVulnerabilityId()).orElseThrow();
        assertThat(row.getPrimaryId()).isEqualTo(cve);
        assertThat(SecurityScanImportService.aliases(row)).containsExactly(ghsa);
        assertThat(row.getSeverity()).isEqualTo(VulnerabilitySeverity.CRITICAL);
        assertThat(row.getLastSeenAt()).isAfterOrEqualTo(row.getFirstSeenAt());

        SecurityScan stored = scanRepository.findById(base.scanId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(ScanStatus.COMPLETE);
        assertThat(stored.getSkippedCount()).isEqualTo(1);
        assertThat(stored.getCommitMatches()).isTrue();
    }

    @Test
    void aGhsaSeenFirstBecomesTheCveOnceItIsKnown() {
        String cve = "CVE-2031-" + RUN_IDS.incrementAndGet();
        String ghsa = "GHSA-" + suffix();
        ScanImportResult first = importService.importReport(request(RUN_IDS.incrementAndGet(), ScanRole.BASE, "g1"),
                report(List.of(finding(ghsa, Set.of(), "minimist", "1.2.5", "package-lock.json", VulnerabilitySeverity.HIGH))));
        importService.importReport(request(RUN_IDS.incrementAndGet(), ScanRole.HEAD, "g2"),
                report(List.of(finding(cve, Set.of(ghsa), "minimist", "1.2.5", "package-lock.json", VulnerabilitySeverity.HIGH))));

        Long vulnerabilityId = occurrenceRepository.findByScanIdOrderByIdAsc(first.scanId()).getFirst().getVulnerabilityId();
        Vulnerability row = vulnerabilityRepository.findById(vulnerabilityId).orElseThrow();
        assertThat(row.getPrimaryId()).isEqualTo(cve);
        assertThat(SecurityScanImportService.aliases(row)).containsExactly(ghsa);
    }

    @Test
    void theSameReportTwiceForTheSameRunAndRoleIsStoredOnce() {
        long runId = RUN_IDS.incrementAndGet();
        String cve = "CVE-2031-" + RUN_IDS.incrementAndGet();
        ParsedScanReport report = report(List.of(
                finding(cve, Set.of(), "lodash", "4.17.20", "package-lock.json", VulnerabilitySeverity.HIGH)));

        ScanImportResult first = importService.importReport(request(runId, ScanRole.HEAD, "same"), report);
        ScanImportResult again = importService.importReport(request(runId, ScanRole.HEAD, "same"), report);
        ScanImportResult other = importService.importReport(request(runId, ScanRole.HEAD, "different"), report);

        assertThat(first.outcome()).isEqualTo(ScanImportResult.Outcome.CREATED);
        assertThat(again.outcome()).isEqualTo(ScanImportResult.Outcome.DUPLICATE);
        assertThat(again.scanId()).isEqualTo(first.scanId());
        assertThat(other.outcome()).isEqualTo(ScanImportResult.Outcome.CONFLICT);
        assertThat(scanRepository.findByPrWorkflowRunId(runId)).hasSize(1);
    }

    @Test
    void aFailedImportLeavesNoPartialRows() {
        long runId = RUN_IDS.incrementAndGet();
        String cve = "CVE-2031-" + RUN_IDS.incrementAndGet();
        // The second finding has no package name: the NOT NULL column fails the insert mid-import.
        ScanFinding broken = new ScanFinding("CVE-2031-" + RUN_IDS.incrementAndGet(), Set.of(), null,
                VulnerabilitySeverity.LOW, null, null, null, List.of(), "npm", null, null, "pkg:npm/x@1", "1",
                List.of(), "package-lock.json", null, null, null);
        ParsedScanReport report = report(List.of(
                finding(cve, Set.of(), "lodash", "4.17.20", "package-lock.json", VulnerabilitySeverity.HIGH), broken));
        long vulnerabilitiesBefore = vulnerabilityRepository.count();

        assertThatThrownBy(() -> importService.importReport(request(runId, ScanRole.BASE, "boom"), report))
                .isInstanceOf(RuntimeException.class);

        assertThat(scanRepository.findByPrWorkflowRunId(runId)).isEmpty();
        assertThat(vulnerabilityRepository.findByPrimaryId(cve)).isEmpty();
        assertThat(vulnerabilityRepository.count()).isEqualTo(vulnerabilitiesBefore);
    }

    @Test
    void comparesReportedCommitsByPrefix() {
        assertThat(SecurityScanImportService.commitMatches("abc1234def", "abc1234")).isTrue();
        assertThat(SecurityScanImportService.commitMatches("abc1234def", "fff")).isFalse();
        assertThat(SecurityScanImportService.commitMatches("abc1234def", null)).isNull();
    }

    /** A syntactically valid, unique GHSA body (alphabet 23456789cfghjmpqrvwx). */
    private static String suffix() {
        String alphabet = "23456789cfghjmpqrvwx";
        long n = RUN_IDS.incrementAndGet();
        StringBuilder sb = new StringBuilder();
        for (int group = 0; group < 3; group++) {
            if (group > 0) {
                sb.append('-');
            }
            for (int i = 0; i < 4; i++) {
                sb.append(alphabet.charAt((int) (n % alphabet.length())));
                n /= alphabet.length();
            }
        }
        return sb.toString();
    }
}
