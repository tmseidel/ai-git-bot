package org.remus.giteabot.prworkflow.e2e;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestCase;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestSuite;
import org.remus.giteabot.prworkflow.e2e.model.E2eTestFramework;
import org.remus.giteabot.prworkflow.e2e.model.PrTestCaseStatus;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.e2e.promotion.SuitePromotionService;
import org.remus.giteabot.prworkflow.e2e.runner.TestSuiteOutcome;
import org.remus.giteabot.prworkflow.e2e.runner.TestSuiteOutcomeStatus;

import java.util.List;
import java.util.Locale;

/**
 * Renders the Markdown comment posted to the PR at the end of an
 * {@code E2ETestWorkflow} run. Pure / side-effect-free so it can be unit-
 * tested without spinning up Spring; the workflow handles the actual HTTP
 * POST to the repository.
 *
 * <p>The fixed texts are in the bot's response language ({@code language}, English when
 * {@code null}); status tokens, framework and lifecycle keys and commands stay untranslated.</p>
 */
public final class E2eTestSummaryRenderer {

    private E2eTestSummaryRenderer() {
    }

    public static String render(PrTestSuite suite, TestSuiteOutcome outcome, String previewUrl,
                                String language) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("## ").append(t(language, "prWorkflow.e2e.runTitle", suite.getPrNumber())).append('\n');
        sb.append('\n');
        sb.append("**").append(t(language, "prWorkflow.e2e.framework")).append(":** `")
                .append(suite.getFramework().key()).append("`  \n");
        if (previewUrl != null && !previewUrl.isBlank()) {
            sb.append("**").append(t(language, "prWorkflow.e2e.previewEnvironment")).append(":** ")
                    .append(previewUrl).append("  \n");
        }
        if (suite.getSourceTreeRef() != null && !suite.getSourceTreeRef().isBlank()) {
            sb.append("**").append(t(language, "prWorkflow.e2e.sourceSha")).append(":** `")
                    .append(shortSha(suite.getSourceTreeRef())).append("`  \n");
        }
        sb.append("**").append(t(language, "prWorkflow.e2e.outcome")).append(":** ")
                .append(statusEmoji(outcome.status())).append(' ')
                .append(outcome.status().name());
        if (outcome.attempted() > 0) {
            sb.append(" (").append(t(language, "prWorkflow.e2e.passedCount",
                    outcome.attempted() - outcome.failed(), outcome.attempted())).append(')');
        }
        sb.append("\n\n");

        List<PrTestCase> cases = suite.getCases();
        if (cases == null || cases.isEmpty()) {
            sb.append('_').append(t(language, "prWorkflow.e2e.noTestCases")).append(' ')
                    .append(outcome.summary()).append("_\n");
            return sb.toString();
        }

