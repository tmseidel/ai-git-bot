package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateMatch;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactVerdict;
import org.remus.giteabot.security.model.EvidenceLocation;
import org.remus.giteabot.security.model.EvidenceSide;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Server-side rules of the three cve-impact tools: candidate set, verdict values, evidence checks. */
class CveImpactToolExecutorTest {

    @TempDir
    Path workspace;

    private final CveImpactToolExecutor executor = new CveImpactToolExecutor();
    private CveImpactToolContext ctx;

    @BeforeEach
    void setUp() throws IOException {
        Path controller = workspace.resolve("src/main/java/acme/ImportController.java");
        Files.createDirectories(controller.getParent());
        Files.writeString(controller, "package acme;\nimport com.fasterxml.jackson.databind.ObjectMapper;\n"
                + "class ImportController {\n  Object parse(String body) { return new ObjectMapper().readTree(body); }\n}\n");
        ctx = new CveImpactToolContext(workspace,
                List.of(new CandidateMatch(CveImpactCandidateSelectorTest.JACKSON.withReference("O5-V1", 1),
                                List.of("+x:1: import")),
                        new CandidateMatch(CveImpactCandidateSelectorTest.SNAKEYAML.withReference("O5-V2", 2),
                                List.of())),
                List.of("O5-V1", "O5-V2", "O5-V9"),
                path -> "src/main/java/acme/Config.java".equals(path)
                        ? Optional.of("package acme;\nimport org.yaml.snakeyaml.Yaml;\nclass Config {}\n")
                        : Optional.empty());
    }

    private String verdict(String ref, String verdict, Object evidence) {
        return executor.execute(CveImpactToolExecutor.VERDICT, evidence == null
                ? Map.of("ref", ref, "verdict", verdict, "reasoning", "because")
                : Map.of("ref", ref, "verdict", verdict, "reasoning", "because", "evidence", evidence), ctx);
    }

    @Test
    void listsTheCandidatesAsJsonWithTheTitleAsData() {
        String out = executor.execute(CveImpactToolExecutor.CANDIDATES, Map.of(), ctx);

        assertThat(out).startsWith("OK: 2 candidate(s)")
                .contains("\"ref\":\"O5-V1\"", "\"package\":\"com.fasterxml.jackson.core:jackson-databind\"",
                        "\"version\":\"2.12.5\"", "\"title\":\"Deeply nested JSON\"");
    }

    @Test
    void affectedWithAnExistingHeadLineIsStored() {
        String out = verdict("o5-v1", "AFFECTED_BY_CHANGE",
                List.of("{\"path\":\"src/main/java/acme/ImportController.java\",\"line\":4,\"side\":\"HEAD\"}"));

        assertThat(out).startsWith("OK: O5-V1 stored as AFFECTED_BY_CHANGE");
        ImpactVerdict stored = ctx.verdicts().get("O5-V1");
        assertThat(stored.classification()).isEqualTo(ImpactClassification.AFFECTED_BY_CHANGE);
        assertThat(stored.decidedBy()).isEqualTo(ImpactDecider.AI);
        assertThat(stored.evidence()).containsExactly(
                new EvidenceLocation("src/main/java/acme/ImportController.java", 4, EvidenceSide.HEAD));
    }

    @Test
    void mitigatedWithABaseLineIsCheckedAgainstTheBaseCommit() {
        String out = verdict("O5-V2", "mitigated-by-change",
                "[{\"path\":\"src/main/java/acme/Config.java\",\"line\":2,\"side\":\"BASE\"}]");

        assertThat(out).startsWith("OK: O5-V2 stored as MITIGATED_BY_CHANGE");
        assertThat(ctx.verdicts().get("O5-V2").evidence()).containsExactly(
                new EvidenceLocation("src/main/java/acme/Config.java", 2, EvidenceSide.BASE));
    }

    @Test
    void aPositiveVerdictWithANonExistentFileBecomesNeedsHuman() {
        String out = verdict("O5-V1", "AFFECTED_BY_CHANGE",
                List.of(Map.of("path", "src/main/java/acme/Missing.java", "line", 3L, "side", "HEAD")));

        assertThat(out).contains("stored as NEEDS_HUMAN", "rejected evidence", "does not exist");
        assertThat(ctx.verdicts().get("O5-V1").classification()).isEqualTo(ImpactClassification.NEEDS_HUMAN);
        assertThat(ctx.verdicts().get("O5-V1").reasoning()).startsWith("Proposed AFFECTED_BY_CHANGE without verifiable evidence");
    }

    @Test
    void aPositiveVerdictWithALineBeyondTheFileBecomesNeedsHuman() {
        String out = verdict("O5-V1", "AFFECTED_BY_CHANGE",
                List.of(Map.of("path", "src/main/java/acme/ImportController.java", "line", 99L, "side", "HEAD")));

        assertThat(out).contains("stored as NEEDS_HUMAN", "ImportController.java:99 does not exist (5 lines at head)");
    }

    @Test
    void aPositiveVerdictWithoutEvidenceBecomesNeedsHuman() {
        assertThat(verdict("O5-V2", "MITIGATED_BY_CHANGE", null)).contains("stored as NEEDS_HUMAN");
        assertThat(ctx.verdicts().get("O5-V2").classification()).isEqualTo(ImpactClassification.NEEDS_HUMAN);
    }

