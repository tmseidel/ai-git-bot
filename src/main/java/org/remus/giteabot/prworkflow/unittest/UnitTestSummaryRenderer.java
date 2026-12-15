package org.remus.giteabot.prworkflow.unittest;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.prworkflow.unittest.coverage.CoverageResult;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestCase;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestCaseStatus;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestOutcome;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestOutcomeStatus;
import org.remus.giteabot.util.TextSupport;

import java.util.List;
import java.util.Locale;

/**
 * Renders the Markdown comment the unit-test-author workflow posts on a pull
 * request. Pure string assembly — no Spring, fully unit-testable.
 *
 * <p>The fixed texts are in the bot's response language ({@code language}, English when
 * {@code null}); status tokens, toolchain keys and the runner's own summary stay untranslated.</p>
 */
public final class UnitTestSummaryRenderer {

    private UnitTestSummaryRenderer() {
        // utility
    }

    /** Immediate acknowledgement posted when the run starts. */
    public static String renderStarting(long prNumber, UnitTestFramework framework, String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.unitTest.starting", "`" + framework.key() + "`") + footer(language);
    }

    public static String renderSkipped(long prNumber, String reason, String language) {
        return header(language) + "\n\n⏭️ **" + t(language, "prWorkflow.common.skipped") + "** — " + reason
                + footer(language);
    }

    public static String renderFailed(long prNumber, String reason, String language) {
        return header(language) + "\n\n❌ **" + t(language, "prWorkflow.common.failed") + "** — " + reason
                + footer(language);
    }

    /**
     * Full result comment with the per-case table, the run outcome and the
     * coverage delta (when known).
     */
    public static String render(UnitTestSuite suite, UnitTestOutcome outcome, CoverageResult baseline,
                                String language) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append(header(language)).append("\n\n");
        sb.append(statusBadge(outcome, language)).append("\n\n");

        List<UnitTestCase> cases = suite == null ? List.of() : suite.getCases();
        sb.append("**").append(t(language, "prWorkflow.unitTest.toolchain")).append(":** `")
                .append(suite == null ? "?" : suite.getFramework().key()).append("`  ");
        sb.append("**").append(t(language, "prWorkflow.unitTest.generated")).append(":** ")
                .append(t(language, "prWorkflow.unitTest.testFiles", cases.size())).append("\n\n");

        if (!cases.isEmpty()) {
            sb.append("| ").append(t(language, "prWorkflow.unitTest.columnTestFile")).append(" | ")
                    .append(t(language, "prWorkflow.common.columnStatus")).append(" |\n|---|---|\n");
            for (UnitTestCase c : cases) {
                sb.append("| `").append(c.getPath()).append("` | ")
                        .append(statusEmoji(c.getLastStatus())).append(' ')
                        .append(c.getLastStatus()).append(" |\n");
            }
            sb.append('\n');
        }

        appendCoverage(sb, baseline, outcome.coverage(), language);

        if (outcome.rawOutput() != null && !outcome.rawOutput().isBlank()
                && outcome.status() != UnitTestOutcomeStatus.PASSED) {
            sb.append("<details><summary>").append(t(language, "prWorkflow.unitTest.runnerOutput"))
                    .append("</summary>\n\n```\n")
                    .append(TextSupport.truncate(TextSupport.nullToEmpty(outcome.rawOutput()), 6000,
                            "\n…(" + t(language, "prWorkflow.unitTest.truncated") + ")"))
                    .append("\n```\n</details>\n");
        }

        return sb.append(footer(language)).toString();
    }

    private static String header(String language) {
        return "## 🧪 " + t(language, "prWorkflow.unitTest.title");
    }

    private static String footer(String language) {
        return "\n\n---\n*" + t(language, "prWorkflow.unitTest.footer") + "*";
    }

    private static void appendCoverage(StringBuilder sb, CoverageResult baseline, CoverageResult after,
                                       String language) {
        if (after == null || !after.known()) {
            return;
        }
        sb.append("**").append(t(language, "prWorkflow.unitTest.coverage")).append(":** ")
                .append(String.format(Locale.ROOT, "%.1f%%", after.percent()));
        if (baseline != null && baseline.known()) {
            double delta = after.percent() - baseline.percent();
            String sign = delta >= 0 ? "+" : "";
            sb.append(" (").append(t(language, "prWorkflow.unitTest.vsBaseline",
                    String.format(Locale.ROOT, "%s%.1f%%", sign, delta),
                    String.format(Locale.ROOT, "%.1f%%", baseline.percent()))).append(')');
        }
        sb.append("\n\n");
    }

    private static String statusBadge(UnitTestOutcome outcome, String language) {
        return switch (outcome.status()) {
            case PASSED -> "✅ **" + t(language, "prWorkflow.unitTest.allPassed", outcome.attempted()) + "**";
            case FAILED -> "⚠️ **" + t(language, "prWorkflow.unitTest.someFailed",
                    outcome.failed(), outcome.attempted()) + "** " + outcome.summary();
            case SKIPPED -> "⏭️ **" + t(language, "prWorkflow.common.skipped") + "** — " + outcome.summary();
            case ERROR -> "❌ **" + t(language, "prWorkflow.common.error") + "** — " + outcome.summary();
        };
    }

    /** A fixed text in the bot's language; arguments are passed as strings (no locale number format). */
    private static String t(String language, String key, Object... args) {
        return LocalizedText.of(key, args).in(language);
    }

    private static String statusEmoji(UnitTestCaseStatus status) {
        return switch (status) {
            case PASSED -> "✅";
            case FAILED -> "❌";
            case FLAKY -> "🟡";
            case SKIPPED -> "⏭️";
            case ERROR -> "💥";
            case PENDING -> "⏳";
        };
    }
}
