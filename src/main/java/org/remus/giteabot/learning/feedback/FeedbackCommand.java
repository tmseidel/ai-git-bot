package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.learning.feedback.model.FeedbackTarget;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;

/**
 * A parsed {@code @bot feedback …} command.
 *
 * <p>Every one of these is consumed by the feedback pipeline: a recognized but unusable command
 * becomes {@link Help} and gets a short explanation, never an AI conversation, so malformed input
 * cannot start code review, code changes, test generation, or a coding session.</p>
 */
public sealed interface FeedbackCommand {

    record Submit(FeedbackTarget target, FeedbackVerdict verdict, String reason)
            implements FeedbackCommand {
    }

    record Retract(String reference) implements FeedbackCommand {
    }

    /**
     * {@code repositoryWide} distinguishes {@code feedback list repository} from {@code list};
     * {@code cursor} is the opaque {@code page: <cursor>} continuation of a previous page, checked
     * against the caller's own scope (see {@link FeedbackCursor}).
     */
    record ListRecords(boolean repositoryWide, String cursor) implements FeedbackCommand {
    }

    record Show(String reference) implements FeedbackCommand {
    }

    /** Recognized as feedback, but not actionable; {@code text} says why. */
    record Help(LocalizedText text) implements FeedbackCommand {

        /** The explanation in English. */
        public String message() {
            return text.english();
        }
    }
}
