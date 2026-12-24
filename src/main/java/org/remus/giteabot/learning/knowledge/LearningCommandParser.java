package org.remus.giteabot.learning.knowledge;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.CommentCommands;
import org.remus.giteabot.learning.feedback.FeedbackReferences;
import org.remus.giteabot.learning.knowledge.model.LessonReference;
import org.remus.giteabot.learning.knowledge.model.LessonState;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses {@code @bot learning …} commands, like feedback commands: a comment can carry several, and
 * everything after a command's references, up to the next command, is the lesson text or reason.
 *
 * <p>A {@code paths:} line directly before the lesson text restricts its scope:</p>
 * <pre>
 * &#64;bot learning propose FB31
 * paths: src/main/java/example/settings/**
 * Before reporting a missing permission check, inspect the enclosing security filter.
 * </pre>
 */
public final class LearningCommandParser {

    private static final Pattern PATHS = Pattern.compile("^\\s*paths\\s*:(.*)$",
            Pattern.CASE_INSENSITIVE);

    private LearningCommandParser() {
    }

    /**
     * @param mentionAliases every mention the command may use, see {@link CommentCommands#find}
     * @return the comment's lesson commands in order; empty when it carries none for one of these
     *         mentions — the comment then keeps its ordinary routing
     */
    public static List<LearningCommand> parse(String body, String... mentionAliases) {
        return CommentCommands.find(body, CommentCommands.Kind.LEARNING, mentionAliases).stream()
                .map(command -> interpret(command.tokens(), command.following()))
                .toList();
    }

    /**
     * Whether the comment is unmistakably a lesson command — a known subcommand follows the word.
     * Prose such as "{@code @bot learning from this, could you …}" is not, and on a bot without
     * lesson management keeps whatever routing it had before these commands existed.
     */
    public static boolean addressesLearning(String body, String... mentionAliases) {
        return CommentCommands.find(body, CommentCommands.Kind.LEARNING, mentionAliases).stream()
                .anyMatch(CommentCommands.Command::unmistakable);
    }

