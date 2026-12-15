package org.remus.giteabot.prworkflow.i18n;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.util.TextSupport;

import java.util.Collection;
import java.util.List;

/**
 * Renders the Markdown PR comments posted by the {@link I18nCoverageWorkflow} /
 * {@code I18nCoverageService}: the "starting" acknowledgement, the skipped
 * notice, the failure notice and the final completion summary.
 *
 * <p>The fixed texts are in the bot's response language ({@code language}, English when
 * {@code null}); paths, patterns, locales, lifecycle keys and the agent's explanation are quoted as
 * they are.</p>
 */
public final class I18nCoverageSummaryRenderer {

    private I18nCoverageSummaryRenderer() {
    }

    public static String renderStarting(long prNumber, List<String> patterns,
                                        String baselineLocale, SuiteLifecycleMode mode, String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.i18nCoverage.checking", "**PR #" + prNumber + "**") + "\n\n"
                + "- " + t(language, "prWorkflow.i18nCoverage.scope") + ": " + renderPatterns(patterns, language) + "\n"
                + "- " + t(language, "prWorkflow.i18nCoverage.baselineLocale") + ": "
                + renderBaseline(baselineLocale, language) + "\n"
                + "- " + t(language, "prWorkflow.common.lifecycle") + ": `" + mode.key() + "`\n";
    }

    public static String renderSkipped(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.common.skippedFor", "**PR #" + prNumber + "**", reason) + "\n";
    }

    public static String renderFailed(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + "❌ " + t(language, "prWorkflow.i18nCoverage.failed", "**PR #" + prNumber + "**", reason) + "\n";
    }

    /**
     * Final completion comment. States whether translation changes were made,
     * lists the added / updated / deleted locale files, and — when nothing
     * changed — carries the agent's short explanation.
     */
    public static String renderCompletion(long prNumber,
                                          I18nCoverageToolContext ctx,
                                          I18nCoverageDetector.Report report,
                                          boolean committed,
                                          String targetDescription,
                                          String noChangeExplanation,
                                          String language) {
        StringBuilder sb = new StringBuilder(header(language)).append("\n\n");
        if (ctx == null || !ctx.touchedAnything()) {
            sb.append(t(language, "prWorkflow.i18nCoverage.noChanges", "**PR #" + prNumber + "**"));
            if (report != null && !report.hasGaps()) {
                sb.append(' ').append(t(language, "prWorkflow.i18nCoverage.inSync"));
            }
            if (noChangeExplanation != null && !noChangeExplanation.isBlank()) {
                sb.append("\n\n> ").append(TextSupport.collapseWhitespace(noChangeExplanation));
            }
            sb.append('\n');
            return sb.toString();
        }

        sb.append(t(language, "prWorkflow.i18nCoverage.updated", "**PR #" + prNumber + "**"));
        if (targetDescription != null && !targetDescription.isBlank()) {
            sb.append(' ').append(targetDescription);
        }
        sb.append(".\n\n");

        if (report != null && report.hasGaps()) {
            sb.append(t(language, "prWorkflow.i18nCoverage.gaps", "**" + report.totalMissingKeys() + "**",
                    "**" + report.totalStaleKeys() + "**", "**" + report.affectedLocaleFileCount() + "**"))
                    .append("\n\n");
        }

        appendSection(sb, t(language, "prWorkflow.common.added"), ctx.created());
        appendSection(sb, t(language, "prWorkflow.common.updated"), ctx.updated());
        appendSection(sb, t(language, "prWorkflow.common.deleted"), ctx.deleted());

        if (!committed) {
            sb.append("\n> ⚠️ ").append(t(language, "prWorkflow.common.notCommitted")).append('\n');
        }
        return sb.toString();
    }

    private static void appendSection(StringBuilder sb, String label, Collection<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        sb.append("**").append(label).append("** (").append(paths.size()).append("):\n");
        for (String p : paths) {
            sb.append("- `").append(p).append("`\n");
        }
        sb.append('\n');
    }

    private static String header(String language) {
        return "## 🌍 " + t(language, "prWorkflow.i18nCoverage.title");
    }

    /** A fixed text in the bot's language; arguments are passed as strings (no locale number format). */
    private static String t(String language, String key, Object... args) {
        return LocalizedText.of(key, args).in(language);
    }

    private static String renderPatterns(List<String> patterns, String language) {
        if (patterns == null || patterns.isEmpty()) {
            return "_(" + t(language, "prWorkflow.common.noneConfigured") + ")_";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < patterns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('`').append(patterns.get(i)).append('`');
        }
        return sb.toString();
    }

    private static String renderBaseline(String baselineLocale, String language) {
        return (baselineLocale == null || baselineLocale.isBlank())
                ? "_(" + t(language, "prWorkflow.i18nCoverage.implicitBaseline") + ")_"
                : "`" + baselineLocale + "`";
    }
}
