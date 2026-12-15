package org.remus.giteabot.prworkflow.maintenance;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.util.TextSupport;

import java.util.Collection;

/**
 * Renders the Markdown PR comments of the {@link PrMaintenanceWorkflow}: up to date, merged without
 * conflicts, conflicts resolved, the hand-over to a human, the head-moved notice and the
 * skipped/failed notices. Fixed texts are in the bot's response language ({@code language}, English
 * when {@code null}); branch names and paths are shown as code, the agent's summaries and notes are
 * escaped Markdown text.
 */
public final class PrMaintenanceSummaryRenderer {

    static final int MAX_NOTE_CHARS = 1_000;

    private PrMaintenanceSummaryRenderer() {
    }

    public static String renderUpToDate(String headBranch, String baseBranch, String language) {
        return header(language) + "\n\n"
                + "✅ " + t(language, "prWorkflow.prMaintenance.upToDate", branch(headBranch), branch(baseBranch)) + "\n";
    }

    public static String renderMerged(String headBranch, String baseBranch, String language) {
        return header(language) + "\n\n"
                + "✅ " + t(language, "prWorkflow.prMaintenance.merged", branch(headBranch), branch(baseBranch)) + "\n";
    }

    /** The conflicts were resolved by the coding agent and the merge commit was pushed. */
    public static String renderResolved(String headBranch, String baseBranch, Collection<String> conflictedFiles,
                                        String agentSummary, String language) {
        StringBuilder sb = new StringBuilder(header(language)).append("\n\n");
        sb.append("✅ ").append(t(language, "prWorkflow.prMaintenance.resolved", branch(headBranch),
                branch(baseBranch), String.valueOf(conflictedFiles.size()))).append("\n\n");
        appendFiles(sb, conflictedFiles, language);
        appendNote(sb, agentSummary, language);
        return sb.toString();
    }

    /**
     * The hand-over notice: why nothing was pushed, the conflicted files, the agent's note (if any)
     * and the people asked to take over.
     *
     * @param mentions {@code @login} mentions, may be empty
     */
    public static String renderHandOver(String headBranch, String baseBranch, String reason,
                                        Collection<String> conflictedFiles, String agentNote,
                                        Collection<String> mentions, String language) {
        StringBuilder sb = new StringBuilder(header(language)).append("\n\n");
        sb.append("⚠️ ").append(t(language, "prWorkflow.prMaintenance.handOver", branch(headBranch),
                branch(baseBranch), reason)).append("\n\n");
        appendFiles(sb, conflictedFiles, language);
        appendNote(sb, agentNote, language);
        sb.append(mentions == null || mentions.isEmpty()
                ? t(language, "prWorkflow.prMaintenance.takeOverNoMention")
                : t(language, "prWorkflow.prMaintenance.takeOver", String.join(" ", mentions))).append('\n');
        return sb.toString();
    }

    public static String renderHeadMoved(String headBranch, String command, String language) {
        return header(language) + "\n\n"
                + "⏹️ " + t(language, "prWorkflow.prMaintenance.headMoved", branch(headBranch), "`" + command + "`") + "\n";
    }

    public static String renderSkipped(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + t(language, "prWorkflow.common.skippedFor", "**PR #" + prNumber + "**", reason) + "\n";
    }

    public static String renderFailed(long prNumber, String reason, String language) {
        return header(language) + "\n\n"
                + "❌ " + t(language, "prWorkflow.prMaintenance.failed", "**PR #" + prNumber + "**", reason) + "\n";
    }

    private static void appendFiles(StringBuilder sb, Collection<String> files, String language) {
        if (files == null || files.isEmpty()) {
            return;
        }
        sb.append("**").append(t(language, "prWorkflow.prMaintenance.conflictedFiles")).append("** (")
                .append(files.size()).append("):\n");
        for (String path : files) {
            sb.append("- `").append(code(path)).append("`\n");
        }
        sb.append('\n');
    }

    private static void appendNote(StringBuilder sb, String note, String language) {
        if (!TextSupport.isBlank(note)) {
            sb.append("**").append(t(language, "prWorkflow.prMaintenance.agentNote")).append(":** ")
                    .append(escape(TextSupport.abbreviate(TextSupport.collapseWhitespace(note), MAX_NOTE_CHARS)))
                    .append("\n\n");
        }
    }

    private static String header(String language) {
        return "## 🔀 " + t(language, "prWorkflow.prMaintenance.title");
    }

    /** A fixed text in the bot's language; arguments are passed as strings (no locale number format). */
    static String t(String language, String key, Object... args) {
        return LocalizedText.of(key, args).in(language);
    }

    static String branch(String name) {
        return "`" + code(name) + "`";
    }

    /** Text for a code span: backticks, pipes and line breaks neutralised. */
    static String code(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("`", "'").replace("|", "\\|").replaceAll("[\\r\\n]+", " ");
    }

    /** Escapes model-written text for Markdown (also inside a table cell); mentions are defused. */
    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 16);
        for (char c : value.replaceAll("[\\r\\n]+", " ").toCharArray()) {
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '@' -> sb.append("&#64;");
                case '|', '`', '*', '_', '[', ']', '(', ')', '#', '!', '~', '\\' -> sb.append('\\').append(c);
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
