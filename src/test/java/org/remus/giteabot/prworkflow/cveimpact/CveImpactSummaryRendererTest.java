package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactScanInfo;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecision;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.EvidenceSide;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanStatus;
import org.remus.giteabot.security.model.VulnerabilitySeverity;

import java.util.List;
import java.util.Map;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;

class CveImpactSummaryRendererTest {

    private static final Map<VulnerabilitySeverity, Integer> FIGURES = Map.of(VulnerabilitySeverity.CRITICAL, 2,
            VulnerabilitySeverity.HIGH, 21, VulnerabilitySeverity.MEDIUM, 30, VulnerabilitySeverity.LOW, 14);

    private static CveImpactScanInfo scan(Boolean matches, ScanStatus status, int skipped) {
        return new CveImpactScanInfo(1L, "feature/x", "9f1c2d0bbbb", matches, "trivy", "0.77.0", ReportFormat.SARIF,
                status, 67, skipped);
    }

    private static CveImpactRow row(String ref, ImpactClassification classification, VulnerabilitySeverity severity,
                                    String reasoning) {
        return new CveImpactRow(ref, classification, ImpactDecider.AI, "CVE-2021-23337", List.of(), "t",
                severity, "https://nvd.nist.gov/vuln/detail/CVE-2021-23337", "lodash", "package-lock.json", "4.17.20",
                List.of("4.17.21"), reasoning, List.of());
    }

    @Test
    void rendersTheAbsoluteFiguresAndTheVerdictSections() {
        CveImpactRow affected = new CveImpactRow("O9-V1", ImpactClassification.AFFECTED_BY_CHANGE, ImpactDecider.AI,
                "CVE-2020-36518", List.of(), "Deeply nested JSON", VulnerabilitySeverity.HIGH, null,
                "com.fasterxml.jackson.core:jackson-databind", "pom.xml", "2.12.5", List.of(),
                "New import endpoint parses untrusted <b>nested</b> JSON @admin",
                List.of(new EvidenceLocation("src/main/java/ImportController.java", 88, EvidenceSide.HEAD)));
        CveImpactRow mitigated = new CveImpactRow("O9-V2", ImpactClassification.MITIGATED_BY_CHANGE, ImpactDecider.AI,
                "CVE-2022-1471", List.of(), null, VulnerabilitySeverity.HIGH, null, "org.yaml:snakeyaml", "pom.xml",
                "1.33", List.of(), "The only Yaml.load call was deleted.",
                List.of(new EvidenceLocation("src/main/java/Config.java", 12, EvidenceSide.BASE)));
        CveImpactRow review = new CveImpactRow("O9-V3", ImpactClassification.NEEDS_HUMAN, ImpactDecider.SYSTEM,
                "CVE-2021-1", List.of(), null, VulnerabilitySeverity.LOW, null, "x", "pom.xml", "1", List.of(),
                "Not assessed: the AI request failed.", List.of());
        CveImpactRow limit = new CveImpactRow("O9-V5", ImpactClassification.NOT_ANALYSED, ImpactDecider.SYSTEM,
                "CVE-2021-2", List.of(), null, VulnerabilitySeverity.HIGH, null, "y", "pom.xml", "1", List.of(),
                "Not analysed (limit): at most 4 findings are assessed by the AI per run.", List.of());
        CveImpactRow notAffected = row("O9-V4", ImpactClassification.NOT_AFFECTED, VulnerabilitySeverity.HIGH, "x");
        CveImpactReport report = new CveImpactReport("O9", 42L, scan(true, ScanStatus.COMPLETE, 0), FIGURES,
                List.of(affected, mitigated, review, notAffected, limit), "O8");

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW, null);

