package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.CommentCommands;
import org.remus.giteabot.learning.feedback.model.FeedbackTarget;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Parses {@code @bot feedback …} commands, separate from the free-text explanation that follows them.
 *
 * <p>A comment can carry several commands. Each command is only its first line; the lines up to the
 * next command are the reason, kept verbatim (minus surrounding whitespace) and bounded.</p>
 */
public final class FeedbackCommandParser {

    /** Canonical verdict/reason length budget; the column stores exactly this. */
    public static final int MAX_REASON_CHARS = 4_000;

    private FeedbackCommandParser() {
    }

    /**
     * @param mentionAliases every mention the command may use, see {@link CommentCommands#find}
     * @return the comment's feedback commands in order; empty when it carries none for one of these
     *         mentions — in that case the comment must keep its ordinary routing.
     */
    public static List<FeedbackCommand> parse(String body, String... mentionAliases) {
        return CommentCommands.find(body, CommentCommands.Kind.FEEDBACK, mentionAliases).stream()
                .map(command -> interpret(command.tokens(), command.following().trim()))
                .toList();
    }

    /**
     * Whether the comment is unmistakably addressed to feedback — a target ({@code O1234-F2}) or a
     * subcommand ({@code retract}, {@code list}, {@code show}) follows the word. Prose such as
     * "{@code @bot feedback please, is this approach OK?}" is not: on a bot that collects no
     * feedback it must keep whatever routing it had before feedback commands existed.
     */
    public static boolean addressesFeedback(String body, String... mentionAliases) {
        return CommentCommands.find(body, CommentCommands.Kind.FEEDBACK, mentionAliases).stream()
                .anyMatch(CommentCommands.Command::unmistakable);
    }

    private static FeedbackCommand interpret(String tokens, String following) {
        String[] parts = tokens.isEmpty() ? new String[0] : tokens.split("\\s+");
        if (parts.length == 0) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.whatToRecord"));
        }
        String verb = parts[0].toLowerCase(Locale.ROOT);
        return switch (verb) {
            case "retract" -> retract(parts);
            case "list" -> list(parts);
            case "show" -> show(parts);
            default -> submit(parts, tokens, following);
        };
    }

    private static FeedbackCommand retract(String[] parts) {
        if (parts.length != 2) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.retractUsage"));
        }
        String reference = FeedbackReferences.parse(parts[1]);
        return reference == null
                ? new FeedbackCommand.Help(LocalizedText.of("feedback.help.notAReference", parts[1]))
                : new FeedbackCommand.Retract(reference);
    }

    private static FeedbackCommand list(String[] parts) {
        boolean repositoryWide = false;
        int index = 1;
        if (parts.length > 1 && "repository".equalsIgnoreCase(parts[1])) {
            repositoryWide = true;
            index = 2;
        }
        String cursor = null;
        if (parts.length == index + 2 && "page:".equalsIgnoreCase(parts[index])) {
            cursor = parts[index + 1];
        } else if (parts.length != index) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.listUsage"));
        }
        return new FeedbackCommand.ListRecords(repositoryWide, cursor);
    }

    private static FeedbackCommand show(String[] parts) {
        if (parts.length != 2) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.showUsage"));
        }
        String reference = FeedbackReferences.parse(parts[1]);
        return reference == null
                ? new FeedbackCommand.Help(LocalizedText.of("feedback.help.notAReference", parts[1]))
                : new FeedbackCommand.Show(reference);
    }

    private static FeedbackCommand submit(String[] parts, String tokens, String following) {
        Optional<FeedbackTarget> target = FeedbackTarget.parse(parts[0]);
        if (target.isEmpty()) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.notATarget", parts[0]));
        }
        if (parts.length < 2) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.addVerdict",
                    FeedbackVerdict.tokens()));
        }
        Optional<FeedbackVerdict> verdict = FeedbackVerdict.parse(parts[1]);
        if (verdict.isEmpty()) {
            return new FeedbackCommand.Help(LocalizedText.of("feedback.help.notAVerdict", parts[1],
                    FeedbackVerdict.tokens()));
        }
        String inline = tokens.substring(tokens.indexOf(parts[1]) + parts[1].length()).trim();
        String reason = (inline + (inline.isEmpty() || following.isEmpty() ? "" : "\n") + following)
                .trim();
        if (reason.length() > MAX_REASON_CHARS) {
            reason = reason.substring(0, MAX_REASON_CHARS);
        }
        return new FeedbackCommand.Submit(target.get(), verdict.get(), reason);
    }
}
