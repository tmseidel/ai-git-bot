package org.remus.giteabot.prworkflow.i18n;

import org.remus.giteabot.util.GlobSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;

import java.nio.file.Path;
import java.util.List;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;

class I18nCoverageSummaryRendererTest {

    @Test
    void renderStarting_listsPatternsBaselineAndLifecycle() {
        String out = I18nCoverageSummaryRenderer.renderStarting(
                7L, List.of("i18n/*.json"), "en", SuiteLifecycleMode.COMMIT_TO_PR, null);
        assertThat(out).contains("PR #7")
                .contains("`i18n/*.json`")
                .contains("`en`")
                .contains("commit-to-pr");
    }

    @Test
    void renderCompletion_listsChangedFiles(@TempDir Path ws) {
        I18nCoverageToolContext ctx = new I18nCoverageToolContext(ws, GlobSet.of(List.of("i18n/*.json")));
        ctx.recordCreated("i18n/de.json");
        ctx.recordUpdated("i18n/fr.json");
        ctx.recordDeleted("i18n/obsolete.json");

        String out = I18nCoverageSummaryRenderer.renderCompletion(
                7L, ctx, null, true, "and committed to `feature/x`", null, null);

        assertThat(out).contains("i18n/de.json")
                .contains("i18n/fr.json")
                .contains("i18n/obsolete.json")
                .contains("Added")
                .contains("Updated")
                .contains("Deleted");
    }

    @Test
    void renderCompletion_noChanges() {
        String out = I18nCoverageSummaryRenderer.renderCompletion(
                7L, null, null, false, null, "All locale files in sync.", null);
        assertThat(out).contains("No translation changes were needed")
                .contains("All locale files in sync.");
    }

    @Test
    void renderSkippedAndFailed() {
        assertThat(I18nCoverageSummaryRenderer.renderSkipped(7L, "no patterns", null))
                .contains("Skipped").contains("no patterns");
        assertThat(I18nCoverageSummaryRenderer.renderFailed(7L, "boom", null))
                .contains("❌").contains("boom");
    }

    @Test
    void rendersTheFixedTextsInTheBotsLanguage() {
        String out = I18nCoverageSummaryRenderer.renderCompletion(7L, null,
                new I18nCoverageDetector.Report(List.of()), false, null, "expl", "pl");

        assertThat(out)
                .startsWith("## 🌍 " + BotLanguages.text("pl", "prWorkflow.i18nCoverage.title") + "\n")
                .contains(BotLanguages.text("pl", "prWorkflow.i18nCoverage.noChanges", "**PR #7**") + " "
                        + BotLanguages.text("pl", "prWorkflow.i18nCoverage.inSync"))
                .contains("> expl")
                .doesNotContain("No translation changes", "are in sync with the baseline");
        assertThat(I18nCoverageSummaryRenderer.renderStarting(7L, List.of(), null,
                SuiteLifecycleMode.COMMIT_TO_PR, "pl"))
                .contains("- " + BotLanguages.text("pl", "prWorkflow.i18nCoverage.baselineLocale") + ": _("
                        + BotLanguages.text("pl", "prWorkflow.i18nCoverage.implicitBaseline") + ")_")
                .contains("_(" + BotLanguages.text("pl", "prWorkflow.common.noneConfigured") + ")_")
                .doesNotContain("Checking translation coverage", "none configured", "implicit default");
    }
}
