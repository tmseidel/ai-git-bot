package org.remus.giteabot.repository.azuredevops.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestState;

// https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-requests/get-pull-request-by-id?view=azure-devops-rest-6.0&tabs=HTTP#gitpullrequest
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitPullRequest(
        String title,
        String description,
        String status,
        String sourceRefName,
        String targetRefName,
        GitCommitRef lastMergeSourceCommit,
        GitCommitRef lastMergeTargetCommit,
        GitRepository repository,
        /* Present only for a pull request from a fork. */
        GitForkRef forkSource
) {

    public String lastMergeSourceCommitId() {
        return lastMergeSourceCommit == null ? null : lastMergeSourceCommit.getCommitId();
    }

    public String lastMergeTargetCommitId() {
        return lastMergeTargetCommit == null ? null : lastMergeTargetCommit.getCommitId();
    }

    /** The id of the target repository, or {@code null} when it is not reported. */
    public String repositoryId() {
        return repository == null ? null : repository.id();
    }

    /**
     * Maps an Azure DevOps pull request onto {@link PullRequestDetails}. Azure DevOps
     * reports the lifecycle as {@code status} ({@code active}, {@code completed},
     * {@code abandoned}) and the head / base as {@code sourceRefName} /
     * {@code targetRefName} plus {@code lastMergeSourceCommit} / {@code lastMergeTargetCommit}.
     */
    public PullRequestDetails toPullRequestDetails() {
        PullRequestState state = switch (String.valueOf(status)) {
            case "active" -> PullRequestState.OPEN;
            case "completed" -> PullRequestState.MERGED;
            case "abandoned" -> PullRequestState.CLOSED_WITHOUT_MERGE;
            default -> null;
        };
        return new PullRequestDetails(title, description, state,
                sourceRefName, lastMergeSourceCommitId(),
                targetRefName, lastMergeTargetCommitId());
    }

    // https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-requests/get-pull-request-by-id?view=azure-devops-rest-6.0&tabs=HTTP#gitforkref
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitForkRef(GitRepository repository) {
    }

    // https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-requests/get-pull-request-by-id?view=azure-devops-rest-6.0&tabs=HTTP#gitrepository
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GitRepository(String id, String name, TeamProjectReference project) {

        public String projectName() {
            return project == null ? null : project.name();
        }
    }

    // https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-requests/get-pull-request-by-id?view=azure-devops-rest-6.0&tabs=HTTP#teamprojectreference
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TeamProjectReference(String name) {
    }
}