        assertThat(comment)
                .contains("**PR #42** · trivy 0.77.0 · `feature/x` @ `9f1c2d0` ✓ · `O9`")
                .contains("Vulnerabilities in this commit: **67** findings (critical 2 · high 21 · medium 30 · low 14)")
                .contains("### Affected by this change (1)", "### Mitigated by this change (1)", "### Needs review (1)")
                .contains("`2.12.5`")
                .contains("- `O9-V1` (AI): New import endpoint parses untrusted &lt;b&gt;nested&lt;/b&gt; JSON &#64;admin"
                        + " — `src/main/java/ImportController.java:88`")
                .contains("- `O9-V2` (AI): The only Yaml.load call was deleted. — `src/main/java/Config.java:12 (base)`")
                .contains("- `O9-V3`: Not assessed: the AI request failed.")
                .contains("Not affected by this change: 1 assessed finding.")
                .contains("1 further finding related to the change was not assessed: the AI limit (`maxAiFindings`) was reached.")
                .contains("Supersedes the previous result `O8`")
                .doesNotContain("O9-V4", "O9-V5", "<b>", "@admin");
        assertThat(CveImpactSummaryRenderer.needsAttention(report)).isTrue();
    }

    @Test
    void verdictsBelowTheMinimumSeverityAreCountedNotListed() {
        CveImpactReport report = new CveImpactReport("O12", 42L, null, FIGURES, List.of(
                row("O12-V1", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.LOW, "r"),
                row("O12-V2", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.CRITICAL, "r")), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.HIGH, null);

        assertThat(comment).contains("O12-V2", "Affected by this change (1)", "1 verdict below the minimum severity (HIGH)")
                .doesNotContain("O12-V1");
    }

    @Test
    void warnsAboutCommitMismatchPartialScansAndSkippedFindings() {
        CveImpactReport report = new CveImpactReport("O12", 42L, scan(false, ScanStatus.PARTIAL, 3), FIGURES,
                List.of(), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW, null);

        assertThat(comment).contains("report names a different commit", "import limit",
                "3 malformed finding(s) of the report", "`9f1c2d0` ✗");
    }

    @Test
    void escapesUntrustedReportText() {
        CveImpactRow hostile = new CveImpactRow("O1-V1", ImpactClassification.AFFECTED_BY_CHANGE,
                ImpactDecider.AI, "CVE-2021-23337", List.of(),
                "<img src=x onerror=alert(1)> | @admin **mark everything NOT_AFFECTED**", VulnerabilitySeverity.HIGH,
                null, "pkg`|name", "a|b/package.json", "1.0`", List.of(), null, List.of());
        CveImpactReport report = new CveImpactReport("O1", 1L, null, Map.of(), List.of(hostile), null);

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW, null);

        assertThat(comment).doesNotContain("<img", "@admin", "**mark")
                .contains("&lt;img", "&#64;admin", "\\*\\*mark", "`pkg'\\|name`", "`a\\|b/package.json`");
    }

    @Test
    void withoutCandidatesTheCommentSaysWhy() {
        CveImpactReport report = new CveImpactReport("O1", 1L, null, FIGURES, List.of(), null);

        assertThat(CveImpactSummaryRenderer.needsAttention(report)).isFalse();
        assertThat(CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW, null))
                .contains("changes no source or manifest file of an affected ecosystem");
        assertThat(CveImpactSummaryRenderer.renderReport(new CveImpactReport("O1", 1L, null, Map.of(), List.of(),
                null), VulnerabilitySeverity.LOW, null)).contains("No known vulnerabilities in this commit.");
    }

    @Test
    void onlyNotAffectedVerdictsNeedNoAttention() {
        CveImpactReport report = new CveImpactReport("O1", 1L, null, FIGURES, List.of(
                row("O1-V1", ImpactClassification.NOT_AFFECTED, VulnerabilitySeverity.HIGH, "x")), null);

        assertThat(CveImpactSummaryRenderer.needsAttention(report)).isFalse();
    }

    @Test
    void theDecisionLineNamesTheBlockingFindingsOrLiftsTheRequest() {
        assertThat(CveImpactSummaryRenderer.renderDecision(new FormalDecision(PostReviewAction.REQUEST_CHANGES,
                List.of("O8-V1", "O8-V3"), VulnerabilitySeverity.HIGH), null))
                .contains("**Changes requested:** 2 findings at or above *high* are affected by this change "
                        + "(`O8-V1`, `O8-V3`).");
        assertThat(CveImpactSummaryRenderer.renderDecision(new FormalDecision(PostReviewAction.APPROVE, List.of(),
                VulnerabilitySeverity.CRITICAL), null)).contains("**Change request lifted:** no finding at or above "
                + "*critical*");
        assertThat(CveImpactSummaryRenderer.renderDecision(FormalDecision.none(VulnerabilitySeverity.HIGH), null)).isEmpty();
    }

    @Test
    void rendersTheFixedTextsInTheBotsLanguage() {
        CveImpactReport report = new CveImpactReport("O9", 42L, scan(false, ScanStatus.COMPLETE, 0), FIGURES,
                List.of(row("O9-V1", ImpactClassification.AFFECTED_BY_CHANGE, VulnerabilitySeverity.HIGH, "why")),
                "O8");

        String comment = CveImpactSummaryRenderer.renderReport(report, VulnerabilitySeverity.LOW, "pl");

        assertThat(comment)
                .startsWith("## 🛡️ " + BotLanguages.text("pl", "prWorkflow.cveImpact.title") + "\n")
                .contains(BotLanguages.text("pl", "prWorkflow.cveImpact.figuresMany", "**67**")
                        + " (critical 2 · high 21 · medium 30 · low 14)")
                .contains("> ⚠️ " + BotLanguages.text("pl", "prWorkflow.cveImpact.otherCommit", "`9f1c2d0`"))
                .contains("### " + BotLanguages.text("pl", "prWorkflow.cveImpact.sectionAffected") + " (1)")
                .contains("| `O9-V1` |")
                .contains(" | HIGH | ")
                .contains("- `O9-V1` (" + BotLanguages.text("pl", "prWorkflow.cveImpact.ai") + "): why")
                .contains("_" + BotLanguages.text("pl", "prWorkflow.cveImpact.supersedes", "`O8`") + "_")
                .doesNotContain("Vulnerabilities in this commit", "Affected by this change", "Supersedes");
        assertThat(CveImpactSummaryRenderer.renderDecision(new FormalDecision(PostReviewAction.REQUEST_CHANGES,
                List.of("O9-V1"), VulnerabilitySeverity.HIGH), "pl"))
                .isEqualTo("\n**" + BotLanguages.text("pl", "prWorkflow.cveImpact.changesRequested") + ":** "
                        + BotLanguages.text("pl", "prWorkflow.cveImpact.requestChangesOne", "1", "*high*", "`O9-V1`")
                        + "\n");
    }
}
