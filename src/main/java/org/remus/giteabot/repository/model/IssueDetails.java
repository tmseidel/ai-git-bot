package org.remus.giteabot.repository.model;

/**
 * Provider-agnostic issue, as returned by the issue lookup and search.
 *
 * @param number the issue number users refer to it by (GitLab: the {@code iid}); may be {@code null}
 * @param title  the title; may be {@code null}
 * @param body   the description; may be {@code null}
 * @param state  the state as the provider reports it (e.g. {@code open}, {@code opened},
 *               {@code closed}, {@code resolved}); may be {@code null}
 * @param webUrl the issue's page on the provider; may be {@code null}
 * @param author who opened the issue; {@link IssueAuthor#UNKNOWN} when the provider did not report it
 */
public record IssueDetails(Long number, String title, String body, String state, String webUrl,
                           IssueAuthor author) {

    public IssueDetails {
        author = author != null ? author : IssueAuthor.UNKNOWN;
    }
}
