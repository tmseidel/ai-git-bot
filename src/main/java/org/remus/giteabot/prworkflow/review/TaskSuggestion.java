package org.remus.giteabot.prworkflow.review;

/**
 * One advisory task suggestion returned by InsightAll for an MR.
 *
 * <p>All four values are untrusted server input. The renderer validates the confirmation URL and
 * escapes the text fields before they are placed in a review comment.</p>
 */
public record TaskSuggestion(String title, String projectName, String evidence, String confirmUrl) {
}
