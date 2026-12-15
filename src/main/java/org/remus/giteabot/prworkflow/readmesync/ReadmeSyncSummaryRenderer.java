package org.remus.giteabot.prworkflow.readmesync;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.repository.ArtifactCommentRenderer;
import org.remus.giteabot.util.TextSupport;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Renders the Markdown PR comments posted by the {@link ReadmeSyncWorkflow} /
 * {@code ReadmeSyncService}: the "starting" acknowledgement, the skipped
 * notice, the failure notice and the final completion summary.
 *
 * <p>The fixed texts are in the bot's response language ({@code language}, English when
 * {@code null}); paths, patterns, lifecycle keys and the agent's explanation are quoted as they are.</p>
 */
public final class ReadmeSyncSummaryRenderer {

    private ReadmeSyncSummaryRenderer() {
    }

    public static String renderStarting(long prNumber, List<String> patterns, SuiteLifecycleMode mode,
                                        String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.readmeSync.checking", "**PR #" + prNumber + "**") + "\n\n"
                + "- " + t(language, "prWorkflow.readmeSync.scope") + ": " + renderPatterns(patterns, language) + "\n"
                + "- " + t(language, "prWorkflow.common.lifecycle") + ": `" + mode.key() + "`\n";
    }

    public static String renderSkipped(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.common.skippedFor", "**PR #" + prNumber + "**", reason) + "\n";
    }

    public static String renderFailed(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + "❌ " + t(language, "prWorkflow.readmeSync.failed", "**PR #" + prNumber + "**", reason) + "\n";
    }

    /**
     * Adds a reviewable diff preview, using the existing inline-text size budget. Named apart from
     * {@link #renderFailed(long, String, String)}, whose third argument is the language.
     */
    public static String renderFailedWithDiff(long prNumber, String reason, String diff, String language) {
        String failure = renderFailed(prNumber, reason, language);
        if (diff == null || diff.isBlank()) {
            return failure;
        }
        byte[] bytes = diff.getBytes(StandardCharsets.UTF_8);
        boolean truncated = bytes.length > ArtifactCommentRenderer.INLINE_TEXT_MAX_BYTES;
        String preview = diff;
        if (truncated) {
            preview = new String(bytes, 0, ArtifactCommentRenderer.INLINE_TEXT_MAX_BYTES, StandardCharsets.UTF_8);
            // Keep whole lines, including their UTF-8 characters, when cutting the preview.
            preview = preview.substring(0, preview.lastIndexOf('\n') + 1);
        }
        // Diff context lines retain Markdown fences, whose leading space still permits closure.
        int longestFence = Pattern.compile("`+").matcher(preview).results()
                .mapToInt(match -> match.end() - match.start()).max().orElse(0);
        String fence = "`".repeat(Math.max(3, longestFence + 1));
        return failure + "\n" + t(language, "prWorkflow.readmeSync.diffPreview") + ":\n\n"
                + fence + "diff\n" + preview + "\n" + fence + "\n"
                + (truncated ? "\n**" + t(language, "prWorkflow.readmeSync.diffTruncated") + "**\n" : "");
    }

    /**
     * Final completion comment. Always states whether documentation changes
     * were made, lists the added / updated / deleted files, and — when nothing
     * changed — carries the agent's short explanation.
     */
    public static String renderCompletion(long prNumber,
                                          ReadmeSyncToolContext ctx,
                                          boolean committed,
                                          String targetDescription,
                                          String noChangeExplanation,
                                          String language) {
        StringBuilder sb = new StringBuilder(header(language)).append("\n\n");
        if (ctx == null || !ctx.touchedAnything()) {
            sb.append(t(language, "prWorkflow.readmeSync.noChanges", "**PR #" + prNumber + "**"));
            if (noChangeExplanation != null && !noChangeExplanation.isBlank()) {
                sb.append("\n\n> ").append(TextSupport.collapseWhitespace(noChangeExplanation));
            }
            sb.append('\n');
            return sb.toString();
        }

        sb.append(t(language, "prWorkflow.readmeSync.updated", "**PR #" + prNumber + "**"));
        if (targetDescription != null && !targetDescription.isBlank()) {
            sb.append(' ').append(targetDescription);
        }
        sb.append(".\n\n");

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
        return "## 📝 " + t(language, "prWorkflow.readmeSync.title");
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
}
