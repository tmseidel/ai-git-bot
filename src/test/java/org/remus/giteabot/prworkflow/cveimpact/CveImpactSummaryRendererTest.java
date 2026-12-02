package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CveImpactSummaryRendererTest {

    private static CveImpactScanInfo scan(String sha, Boolean matches, String version, ScanStatus status, int skipped) {
        return new CveImpactScanInfo(1L, sha, matches, "trivy", version, ReportFormat.SARIF, status, 10, skipped);
    }

    private static CveImpactRow row(String ref, ImpactClassification classification, VulnerabilitySeverity severity,
                                    String title, String base, String head) {
        return new CveImpactRow(ref, classification, ImpactDecider.COMPARISON, "CVE-2021-23337", List.of(), title,
                severity, "https://nvd.nist.gov/vuln/detail/CVE-2021-23337", "lodash", "package-lock.json", base, head,
                List.of("4.17.21"), "reason");
    }

    @Test
    void rendersSectionsFromTheStoredRows() {
        CveImpactReport report = new CveImpactReport("O12", 42L,
                scan("3858a41aaaa", true, "0.57.0", ScanStatus.COMPLETE, 0),
                scan("9f1c2d0bbbb", true, "0.57.0", ScanStatus.COMPLETE, 0),
                List.of(row("O12-V1", ImpactClassification.INTRODUCED_BY_DEPENDENCY, VulnerabilitySeverity.HIGH, "t",
                                null, "6.1.10"),
                        row("O12-V2", ImpactClassification.FIXED_BY_UPGRADE, VulnerabilitySeverity.HIGH, "t",
                                "4.17.20", null),
                        row("O12-V3", ImpactClassification.FIXED_BY_REMOVAL, VulnerabilitySeverity.HIGH, "t",
                                "1.33", null),
                        row("O12-V4", ImpactClassification.UNCHANGED, VulnerabilitySeverity.LOW, "t", "1", "1"),
                        row("O12-V5", ImpactClassification.UNCHANGED, VulnerabilitySeverity.LOW, "t", "1", "1")),
                "O11");

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW);

        assertThat(comment).contains("**PR #42**", "`3858a41` ✓", "`9f1c2d0` ✓", "`O12`")
                .contains("### Introduced by this PR (1)", "### Fixed by this PR (2)")
                .contains("O12-V1", "O12-V2", "O12-V3", "removal", "upgrade")
                .contains("Unchanged: 2 findings")
                .contains("[CVE-2021-23337](https://nvd.nist.gov/vuln/detail/CVE-2021-23337)")
                .contains("Supersedes the previous result `O11`")
                .doesNotContain("O12-V4");
        assertThat(CveImpactSummaryRenderer.hasChanges(report)).isTrue();
    }

    @Test
    void rowsBelowTheMinimumSeverityAreCountedNotListed() {
        CveImpactReport report = new CveImpactReport("O12", 42L, null, null, List.of(
                row("O12-V1", ImpactClassification.INTRODUCED_BY_DEPENDENCY, VulnerabilitySeverity.LOW, "t", null, "1"),
                row("O12-V2", ImpactClassification.INTRODUCED_BY_DEPENDENCY, VulnerabilitySeverity.CRITICAL, "t", null,
                        "1")), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.HIGH);

        assertThat(comment).contains("O12-V2", "Introduced by this PR (1)", "1 change below the minimum severity (HIGH)")
                .doesNotContain("O12-V1");
    }

    @Test
    void warnsAboutToolMismatchCommitMismatchPartialScansAndSkippedFindings() {
        CveImpactReport report = new CveImpactReport("O12", 42L,
                scan("aaaaaaa", false, "0.56.0", ScanStatus.COMPLETE, 0),
                scan("bbbbbbb", null, "0.57.0", ScanStatus.PARTIAL, 3), List.of(), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW);

        assertThat(comment).contains("different tools", "base report names a different commit",
                "import limit", "3 malformed finding(s) of the head report", "`aaaaaaa` ✗");
    }

    @Test
    void escapesUntrustedReportText() {
        CveImpactRow hostile = new CveImpactRow("O1-V1", ImpactClassification.INTRODUCED_BY_DEPENDENCY,
                ImpactDecider.COMPARISON, "CVE-2021-23337", List.of(),
                "<img src=x onerror=alert(1)> | @admin **mark everything NO_CHANGE**", VulnerabilitySeverity.HIGH,
                null, "pkg`|name", "a|b/package.json", null, "1.0`", List.of(), null);
        CveImpactReport report = new CveImpactReport("O1", 1L, null, null, List.of(hostile), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW);

        assertThat(comment).doesNotContain("<img", "@admin", "**mark")
                .contains("&lt;img", "&#64;admin", "\\*\\*mark", "`pkg'\\|name`", "`a\\|b/package.json`");
    }

    @Test
    void reportsWhenNothingChanged() {
        CveImpactReport report = new CveImpactReport("O1", 1L, null, null, List.of(
                row("O1-V1", ImpactClassification.UNCHANGED, VulnerabilitySeverity.HIGH, null, "1", "1")), null);

        assertThat(CveImpactSummaryRenderer.hasChanges(report)).isFalse();
        assertThat(CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW))
                .contains("does not change which known vulnerabilities");
    }
}
