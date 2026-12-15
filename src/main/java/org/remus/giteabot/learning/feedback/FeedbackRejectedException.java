package org.remus.giteabot.learning.feedback;

import org.remus.giteabot.config.model.LocalizedText;

/**
 * A feedback command that was understood but cannot be carried out. The text is written for the
 * commenter and is the whole reply: the command is consumed here, never forwarded to an AI agent.
 * {@link #getMessage()} is its English form; the reply uses {@link #getText()} in the bot's
 * language (#687).
 */
public class FeedbackRejectedException extends RuntimeException {

    private final String code;
    private final LocalizedText text;

    public FeedbackRejectedException(String code, LocalizedText text) {
        super(text.english());
        this.code = code;
        this.text = text;
    }

    public String getCode() {
        return code;
    }

    public LocalizedText getText() {
        return text;
    }
}
