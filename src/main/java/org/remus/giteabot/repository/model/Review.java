package org.remus.giteabot.repository.model;

/** Provider-agnostic interface for a pull request review. */
public interface Review {

    /**
     * Returns the provider-assigned review ID, used as the {@code reviewId} argument of
     * {@link org.remus.giteabot.repository.RepositoryApiClient#getReviewComments(String, String, Long, Long)}.
     * For GitLab this is the first note's ID in the discussion. May be {@code null} when the
     * provider has no review identifier (Azure DevOps reviewers).
     *
     * @return the review ID, or {@code null} when the provider has none
     */
    Long getId();

    /**
     * Returns the review's summary body, or {@code null} when the provider reports none.
     *
     * @return the review body, or {@code null} when absent
     */
    String getBody();

    /**
     * Returns the review state in the provider's vocabulary. GitLab maps a resolved first note to
     * {@code APPROVED} and everything else to {@code COMMENT}; Azure DevOps maps the reviewer's
     * vote to values such as {@code APPROVED} or {@code REJECTED}. GitHub and Gitea pass their
     * provider's state string through.
     *
     * @return the review state
     */
    String getState();

    /**
     * Returns the submission time as the provider reports it (normally an ISO-8601 timestamp),
     * or {@code null} when the provider gives none.
     *
     * @return the submission timestamp, or {@code null} when absent
     */
    String getSubmittedAt();

    /**
     * Returns the number of comments in the review, or {@code null} when the provider does not
     * report it (GitHub, Bitbucket Cloud and Azure DevOps always return {@code null}).
     *
     * @return the comment count, or {@code null} when not reported
     */
    Integer getCommentsCount();
}
