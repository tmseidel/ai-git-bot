package org.remus.giteabot.prworkflow.unittest;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.unittest.coverage.CoverageResult;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestCase;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestCaseStatus;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestOutcome;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;

class UnitTestSummaryRendererTest {

    private UnitTestSuite suiteWith(UnitTestCaseStatus status) {
        UnitTestSuite suite = new UnitTestSuite();
        suite.setFramework(UnitTestFramework.MAVEN);
        UnitTestCase c = new UnitTestCase();
        c.setPath("src/test/java/FooTest.java");
        c.setLastStatus(status);
        suite.addCase(c);
        return suite;
    }

    @Test
    void rendersPassingSuiteWithCoverageDelta() {
        UnitTestOutcome outcome = UnitTestOutcome.passed("1/1 passed", 1,
                CoverageResult.of(85, 100), "ok");
        String md = UnitTestSummaryRenderer.render(suiteWith(UnitTestCaseStatus.PASSED), outcome,
                CoverageResult.of(80, 100), null);
        assertThat(md).contains("AI Unit Tests");
        assertThat(md).contains("passed");
        assertThat(md).contains("85.0%");
        assertThat(md).contains("baseline 80.0%");
        assertThat(md).contains("`src/test/java/FooTest.java`");
    }

    @Test
    void rendersFailingSuiteWithRunnerOutput() {
        UnitTestOutcome outcome = UnitTestOutcome.failed("runner exited with code 1", 2, 2,
                CoverageResult.unknown(), "stack trace here");
        String md = UnitTestSummaryRenderer.render(suiteWith(UnitTestCaseStatus.FAILED), outcome,
                CoverageResult.unknown(), null);
        assertThat(md).contains("failed");
        assertThat(md).contains("Runner output");
        assertThat(md).contains("stack trace here");
    }

    @Test
    void renderStartingMentionsFramework() {
        assertThat(UnitTestSummaryRenderer.renderStarting(7, UnitTestFramework.PYTEST, null))
                .contains("pytest");
    }

    @Test
    void rendersTheFixedTextsInTheBotsLanguage() {
        UnitTestOutcome outcome = UnitTestOutcome.failed("runner exited with code 1", 2, 1,
                CoverageResult.of(70, 100), "stack trace here");

        String md = UnitTestSummaryRenderer.render(suiteWith(UnitTestCaseStatus.FAILED), outcome,
                CoverageResult.of(80, 100), "pl");

        assertThat(md)
                .startsWith("## 🧪 " + BotLanguages.text("pl", "prWorkflow.unitTest.title") + "\n")
                .contains("⚠️ **" + BotLanguages.text("pl", "prWorkflow.unitTest.someFailed", "1", "2")
                        + "** runner exited with code 1")
                .contains("**" + BotLanguages.text("pl", "prWorkflow.unitTest.coverage") + ":** 70.0% ("
                        + BotLanguages.text("pl", "prWorkflow.unitTest.vsBaseline", "-10.0%", "80.0%") + ")")
                .contains("<summary>" + BotLanguages.text("pl", "prWorkflow.unitTest.runnerOutput") + "</summary>")
                .endsWith("*" + BotLanguages.text("pl", "prWorkflow.unitTest.footer") + "*")
                .doesNotContain("AI Unit Tests", "generated test(s) failed", "Runner output", "review before merging");
    }
}
