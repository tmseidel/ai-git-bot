package org.remus.giteabot.repository.github.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** A review thread of a pull request in GitHub's GraphQL API, with its first comments. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitHubReviewThread(String id, @JsonProperty("isResolved") boolean resolved, Comments comments) {

    /** The text the thread starts with, or {@code null} without one. */
    public String firstBody() {
        return comments == null || comments.nodes() == null || comments.nodes().isEmpty()
                ? null : comments.nodes().getFirst().body();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Comments(List<Comment> nodes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Comment(String body) {
    }

    /** One page of a pull request's review threads. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page(PageInfo pageInfo, List<GitHubReviewThread> nodes) {
    }

    /** @param endCursor where the next page starts */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageInfo(boolean hasNextPage, String endCursor) {
    }

    /** Data of the query for the review threads of a pull request. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QueryData(Repository repository) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Repository(PullRequest pullRequest) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PullRequest(Page reviewThreads) {
    }

    /** Data of the mutation that resolves a review thread. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolveData(ResolvePayload resolveReviewThread) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolvePayload(GitHubReviewThread thread) {
    }
}
