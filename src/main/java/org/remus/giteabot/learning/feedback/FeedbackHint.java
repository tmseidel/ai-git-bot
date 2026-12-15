package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.learning.feedback.model.FeedbackVerdict;

/**
 * The feedback hint appended to a published review when the bot collects feedback.
 *
 * <p>It lives outside the renderer: rendering is a pure function of the stored review, while whether
 * a bot accepts feedback is a configuration fact at publication time. A bot with collection disabled
 * appends nothing rather than advertising a command that would be refused.</p>
 */
public final class FeedbackHint {

    private FeedbackHint() {
    }

    /**
     * @param mention         the bot's provider mention, e.g. {@code @ai_bot}
     * @param outputReference the review this hint is attached to
     * @return the hint block, or {@code null} when the review should not advertise feedback
     */
    public static String forReview(String mention, String outputReference) {
        return forReview(mention, outputReference, null);
    }

    /**
     * As {@link #forReview(String, String)}, in the bot's response language (#680; {@code null}:
     * English). The command words and verdict tokens stay untranslated: they are what the command
     * parser accepts.
     */
    public static String forReview(String mention, String outputReference, String language) {
        if (mention == null || mention.isBlank() || outputReference == null) {
            return null;
        }
        String exampleTarget = outputReference + "-F1";
        return "---\n" + BotLanguages.text(language, "review.feedbackHint", mention, exampleTarget,
                FeedbackVerdict.tokens(), outputReference);
    }
}
