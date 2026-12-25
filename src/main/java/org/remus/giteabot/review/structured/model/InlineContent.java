package org.remus.giteabot.review.structured.model;

/** What the comment on a finding's lines contains. */
public enum InlineContent {

    /** Its title and the suggested change; the review comment has the rest. */
    SUGGESTION,

    /** The whole finding. */
    FINDING
}
