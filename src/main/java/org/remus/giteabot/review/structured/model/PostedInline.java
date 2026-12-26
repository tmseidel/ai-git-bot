package org.remus.giteabot.review.structured.model;

/**
 * A comment on the pull request's lines that a finding, or the earlier finding it carries over,
 * already has.
 *
 * @param reference  the finding the comment was posted for; the one it names
 * @param content    what the comment contains
 * @param suggestion the change it suggests, or {@code null}
 */
public record PostedInline(String reference, InlineContent content, CodeSuggestion suggestion) {

    /** Whether the comment has the given content and, if there is one, the suggested change. */
    public boolean covers(InlineContent wanted, CodeSuggestion wantedSuggestion) {
        return (content == InlineContent.FINDING || content == wanted)
                && (wantedSuggestion == null || wantedSuggestion.sameChange(suggestion));
    }
}
