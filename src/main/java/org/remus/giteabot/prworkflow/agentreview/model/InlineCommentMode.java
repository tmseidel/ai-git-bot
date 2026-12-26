package org.remus.giteabot.prworkflow.agentreview.model;

import java.util.Locale;
import java.util.Optional;

/** What an agentic review posts on the changed lines, chosen per workflow configuration. */
public enum InlineCommentMode {

    /** Nothing: the review comment has everything. */
    OFF,

    /** Suggested changes, where the provider can apply them with one click. */
    SUGGESTIONS,

    /** Whole findings, which the review comment then only lists. */
    FINDINGS;

    /** The mode for a persisted or imported value, or empty when it names none. */
    public static Optional<InlineCommentMode> parse(Object raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String text = raw.toString().trim().toUpperCase(Locale.ROOT);
        for (InlineCommentMode mode : values()) {
            if (mode.name().equals(text)) {
                return Optional.of(mode);
            }
        }
        return Optional.empty();
    }
}
