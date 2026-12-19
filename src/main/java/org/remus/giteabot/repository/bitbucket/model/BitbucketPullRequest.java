package org.remus.giteabot.repository.bitbucket.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.remus.giteabot.repository.model.PullRequestState;

/**
 * API response model for a Bitbucket Cloud pull request.
 * Returned by GET /repositories/{workspace}/{repo}/pullrequests/{pr_id}
 * <p>
 * A missing {@code source} or {@code destination} is read as an endpoint without coordinates,
 * so callers never have to null-check the nested objects.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BitbucketPullRequest(
        String title,
        String description,
        String state,
        Endpoint source,
        Endpoint destination
) {

    public BitbucketPullRequest {
        source = source == null ? Endpoint.EMPTY : source;
        destination = destination == null ? Endpoint.EMPTY : destination;
    }

    /**
     * Maps Bitbucket's {@code state} onto {@link PullRequestState}; a superseded pull request is
     * closed without being merged.
     */
    public PullRequestState toPullRequestState() {
        return switch (String.valueOf(state)) {
            case "OPEN" -> PullRequestState.OPEN;
            case "MERGED" -> PullRequestState.MERGED;
            case "DECLINED", "SUPERSEDED" -> PullRequestState.CLOSED_WITHOUT_MERGE;
            default -> null;
        };
    }

    public boolean isOpen() {
        return "OPEN".equals(state);
    }

    /** The source or destination side of a pull request: a branch and commit in a repository. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Endpoint(Branch branch, Commit commit, Repository repository) {

        static final Endpoint EMPTY = new Endpoint(null, null, null);

        public String branchName() {
            return branch == null ? null : branch.name();
        }

        /** The commit hash as Bitbucket reports it, which may be abbreviated. */
        public String commitHash() {
            return commit == null ? null : commit.hash();
        }

        /** The repository as {@code workspace/repo_slug}. */
        public String repositoryFullName() {
            return repository == null ? null : repository.fullName();
        }

        public String repositoryUuid() {
            return repository == null ? null : repository.uuid();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Branch(String name) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Commit(String hash) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Repository(@JsonProperty("full_name") String fullName, String uuid) {
    }
}
