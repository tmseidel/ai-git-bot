package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.feedback.model.FeedbackState;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Renders the bot's answers to feedback commands. Everything here is a deterministic function of
 * persisted records — no model is involved, so the same command always produces the same text.
 *
 * <p>Overviews name the bot they belong to: several bots may share one Git account and so answer the
 * same mention, and each one lists only its own records.</p>
 *
 * <p>Fixed texts are posted in the bot's response language ({@code language}, English when not
 * set, #687); references, verdict tokens, states and commands stay untranslated.</p>
 */
public final class FeedbackReplyRenderer {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private FeedbackReplyRenderer() {
    }

    /** Footer explaining the vocabulary; posted with every acknowledgement. */
    public static String footer(String language) {
        return BotLanguages.text(language, "feedback.reply.footer", FeedbackVerdict.tokens()) + "\n";
    }

    public static String acknowledged(FeedbackService.Recorded recorded, String language) {
        return BotLanguages.text(language, "feedback.reply.recorded", recorded.reference(),
                recorded.targetReference(), recorded.verdict().token(), recorded.actor())
                + "\n\n" + footer(language);
    }

    public static String retracted(FeedbackService.Recorded recorded, String language) {
        return BotLanguages.text(language, "feedback.reply.retracted", recorded.reference(),
                recorded.targetReference()) + "\n\n" + footer(language);
    }

    /** A recognized command that cannot be carried out: explain and stop. */
    public static String rejected(FeedbackRejectedException rejection, String language) {
        return "%s\n\n%s".formatted(rejection.getText().in(language), footer(language));
    }

    public static String help(LocalizedText message, String language) {
        return "%s\n\n%s".formatted(message.in(language), footer(language));
    }

    public static String list(boolean repositoryWide, FeedbackService.ListPage page, String botName,
                              String mention, FeedbackLinks links, String language) {
        String header = BotLanguages.text(language, repositoryWide
                ? "feedback.reply.list.repository" : "feedback.reply.list.pullRequest", botName);
        if (page.rows().isEmpty()) {
            return "%s\n\n%s".formatted(BotLanguages.text(language, "feedback.reply.list.empty",
                    header), footer(language));
        }
        StringBuilder sb = new StringBuilder(header).append(":\n\n");
        for (FeedbackService.Summary row : page.rows()) {
            sb.append("- **").append(row.reference()).append("** `")
                    .append(row.targetReference()).append("` **")
                    .append(row.verdict().token()).append("** — ")
                    .append(row.actor());
            if (row.state() != FeedbackState.EFFECTIVE) {
                String state = row.state().name().toLowerCase(Locale.ROOT);
                sb.append(" _(").append(row.supersededBy() == null ? state
                        : BotLanguages.text(language, "feedback.reply.by", state,
                        row.supersededBy())).append(")_");
            }
            if (repositoryWide) {
                sb.append(" · ").append(link("PR #" + row.prNumber(),
                        links.pullRequest(row.prNumber())));
            }
            sb.append(" · ").append(link(TIMESTAMP.format(row.createdAt()),
                    links.comment(row.prNumber(), row.commentKind(), row.commentId())))
                    .append('\n');
            if (row.reason() != null && !row.reason().isBlank()) {
                sb.append("  > ").append(firstLine(row.reason())).append('\n');
            }
        }
        if (page.nextCursor() != null) {
            String command = "`" + mention + " feedback list" + (repositoryWide ? " repository" : "")
                    + " page: " + page.nextCursor() + "`";
            sb.append('\n').append(BotLanguages.text(language, "feedback.reply.nextPage", command))
                    .append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * @param lessons labels of lessons citing this record ({@code L17@1 (active)}), so a reader
     *                sees what a retraction would affect
     */
    public static String show(FeedbackService.Detail detail, String botName, String mention,
                              FeedbackLinks links, List<String> lessons, String language) {
        FeedbackService.Summary row = detail.summary();
        StringBuilder sb = new StringBuilder();
        sb.append(BotLanguages.text(language, "feedback.reply.show.header", row.reference(),
                row.targetReference(), row.verdict().token(), row.actor(),
                row.state().name().toLowerCase(Locale.ROOT), botName)).append("\n\n");
        sb.append(BotLanguages.text(language, "feedback.reply.show.review", row.outputReference(),
                        link("PR #" + row.prNumber(), links.pullRequest(row.prNumber())),
                        row.repoOwner() + "/" + row.repoName()))
                .append(" · ")
                .append(link(BotLanguages.text(language, "feedback.reply.show.sourceComment"),
                        links.comment(row.prNumber(), row.commentKind(), row.commentId())))
                .append(" · ").append(TIMESTAMP.format(row.createdAt())).append('\n');
        if (row.supersededBy() != null) {
            sb.append(BotLanguages.text(language, "feedback.reply.show.replacedBy",
                    row.supersededBy())).append('\n');
        }
        if (row.reason() != null && !row.reason().isBlank()) {
            sb.append("\n> ").append(row.reason().replace("\n", "\n> ")).append('\n');
        }
        if (lessons != null && !lessons.isEmpty()) {
            sb.append('\n').append(BotLanguages.text(language, "feedback.reply.show.lessons",
                    String.join(", ", lessons))).append('\n');
        }
        if (!detail.history().isEmpty()) {
            sb.append('\n').append(BotLanguages.text(language, "feedback.reply.show.history"))
                    .append('\n');
            for (FeedbackService.HistoryEntry entry : detail.history()) {
                sb.append("- ").append(TIMESTAMP.format(entry.at())).append(" · ")
                        .append(BotLanguages.text(language, "feedback.reply.by",
                                entry.type().name().toLowerCase(Locale.ROOT), entry.actor()));
                if (entry.relatedReference() != null) {
                    sb.append(" (").append(entry.relatedReference()).append(')');
                }
                sb.append('\n');
            }
        }
        sb.append('\n').append(BotLanguages.text(language, "feedback.reply.show.listHint",
                "`" + mention + " feedback list`"));
        return sb.toString();
    }

    private static String link(String text, String url) {
        return url == null ? text : "[" + text + "](" + url + ")";
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        String line = newline < 0 ? text : text.substring(0, newline);
        return line.length() <= 200 ? line : line.substring(0, 200) + "…";
    }
}
