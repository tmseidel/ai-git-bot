package org.remus.giteabot.repository.model;

/**
 * Provider-agnostic interface for a pull request review.
 * Implementations exist for Gitea ({@link org.remus.giteabot.repository.gitea.model.GiteaReview}),
 * GitHub ({@link org.remus.giteabot.repository.github.model.GitHubReview}), and Bitbucket Cloud
 * ({@link org.remus.giteabot.repository.bitbucket.model.BitbucketReview}),
 * with future support for GitLab, etc.
 */
public interface Review {

    Long getId();

    String getBody();

    String getState();

    String getSubmittedAt();

    Integer getCommentsCount();
}
