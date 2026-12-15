package org.remus.giteabot.repository.model;

/** Provider-agnostic interface for a pull request review comment. */
public interface ReviewComment {

    /**
     * Returns the provider-specific comment ID. GitHub, Gitea, GitLab and Bitbucket Cloud use a
     * numeric ID; Azure DevOps uses a thread/comment pair. May be {@code null} when the provider's
     * response carries no ID.
     *
     * @return the comment ID, or {@code null} when absent
     */
    CommentId getId();

    /**
     * Returns the comment text, or {@code null} when the provider sends none.
     *
     * @return the comment text, or {@code null} when absent
     */
    String getBody();

    /**
     * Returns the repository-relative path of the file the comment is anchored to, or
     * {@code null} for a top-level comment without file context.
     *
     * @return the file path, or {@code null} for a top-level comment
     */
    String getPath();

    /**
     * Returns the surrounding diff hunk, or {@code null} when the provider does not include one
     * (GitLab and Azure DevOps do not).
     *
     * @return the diff hunk, or {@code null} when not reported
     */
    String getDiffHunk();

    /**
     * Returns the line number in the file the comment applies to, or {@code null} when none is
     * reported.
     *
     * @return the line number, or {@code null} when not reported
     */
    Integer getLine();

    /**
     * The id of the comment's author, the same as {@link RepositoryUser#id()} for the same account
     * (Bitbucket: {@code account_id}; Azure DevOps: the identity GUID); {@code null} when unknown.
     *
     * @return the author's user ID, or {@code null} when unknown
     */
    String getUserId();
}
