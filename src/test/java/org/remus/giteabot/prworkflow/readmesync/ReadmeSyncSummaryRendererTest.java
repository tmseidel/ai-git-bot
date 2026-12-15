package org.remus.giteabot.prworkflow.readmesync;

import org.remus.giteabot.util.GlobSet;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;

import java.nio.file.Path;
import java.util.List;
import org.remus.giteabot.config.BotLanguages;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.assertj.core.api.Assertions.assertThat;

class ReadmeSyncSummaryRendererTest {

    private ReadmeSyncToolContext ctx() {
        return new ReadmeSyncToolContext(Path.of("/tmp/ws"), GlobSet.of(List.of("README.md")));
    }

    @Test
    void completion_noChanges_includesExplanation() {
        String md = ReadmeSyncSummaryRenderer.renderCompletion(
                42, ctx(), false, null, "DONE — documentation already accurate.", null);
        assertTrue(md.contains("No documentation changes were needed"), md);
        assertTrue(md.contains("documentation already accurate"), md);
    }

    @Test
    void completion_listsAddedUpdatedDeleted() {
        ReadmeSyncToolContext ctx = ctx();
        ctx.recordCreated("doc/new.md");
        ctx.recordUpdated("README.md");
        ctx.recordDeleted("doc/old.md");

        String md = ReadmeSyncSummaryRenderer.renderCompletion(
                7, ctx, true, "and committed to `feature`", null, null);

        assertTrue(md.contains("Documentation was updated"), md);
        assertTrue(md.contains("`doc/new.md`"), md);
        assertTrue(md.contains("`README.md`"), md);
        assertTrue(md.contains("`doc/old.md`"), md);
        assertTrue(md.contains("Added"), md);
        assertTrue(md.contains("Updated"), md);
        assertTrue(md.contains("Deleted"), md);
    }

    @Test
    void completion_uncommittedShowsWarning() {
        ReadmeSyncToolContext ctx = ctx();
        ctx.recordUpdated("README.md");
        String md = ReadmeSyncSummaryRenderer.renderCompletion(1, ctx, false, null, null, null);
        assertTrue(md.contains("could not be committed"), md);
    }

    @Test
    void starting_listsPatternsAndLifecycle() {
        String md = ReadmeSyncSummaryRenderer.renderStarting(
                3, List.of("README.md", "doc/**/*.md"), SuiteLifecycleMode.COMMIT_TO_PR, null);
        assertTrue(md.contains("`README.md`"), md);
        assertTrue(md.contains("`doc/**/*.md`"), md);
        assertTrue(md.contains("commit-to-pr"), md);
    }

    @Test
    void skipped_and_failed_areDistinct() {
        assertTrue(ReadmeSyncSummaryRenderer.renderSkipped(1, "no diff", null).contains("Skipped"));
        String failed = ReadmeSyncSummaryRenderer.renderFailed(1, "boom", null);
        assertTrue(failed.contains("❌"), failed);
        assertFalse(failed.contains("Skipped"), failed);
    }

    @Test
    void failedDiff_keepsMarkdownContextFencesInsideTheCodeBlock() {
        String diff = "diff --git a/README.md b/README.md\n"
                + "@@ -1,3 +1,3 @@\n ```sh\n-old\n+new\n ```\n";

        String md = ReadmeSyncSummaryRenderer.renderFailedWithDiff(42, "PR is closed", diff, null);

        assertTrue(md.contains("\n````diff\n" + diff), md);
        assertTrue(md.endsWith("\n````\n"), md);
    }

    @Test
    void rendersTheFixedTextsInTheBotsLanguage() {
        ReadmeSyncToolContext ctx = ctx();
        ctx.recordUpdated("README.md");

        String md = ReadmeSyncSummaryRenderer.renderCompletion(7, ctx, false,
                BotLanguages.text("pl", "prWorkflow.common.committedTo", "`feature`"), null, "pl");

        assertThat(md)
                .startsWith("## 📝 " + BotLanguages.text("pl", "prWorkflow.readmeSync.title") + "\n")
                .contains(BotLanguages.text("pl", "prWorkflow.readmeSync.updated", "**PR #7**") + " "
                        + BotLanguages.text("pl", "prWorkflow.common.committedTo", "`feature`") + ".")
                .contains("**" + BotLanguages.text("pl", "prWorkflow.common.updated") + "** (1):\n- `README.md`")
                .contains("> ⚠️ " + BotLanguages.text("pl", "prWorkflow.common.notCommitted"))
                .doesNotContain("Documentation was updated", "could not be committed", "**Updated**");
        assertThat(ReadmeSyncSummaryRenderer.renderFailedWithDiff(7, "boom", "+x\n", "pl"))
                .contains(BotLanguages.text("pl", "prWorkflow.readmeSync.failed", "**PR #7**", "boom"))
                .contains(BotLanguages.text("pl", "prWorkflow.readmeSync.diffPreview") + ":")
                .doesNotContain("Generated documentation diff", "could not be completed");
    }
}
