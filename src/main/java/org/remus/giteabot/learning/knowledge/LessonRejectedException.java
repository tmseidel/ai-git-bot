package org.remus.giteabot.learning.knowledge;

import lombok.Getter;
import org.remus.giteabot.config.model.LocalizedText;

/**
 * A lesson command that was understood but cannot be carried out. The text is written for the
 * commenter and is the whole reply: the command is consumed, never forwarded to an AI agent.
 * {@link #getMessage()} is its English form; the reply uses {@link #getText()} in the bot's
 * language (#687).
 */
@Getter
public class LessonRejectedException extends RuntimeException {

    private final String code;
    private final LocalizedText text;

    public LessonRejectedException(String code, LocalizedText text) {
        super(text.english());
        this.code = code;
        this.text = text;
    }

}
