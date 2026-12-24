package org.remus.giteabot.learning;

import org.remus.giteabot.learning.feedback.model.FeedbackTarget;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits a comment into its {@code @bot feedback …} and {@code @bot learning …} commands.
 *
 * <p>A command starts at a line that begins with the mention and the command word. The text below it
 * belongs to it until the next command starts. Inside a command, a line of the <em>other</em> kind
 * only counts as a start when it is unmistakably a command, so prose such as "{@code @bot learning
 * from this …}" inside a feedback reason stays part of the reason. Every line belongs to one command
 * only, whichever kind is asked for.</p>
 *
 * <p>Quoted lines and fenced code blocks are blanked first: people paste reviews and examples, and a
 * documented command inside a quote is not an instruction.</p>
 */
public final class CommentCommands {

    /** How many commands of one kind are carried out per comment. */
    public static final int MAX_PER_COMMENT = 20;

    /**
     * What a command is about; the word follows the mention. The verbs are the subcommands that
     * {@code FeedbackCommandParser} and {@code LearningCommandParser} interpret: one missing here
     * would be read as text of the command above it.
     */
    public enum Kind {
        FEEDBACK("feedback", Set.of("retract", "list", "show")),
        LEARNING("learning", Set.of("propose", "revise", "activate", "reject", "disable", "show", "list"));

        private final Pattern line;
        private final Set<String> verbs;

        Kind(String word, Set<String> verbs) {
            this.line = Pattern.compile("^\\s*@(\\S+)\\s+" + word + "\\b(.*)$", Pattern.CASE_INSENSITIVE);
            this.verbs = verbs;
        }
    }

    /**
     * @param tokens what follows the command word on the command's own line, trimmed
     * @param lines  the lines below, up to the next command
     */
    public record Command(Kind kind, String tokens, List<String> lines) {

        public String following() {
            return String.join("\n", lines);
        }

        /** Whether a known subcommand or a feedback target ({@code O1234-F2}) follows the word. */
        public boolean unmistakable() {
            String first = tokens.split("\\s+")[0];
            return kind.verbs.contains(first.toLowerCase(Locale.ROOT))
                    || kind == Kind.FEEDBACK && FeedbackTarget.parse(first).isPresent();
        }
    }

    /**
     * The indentation is only spaces and tabs: {@code \s} also matches line breaks, which makes the
     * search quadratic in the number of blank lines of a comment anyone may post.
     */
    private static final Pattern FENCE = Pattern.compile("(?s)^[ \\t]*(```|~~~).*?^[ \\t]*\\1.*$",
            Pattern.MULTILINE);

    private CommentCommands() {
    }

    /**
     * @param mentionAliases every mention the command may use — a provider can rewrite the mention it
     *                       received (Bitbucket turns {@code @{account_id}} into a readable name), so
     *                       the effective alias and the account's username are both acceptable
     * @return the comment's commands of this kind, in their order in the comment
     */
    public static List<Command> find(String body, Kind kind, String... mentionAliases) {
        List<String> mentions = mentions(mentionAliases);
        if (body == null || body.isBlank() || mentions.isEmpty()) {
            return List.of();
        }
        return split(body, mentions).stream().filter(command -> command.kind() == kind).toList();
    }

    private static List<Command> split(String body, List<String> mentions) {
        List<Command> commands = new ArrayList<>();
        Command open = null;
        for (String line : stripQuotedAndFenced(body).split("\\R", -1)) {
            Command next = commandAt(line, open, mentions);
            if (next != null) {
                commands.add(next);
                open = next;
            } else if (open != null) {
                open.lines().add(line);
            }
        }
        return commands;
    }

    /** The command this line starts, or {@code null} when it is text, possibly of the open command. */
    private static Command commandAt(String line, Command open, List<String> mentions) {
        for (Kind kind : Kind.values()) {
            Matcher matcher = kind.line.matcher(line);
            if (matcher.matches() && mentions.stream().anyMatch(matcher.group(1)::equalsIgnoreCase)) {
                String rest = matcher.group(2);
                Command command = new Command(kind, rest.trim(), new ArrayList<>());
                // "@bot feedback-loop" and "@bot feedback: see above" are prose inside a command
                boolean wholeWord = rest.isEmpty() || Character.isWhitespace(rest.charAt(0));
                return open == null || command.unmistakable() || kind == open.kind() && wholeWord
                        ? command : null;
            }
        }
        return null;
    }

    private static List<String> mentions(String... mentionAliases) {
        List<String> mentions = new ArrayList<>();
        if (mentionAliases == null) {
            return mentions;
        }
        for (String alias : mentionAliases) {
            if (alias != null && !alias.isBlank()) {
                mentions.add(alias.startsWith("@") ? alias.substring(1) : alias);
            }
        }
        return mentions;
    }

    private static String stripQuotedAndFenced(String body) {
        String withoutFences = FENCE.matcher(body).replaceAll(match -> "\n".repeat(
                (int) match.group().chars().filter(c -> c == '\n').count() + 1));
        StringBuilder sb = new StringBuilder(withoutFences.length());
        for (String line : withoutFences.split("\\R", -1)) {
            sb.append(line.stripLeading().startsWith(">") ? "" : line).append('\n');
        }
        return sb.toString();
    }
}