        sb.append("| ").append(t(language, "prWorkflow.e2e.columnTest"))
                .append(" | ").append(t(language, "prWorkflow.common.columnStatus"))
                .append(" | ").append(t(language, "prWorkflow.e2e.columnDuration")).append(" |\n");
        sb.append("| --- | --- | --- |\n");
        for (PrTestCase tc : cases) {
            sb.append("| `").append(escapePipe(tc.getPath())).append('`');
            if (tc.getTitle() != null && !tc.getTitle().isBlank()) {
                sb.append("<br/>").append(escapePipe(tc.getTitle()));
            }
            sb.append(" | ").append(caseStatusEmoji(tc.getLastStatus())).append(' ')
                    .append(tc.getLastStatus() == null ? "—" : tc.getLastStatus().name());
            sb.append(" | ").append(formatDuration(tc.getLastDurationMs())).append(" |\n");
        }
        sb.append('\n');
        if (outcome.summary() != null && !outcome.summary().isBlank()) {
            sb.append("> ").append(outcome.summary()).append('\n');
        }
        return sb.toString();
    }

    public static String renderSkipped(long prNumber, String reason, String language) {
        return "## " + t(language, "prWorkflow.e2e.runTitle", prNumber) + "\n\n"
                + "⏭️ " + t(language, "prWorkflow.e2e.skipped", reason) + "\n";
    }

    /**
     * Posted as soon as the bot decides to actually run the E2E workflow
     * (i.e. after the deployment-target precheck passes). The full pipeline
     * — preview deployment, LLM-driven test generation, runner execution —
     * routinely takes several minutes; this opener gives the operator
     * immediate feedback so the PR thread does not feel stalled.
     */
    public static String renderStarting(long prNumber, E2eTestFramework framework,
                                        SuiteLifecycleMode lifecycleMode, String language) {
        return "## " + t(language, "prWorkflow.e2e.runTitle", prNumber) + "\n\n" +
                "🤖 **" + t(language, "prWorkflow.e2e.starting") + "** — "
                + t(language, "prWorkflow.e2e.startingDuration") + "\n\n" +
                "- **" + t(language, "prWorkflow.e2e.framework") + ":** `" + framework.key() + "`\n" +
                "- **" + t(language, "prWorkflow.e2e.suiteLifecycle") + ":** `" + lifecycleMode.key() + "`\n" +
                '\n' +
                t(language, "prWorkflow.e2e.startingNext",
                        "`@bot rerun-tests`", "`@bot regenerate-tests <feedback>`") + "\n";
    }

    /**
     * Short "ack" comment posted at the very beginning of a <em>rerun-only</em>
     * run ({@code @bot rerun-tests}). Unlike {@link #renderStarting} it makes
     * clear that no new tests are generated — only the existing ones are
     * re-executed against a fresh deployment.
     */
    public static String renderRerunStarting(long prNumber, E2eTestFramework framework,
                                             SuiteLifecycleMode lifecycleMode, String language) {
        return "## " + t(language, "prWorkflow.e2e.rerunTitle", prNumber) + "\n\n" +
                "🔄 **" + t(language, "prWorkflow.e2e.rerunning") + "** — "
                + t(language, "prWorkflow.e2e.rerunningDetail") + "\n\n" +
                "- **" + t(language, "prWorkflow.e2e.framework") + ":** `" + framework.key() + "`\n" +
                "- **" + t(language, "prWorkflow.e2e.suiteLifecycle") + ":** `" + lifecycleMode.key() + "`\n" +
                '\n' +
                t(language, "prWorkflow.e2e.rerunNext", "`@bot regenerate-tests <feedback>`") + "\n";
    }

    public static String renderFailed(long prNumber, String reason, String language) {
        return "## " + t(language, "prWorkflow.e2e.runTitle", prNumber) + "\n\n"
                + "❌ " + t(language, "prWorkflow.e2e.failed", reason) + "\n";
    }

    /**
     * M7 — short comment posted on the parent PR after a promotion attempt
     * (success or failure). The full file list lives on the follow-up PR
     * itself; this comment only carries the link + a one-line status so
     * the parent PR thread does not get spammed.
     */
    public static String renderPromotion(SuiteLifecycleMode mode,
                                         SuitePromotionService.Outcome outcome, String language) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("##  ").append(t(language, "prWorkflow.e2e.promotionTitle"))
                .append(" (`").append(mode.key()).append("`)\n\n");
        String message = outcome.message(language);
        switch (outcome.kind()) {
            case PROMOTED -> sb.append("✅ ").append(t(language, "prWorkflow.e2e.promoted",
                    "**#" + outcome.followUpPrNumber() + "**", "`" + outcome.branch() + "`",
                    outcome.writtenPaths().size())).append('\n');
            case COMMITTED -> sb.append("✅ ").append(t(language, "prWorkflow.e2e.committed",
                    outcome.writtenPaths().size(), "`" + outcome.branch() + "`")).append('\n');
            case ALREADY_PROMOTED -> sb.append("ℹ️ ")
                    .append(message == null ? t(language, "prWorkflow.e2e.alreadyPromoted") : message)
                    .append('\n');
            case SKIPPED -> sb.append("⏭️ ").append(t(language, "prWorkflow.e2e.skipped",
                    message == null ? t(language, "prWorkflow.e2e.noReasonGiven") : message)).append('\n');
            case FAILED -> sb.append("❌ ").append(t(language, "prWorkflow.e2e.promotionFailed",
                    message == null ? t(language, "prWorkflow.e2e.noReasonGiven") : message)).append('\n');
        }
        return sb.toString();
    }

    /** A fixed text in the bot's language; arguments are passed as strings (no locale number format). */
    private static String t(String language, String key, Object... args) {
        return LocalizedText.of(key, args).in(language);
    }

    private static String statusEmoji(TestSuiteOutcomeStatus status) {
        return switch (status) {
            case PASSED -> "✅";
            case FAILED -> "❌";
            case SKIPPED -> "⏭️";
            case ERROR -> "";
        };
    }

    private static String caseStatusEmoji(PrTestCaseStatus status) {
        if (status == null) {
            return "•";
        }
        return switch (status) {
            case PASSED -> "✅";
            case FAILED -> "❌";
            case FLAKY -> "⚠️";
            case SKIPPED -> "⏭️";
            case ERROR -> "";
            case PENDING -> "•";
        };
    }

    private static String formatDuration(Long ms) {
        if (ms == null || ms < 0) {
            return "—";
        }
        if (ms < 1000) {
            return ms + " ms";
        }
        double seconds = ms / 1000.0;
        return String.format(Locale.ROOT, "%.2fs", seconds);
    }

    private static String shortSha(String sha) {
        return sha.length() <= 8 ? sha : sha.substring(0, 8);
    }

    private static String escapePipe(String raw) {
        return raw.replace("|", "\\|");
    }
}