    @Test
    void evidenceOutsideTheCheckoutIsRejected() {
        String out = verdict("O5-V1", "AFFECTED_BY_CHANGE",
                List.of(Map.of("path", "../../etc/passwd", "line", 1L, "side", "HEAD")));

        assertThat(out).contains("stored as NEEDS_HUMAN", "not a path inside the repository");
    }

    @Test
    void anUnknownReferenceIsRejected() {
        assertThat(verdict("O5-V77", "NOT_AFFECTED", null)).startsWith("ERROR: unknown reference 'O5-V77'");
        assertThat(ctx.verdicts()).isEmpty();
    }

    @Test
    void aReferenceOverTheLimitIsRejected() {
        assertThat(verdict("O5-V9", "AFFECTED_BY_CHANGE", null))
                .startsWith("ERROR: O5-V9 is over this run's AI limit");
        assertThat(ctx.verdicts()).isEmpty();
    }

    @Test
    void anUnknownVerdictIsRejected() {
        assertThat(verdict("O5-V1", "MARK_SAFE", null)).startsWith("ERROR: 'verdict' must be one of");
    }

    @Test
    void notAffectedNeedsNoEvidence() {
        assertThat(verdict("O5-V1", "NOT_AFFECTED", null)).startsWith("OK: O5-V1 stored as NOT_AFFECTED");
        assertThat(ctx.verdicts().get("O5-V1").decidedBy()).isEqualTo(ImpactDecider.AI);
    }

    @Test
    void completeStoresOpenCandidatesAsNotAssessed() {
        verdict("O5-V1", "NOT_AFFECTED", null);

        String out = executor.execute(CveImpactToolExecutor.COMPLETE, Map.of(), ctx);

        assertThat(out).contains("1 candidate(s) without a verdict stored as NEEDS_HUMAN");
        assertThat(ctx.completed()).isTrue();
        ImpactVerdict open = ctx.verdicts().get("O5-V2");
        assertThat(open.classification()).isEqualTo(ImpactClassification.NEEDS_HUMAN);
        assertThat(open.decidedBy()).isEqualTo(ImpactDecider.SYSTEM);
    }

    @Test
    void notAffectedCanBeRecordedForSeveralCandidatesAtOnceEachWithItsOwnReasoning() {
        String out = executor.execute(CveImpactToolExecutor.VERDICT, Map.of("verdict", "NOT_AFFECTED", "items", List.of(
                Map.of("ref", "O5-V1", "reasoning", "No XsltView anywhere; the change only adds CSS."),
                Map.of("ref", "o5-v2", "reasoning", "No DIGEST authenticator is configured."),
                Map.of("ref", "O5-V9", "reasoning", "over the limit"))), ctx);

        assertThat(out).startsWith("OK: 2 candidate(s) stored as NOT_AFFECTED: O5-V1, O5-V2")
                .contains("rejected: O5-V9 is over this run's AI limit", "every candidate has a verdict");
        assertThat(ctx.verdicts()).containsOnlyKeys("O5-V1", "O5-V2");
        assertThat(ctx.verdicts().get("O5-V1").reasoning()).isEqualTo("No XsltView anywhere; the change only adds CSS.");
        assertThat(ctx.verdicts().get("O5-V2").reasoning()).isEqualTo("No DIGEST authenticator is configured.");
        assertThat(ctx.verdicts().values()).allSatisfy(v -> {
            assertThat(v.classification()).isEqualTo(ImpactClassification.NOT_AFFECTED);
            assertThat(v.decidedBy()).isEqualTo(ImpactDecider.AI);
        });
    }

    @Test
    void itemsAlsoComeAsJsonTextAndAnItemWithoutReasoningStaysOpen() {
        String out = executor.execute(CveImpactToolExecutor.VERDICT, Map.of("verdict", "NEEDS_HUMAN",
                "items", "[{\"ref\":\"O5-V1\",\"reasoning\":\"unclear\"},{\"ref\":\"O5-V2\",\"reasoning\":\" \"}]"), ctx);

        assertThat(out).startsWith("OK: 1 candidate(s) stored as NEEDS_HUMAN: O5-V1")
                .contains("O5-V2 has no 'reasoning'", "1 candidate(s) still open");
        assertThat(ctx.verdicts()).containsOnlyKeys("O5-V1");
    }

    @Test
    void positiveVerdictsCannotBeRecordedInBulkAndSharedReasoningIsRefused() {
        String bulk = executor.execute(CveImpactToolExecutor.VERDICT, Map.of("verdict", "AFFECTED_BY_CHANGE",
                "items", List.of(Map.of("ref", "O5-V1", "reasoning", "x"))), ctx);
        String shared = executor.execute(CveImpactToolExecutor.VERDICT, Map.of("refs", List.of("O5-V1", "O5-V2"),
                "verdict", "NOT_AFFECTED", "reasoning", "x"), ctx);

        assertThat(bulk).startsWith("ERROR: AFFECTED_BY_CHANGE needs its own evidence per candidate");
        assertThat(shared).startsWith("ERROR: 'refs' is not supported: give every candidate its own reasoning");
        assertThat(ctx.verdicts()).isEmpty();
    }
}
