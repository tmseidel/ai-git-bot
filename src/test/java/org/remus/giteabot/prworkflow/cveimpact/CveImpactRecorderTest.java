package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactCandidate;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactVerdict;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.security.SecurityScanImportService;
import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.EvidenceSide;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.ParsedScanReport;
import org.remus.giteabot.security.model.ReportFormat;
import org.remus.giteabot.security.model.ScanFinding;
import org.remus.giteabot.security.model.ScanImportRequest;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** Findings, stored candidates, verdicts and the reloaded report against the real schema. */
@SpringBootTest
@ActiveProfiles("test")
class CveImpactRecorderTest {

    private static final AtomicLong IDS = new AtomicLong(950_000);

    @Autowired private SecurityScanImportService importService;
    @Autowired private CveImpactRecorder recorder;

    private static ScanFinding finding(String id, VulnerabilitySeverity severity, String group, String artifact,
                                       String version) {
        return new ScanFinding(id, Set.of(), "title of " + id, severity, new BigDecimal("7.5"), null,
                null, List.of(), "maven", group, artifact, "pkg:maven/" + group + "/" + artifact + "@" + version,
                version, List.of("9.9"), "pom.xml", null, null, null);
    }

    private Long importScan(long runId, List<ScanFinding> findings) {
        return importService.importReport(
                new ScanImportRequest(1L, 2L, "acme", "web", null, 42L, runId, "feature/x", "abc1234def", "d-" + runId),
                new ParsedScanReport(ReportFormat.SARIF, "Trivy", "0.77.0", null, null, findings, 1, false)).scanId();
    }

    @Test
    void candidatesAreStoredPendingAndAVerdictReplacesThatStateOnce() {
        long run = IDS.incrementAndGet();
        String jacksonId = "CVE-2041-" + IDS.incrementAndGet();
        String yamlId = "CVE-2041-" + IDS.incrementAndGet();
        String lowId = "CVE-2041-" + IDS.incrementAndGet();
        Long scan = importScan(run, List.of(
                finding(jacksonId, VulnerabilitySeverity.HIGH, "com.fasterxml.jackson.core", "jackson-databind", "2.12.5"),
                finding(yamlId, VulnerabilitySeverity.HIGH, "org.yaml", "snakeyaml", "1.33"),
                finding(lowId, VulnerabilitySeverity.LOW, "org.acme", "acme-lib", "1.0")));

        List<ImpactCandidate> findings = recorder.findings(scan);
        assertThat(findings).hasSize(3).allSatisfy(f -> assertThat(f.reference()).isNull());
        assertThat(findings.getFirst()).satisfies(c -> {
            assertThat(c.vulnerabilityId()).isEqualTo(jacksonId);
            assertThat(c.displayPackage()).isEqualTo("com.fasterxml.jackson.core:jackson-databind");
            assertThat(c.version()).isEqualTo("2.12.5");
        });

        CandidateSelection selection = new CandidateSelection(
                List.of(new CandidateMatch(findings.get(0), List.of()), new CandidateMatch(findings.get(1), List.of())),
                List.of(findings.get(2)));
        CveImpactRecorder.StoredOutput output = recorder.record(new CveImpactRecorder.OutputScope(1L, 2L, "acme",
                "web", null, 42L, run, "dev", "Add import"), scan, selection, "Not analysed (limit): at most 2.");
        String jacksonRef = output.reference() + "-V1";
        assertThat(output.selection().selected()).extracting(m -> m.candidate().reference())
                .containsExactly(jacksonRef, output.reference() + "-V2");
        assertThat(output.selection().overLimit()).extracting(ImpactCandidate::reference)
                .containsExactly(output.reference() + "-V3");
        assertThat(recorder.entryReferences(output.id())).hasSize(3);

        EvidenceLocation evidence = new EvidenceLocation("src/main/java/acme/ImportController.java", 4, EvidenceSide.HEAD);
        recorder.applyVerdicts(output.id(), Map.of(
                jacksonRef, new ImpactVerdict(ImpactClassification.AFFECTED_BY_CHANGE, ImpactDecider.AI,
                        "New endpoint parses untrusted JSON.", List.of(evidence)),
                output.reference() + "-V2", new ImpactVerdict(ImpactClassification.NOT_AFFECTED, ImpactDecider.AI,
                        "Unrelated change.", List.of())));
        // A second application cannot overwrite an AI verdict.
        recorder.applyVerdicts(output.id(), Map.of(jacksonRef, ImpactVerdict.notAssessed("late")));

        CveImpactReport report = recorder.load(output.id(), scan);
        assertThat(report.totalFindings()).isEqualTo(3);
        assertThat(report.figures()).containsEntry(VulnerabilitySeverity.HIGH, 2).containsEntry(VulnerabilitySeverity.LOW, 1);
        assertThat(report.scan().branch()).isEqualTo("feature/x");
        assertThat(report.scan().commitSha()).isEqualTo("abc1234def");
        CveImpactRow affected = report.rows().getFirst();
        assertThat(affected.classification()).isEqualTo(ImpactClassification.AFFECTED_BY_CHANGE);
        assertThat(affected.decidedBy()).isEqualTo(ImpactDecider.AI);
        assertThat(affected.reasoning()).isEqualTo("New endpoint parses untrusted JSON.");
        assertThat(affected.evidence()).containsExactly(evidence);
        assertThat(affected.version()).isEqualTo("2.12.5");
        assertThat(affected.fixedVersions()).containsExactly("9.9");
        assertThat(report.rows().get(1).classification()).isEqualTo(ImpactClassification.NOT_AFFECTED);
        CveImpactRow overLimit = report.rows().get(2);
        assertThat(overLimit.classification()).isEqualTo(ImpactClassification.NOT_ANALYSED);
        assertThat(overLimit.decidedBy()).isEqualTo(ImpactDecider.SYSTEM);
        assertThat(overLimit.reasoning()).isEqualTo("Not analysed (limit): at most 2.");
        assertThat(recorder.scanOfRun(run)).hasValueSatisfying(s -> assertThat(s.getWorkflowOutputId())
                .isEqualTo(output.id()));
    }

    @Test
    void aChangeRequestIsPendingUntilTheWorkflowPostsAnotherDecisionOnThatPullRequest() {
        Long first = importScan(IDS.incrementAndGet(), List.of());
        Long second = importScan(IDS.incrementAndGet(), List.of());
        Long third = importScan(IDS.incrementAndGet(), List.of());
        CveImpactRecorder.OutputScope scope = new CveImpactRecorder.OutputScope(1L, 2L, "ACME", "web", null, 42L,
                null, null, null);
        CveImpactRecorder.OutputScope otherPr = new CveImpactRecorder.OutputScope(1L, 2L, "acme", "web", null, 43L,
                null, null, null);

        recorder.recordDecision(first, PostReviewAction.REQUEST_CHANGES);
        assertThat(recorder.changeRequestPending(scope, third)).isTrue();
        assertThat(recorder.changeRequestPending(otherPr, third)).isFalse();
        assertThat(recorder.changeRequestPending(scope, first)).isFalse();

        recorder.recordDecision(second, PostReviewAction.APPROVE);
        assertThat(recorder.changeRequestPending(scope, third)).isFalse();
    }
}
