package org.remus.giteabot.prworkflow.readmesync;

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
 */
public final class ReadmeSyncSummaryRenderer {

    private static final String HEADER = "## 📝 README Sync";

    private ReadmeSyncSummaryRenderer() {
    }

    public static String renderStarting(long prNumber, List<String> patterns, SuiteLifecycleMode mode) {
        return HEADER + "\n\n"
                + "Checking whether the code changes in **PR #" + prNumber
                + "** require documentation updates.\n\n"
                + "- Documentation scope: " + renderPatterns(patterns) + "\n"
                + "- Lifecycle: `" + mode.key() + "`\n";
    }

    public static String renderSkipped(long prNumber, String reason) {
        return HEADER + "\n\n"
                + "Skipped for **PR #" + prNumber + "** — " + reason + "\n";
    }

    public static String renderFailed(long prNumber, String reason) {
        return HEADER + "\n\n"
                + "❌ README sync could not be completed for **PR #" + prNumber + "**: " + reason + "\n";
    }

    /** Adds a reviewable diff preview, using the existing inline-text size budget. */
    public static String renderFailed(long prNumber, String reason, String diff) {
        String failure = renderFailed(prNumber, reason);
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
        return failure + "\nGenerated documentation diff (publication did not complete successfully; "
                + "check the run log before applying):\n\n" + fence + "diff\n" + preview + "\n" + fence + "\n"
                + (truncated ? "\n**Diff truncated — not a complete patch; do not apply it as one.**\n" : "");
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
                                          String noChangeExplanation) {
        StringBuilder sb = new StringBuilder(HEADER).append("\n\n");
        if (ctx == null || !ctx.touchedAnything()) {
            sb.append("No documentation changes were needed for **PR #").append(prNumber).append("**.");
            if (noChangeExplanation != null && !noChangeExplanation.isBlank()) {
                sb.append("\n\n> ").append(TextSupport.collapseWhitespace(noChangeExplanation));
            }
            sb.append('\n');
            return sb.toString();
        }

        sb.append("Documentation was updated for **PR #").append(prNumber).append("**");
        if (targetDescription != null && !targetDescription.isBlank()) {
            sb.append(' ').append(targetDescription);
        }
        sb.append(".\n\n");

        appendSection(sb, "Added", ctx.created());
        appendSection(sb, "Updated", ctx.updated());
        appendSection(sb, "Deleted", ctx.deleted());

        if (!committed) {
            sb.append("""
                    
                    > ⚠️ The changes were prepared but could not be committed/pushed — \
                    see the run log for details.
                    """);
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

    private static String renderPatterns(List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            return "_(none configured)_";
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