    private static LearningCommand interpret(String tokens, String following) {
        String[] parts = tokens.isEmpty() ? new String[0] : tokens.split("\\s+");
        if (parts.length == 0) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.usage"));
        }
        String verb = parts[0].toLowerCase(Locale.ROOT);
        try {
            return switch (verb) {
                case "propose" -> propose(parts, tokens, following);
                case "revise" -> revise(parts, tokens, following);
                case "activate" -> revisionCommand(parts, true);
                case "reject" -> revisionCommand(parts, false);
                case "disable" -> disable(parts, tokens, following);
                case "show" -> show(parts);
                case "list" -> list(parts);
                default -> new LearningCommand.Help(
                        LocalizedText.of("lesson.help.unknownCommand", parts[0]));
            };
        } catch (LessonRejectedException invalid) {
            return new LearningCommand.Help(invalid.getText());
        }
    }

    private static LearningCommand propose(String[] parts, String tokens, String following) {
        if (parts.length < 2 || FeedbackReferences.parse(parts[1]) == null) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.proposeSource"));
        }
        Body body = body(remainder(tokens, parts[1]), following);
        if (body.text().isEmpty()) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.proposeText",
                    FeedbackReferences.parse(parts[1])));
        }
        return new LearningCommand.Propose(FeedbackReferences.parse(parts[1]), body.paths(),
                body.text());
    }

    private static LearningCommand revise(String[] parts, String tokens, String following) {
        Optional<LessonReference> reference = parts.length < 2
                ? Optional.empty() : LessonReference.parse(parts[1]);
        if (reference.isEmpty() || reference.get().revision() != null) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.reviseTarget"));
        }
        Body body = body(remainder(tokens, parts[1]), following);
        if (body.text().isEmpty() && body.paths() == null) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.reviseText",
                    reference.get().lesson()));
        }
        return new LearningCommand.Revise(reference.get().lesson(), body.paths(),
                body.text().isEmpty() ? null : body.text());
    }

    private static LearningCommand revisionCommand(String[] parts, boolean activate) {
        Optional<LessonReference> reference = parts.length == 2
                ? LessonReference.parse(parts[1]) : Optional.empty();
        if (reference.isEmpty() || reference.get().revision() == null) {
            return new LearningCommand.Help(LocalizedText.of(activate
                    ? "lesson.help.activateRevision" : "lesson.help.rejectRevision"));
        }
        return activate
                ? new LearningCommand.Activate(reference.get().lesson(), reference.get().revision())
                : new LearningCommand.Reject(reference.get().lesson(), reference.get().revision());
    }

    private static LearningCommand disable(String[] parts, String tokens, String following) {
        Optional<LessonReference> reference = parts.length < 2
                ? Optional.empty() : LessonReference.parse(parts[1]);
        if (reference.isEmpty() || reference.get().revision() != null) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.disableUsage"));
        }
        String reason = join(remainder(tokens, parts[1]), following);
        return new LearningCommand.Disable(reference.get().lesson(), reason.isEmpty() ? null : reason);
    }

    private static LearningCommand show(String[] parts) {
        Optional<LessonReference> reference = parts.length == 2
                ? LessonReference.parse(parts[1]) : Optional.empty();
        return reference.<LearningCommand>map(r -> new LearningCommand.Show(r.lesson()))
                .orElseGet(() -> new LearningCommand.Help(LocalizedText.of("lesson.help.showUsage")));
    }

    private static LearningCommand list(String[] parts) {
        LessonState state = null;
        int index = 1;
        if (parts.length > 1 && !"page:".equalsIgnoreCase(parts[1])) {
            state = stateOf(parts[1]);
            if (state == null) {
                return new LearningCommand.Help(LocalizedText.of("lesson.help.notAState", parts[1]));
            }
            index = 2;
        }
        String cursor = null;
        if (parts.length == index + 2 && "page:".equalsIgnoreCase(parts[index])) {
            cursor = parts[index + 1];
        } else if (parts.length != index) {
            return new LearningCommand.Help(LocalizedText.of("lesson.help.listUsage"));
        }
        return new LearningCommand.ListLessons(state, cursor);
    }

    private static LessonState stateOf(String token) {
        String normalized = token.toLowerCase(Locale.ROOT);
        if (normalized.endsWith("s")) {
            // "candidates" reads as naturally as "candidate"
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        for (LessonState state : LessonState.values()) {
            if (state.label().equals(normalized)) {
                return state;
            }
        }
        return null;
    }

    /** Lesson text with an optional leading {@code paths:} line; {@code paths} is {@code null} without one. */
    private record Body(List<String> paths, String text) {
    }

    private static Body body(String inline, String following) {
        String all = join(inline, following);
        String[] lines = all.split("\\R", -1);
        int first = 0;
        while (first < lines.length && lines[first].isBlank()) {
            first++;
        }
        if (first < lines.length) {
            Matcher matcher = PATHS.matcher(lines[first]);
            if (matcher.matches()) {
                List<String> paths = LessonPathScope.parse(matcher.group(1));
                StringBuilder rest = new StringBuilder();
                for (int i = first + 1; i < lines.length; i++) {
                    if (!rest.isEmpty()) {
                        rest.append('\n');
                    }
                    rest.append(lines[i]);
                }
                return new Body(paths, rest.toString().trim());
            }
        }
        return new Body(null, all);
    }

    /** What follows {@code reference} on the command line. */
    private static String remainder(String tokens, String reference) {
        int at = tokens.indexOf(reference);
        return at < 0 ? "" : tokens.substring(at + reference.length()).trim();
    }

    private static String join(String inline, String following) {
        String below = following == null ? "" : following.trim();
        if (inline.isEmpty()) {
            return below;
        }
        return below.isEmpty() ? inline : inline + "\n" + below;
    }
}
