package org.remus.giteabot.repository;

import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.PullRequestState;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;
import org.remus.giteabot.repository.model.WorkflowRunStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Provider-agnostic interface for the REST API of a repository provider (pull requests,
 * reviews, comments, branches, files). Implementations exist for Gitea
 * ({@link org.remus.giteabot.repository.gitea.GiteaApiClient}), GitHub
 * ({@link org.remus.giteabot.repository.github.GitHubApiClient}), GitLab
 * ({@link org.remus.giteabot.repository.gitlab.GitLabApiClient}), Bitbucket Cloud
 * ({@link org.remus.giteabot.repository.bitbucket.BitbucketApiClient}) and Azure DevOps
 * ({@link org.remus.giteabot.repository.azuredevops.AzureDevopsApiClient}).
 * <p>
 * A client only talks to the API; it holds no Git credentials. Everything else about reaching
 * an integration — URLs, Git remotes, transport and credentials, provider naming conventions —
 * belongs to its {@link RepositoryPlatform}, whose {@linkplain RepositoryPlatform#getClient()
 * client} this is. Both are built per {@link org.remus.giteabot.admin.entity.GitIntegration} by
 * {@link org.remus.giteabot.admin.RepositoryPlatformFactory}.
 */
public interface RepositoryApiClient {

    // ---- Authenticated account ----

    /**
     * Fetches the account this client's token authenticates as. The account is the same for every
     * owner; {@code owner} only says where to ask. Only Azure DevOps needs that: an integration on
     * {@code https://dev.azure.com} serves many organizations, and a token scoped to some of them can
     * only be identified inside one of those; a blank {@code owner} falls back to the organization the
     * URL names, or throws {@link OwnerRequiredException}. Every other provider ignores {@code owner}. Callers
     * should go through {@link RepositoryPlatform#getUser(String)}, which caches the result for a
     * limited time.
     */
    RepositoryUser getAuthenticatedUser(String owner);

    // ---- Pull request operations ----

    /**
     * Returns the unified diff of a pull request, or {@code null} when it could not be
     * determined.
     */
    String getPullRequestDiff(String owner, String repo, Long pullNumber);

    void postReviewComment(String owner, String repo, Long pullNumber, String body);

    default void postReviewAction(String owner, String repo, Long pullNumber, PostReviewAction action) {
        // Most providers do not support post-review state changes.
    }

    /**
     * Submits the review {@code body} and the final {@code action} as a single
     * review. GitHub and Gitea override this to land both in one review entry;
     * the default splits them for providers (e.g. GitLab) where the state change
     * is a distinct operation.
     */
    default void postReview(String owner, String repo, Long pullNumber, String body, PostReviewAction action) {
        postReviewComment(owner, repo, pullNumber, body);
        postReviewAction(owner, repo, pullNumber, action);
    }

    /**
     * Posts a regular top-level comment on a pull/merge request conversation.
     * <p>
     * Providers like GitHub and Gitea can often reuse the same underlying endpoint as issue comments,
     * while GitLab requires a merge-request-specific endpoint.
     *
     * @return the provider-specific ID addressing the new comment (e.g. a numeric ID, or a
     *         thread/comment pair on Azure DevOps) for {@link #updatePullRequestComment}, or
     *         {@code null} if the response has no usable ID; callers that only need to publish a
     *         comment can ignore the return value
     */
    CommentId postPullRequestComment(String owner, String repo, Long pullNumber, String body);

    /**
     * Updates a top-level PR comment owned by the authenticated account.
     *
     * @param commentId an ID returned by this client's {@link #postPullRequestComment}
     */
    default void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        throw new UnsupportedOperationException("Updating PR comments is not supported");
    }

    /** Returns the positive integral ID from a comment response, or {@code null} if unavailable. */
    static CommentId.NumericCommentId commentId(Map<?, ?> response) {
        Long id = positiveIntegral(response == null ? null : response.get("id"));
        return id == null ? null : CommentId.NumericCommentId.of(id);
    }

    /**
     * Returns {@code value} as a positive number when a JSON response decoded it as an
     * {@link Integer} or {@link Long}; {@code null} for anything else (absent, fractional,
     * textual, zero or negative).
     */
    static Long positiveIntegral(Object value) {
        long number = switch (value) {
            case Integer i -> i;
            case Long l -> l;
            case null, default -> 0L;
        };
        return number > 0 ? number : null;
    }

    /**
     * Attaches an artifact (test screenshot, trace, log file, …) to a pull
     * request as a Markdown-rendered comment.
     *
     * <p>The default implementation works for every provider via the existing
     * {@link #postPullRequestComment(String, String, Long, String)} endpoint
     * and is the fallback used by the {@code attach-artifact} PR-workflow
     * tool: image artifacts are inlined as a {@code data:} URI, text
     * artifacts are inlined inside a fenced code block (truncated at 64 KiB),
     * binary non-image artifacts are summarised with size + SHA-256. Provider
     * implementations may override this to push to a real attachment store
     * (GitHub Releases assets, GitLab uploads, Bitbucket downloads, …) and
     * link the resulting URL instead.</p>
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param pullNumber  target pull request number
     * @param fileName    display file name (used in the comment header / link text)
     * @param contentType MIME type, e.g. {@code image/png} or {@code text/plain}; may be {@code null}
     * @param payload     raw artifact bytes; never {@code null}
     */
    default void attachPullRequestArtifact(String owner, String repo, Long pullNumber,
                                           String fileName, String contentType, byte[] payload) {
        ArtifactCommentRenderer.RenderedComment rendered =
                ArtifactCommentRenderer.render(fileName, contentType, payload);
        postPullRequestComment(owner, repo, pullNumber, rendered.markdown());
    }

    /**
     * Posts a regular top-level comment on an issue.
     */
    void postIssueComment(String owner, String repo, Long issueNumber, String body);

    /**
     * Returns top-level comments on an issue or issue-like pull request discussion, in the order
     * the provider lists them (GitLab: newest first). Notes the provider generates itself are
     * included and marked {@linkplain IssueComment#system() system}.
     * Default implementation returns an empty list.
     */
    default List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        return List.of();
    }

    void addReaction(String owner, String repo, CommentId commentId, String reaction);

    /**
     * Adds a reaction to a pull request itself, rather than to a comment.
     * Default implementation is a no-op for providers without support.
     */
    default void addPullRequestReaction(String owner, String repo, Long pullNumber, String reaction) {
        // no-op by default; override where the provider supports it
    }

    /**
     * Adds a reaction to an issue itself.
     * Default implementation is a no-op for providers without support.
     */
    default void addIssueReaction(String owner, String repo, Long issueNumber, String reaction) {
        // no-op by default; override where the provider supports it
    }

    void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                 String filePath, int line, String body);

    List<Review> getReviews(String owner, String repo, Long pullNumber);

    List<ReviewComment> getReviewComments(String owner, String repo,
                                                     Long pullNumber, Long reviewId);

    /**
     * Returns the commits of a pull request in the order the provider reports them.
     * Default implementation returns an empty list.
     *
     * @return the commits; never {@code null}, empty when the pull request has no
     *         commits or the provider does not support this lookup. Individual
     *         {@link PullRequestCommit#sha()} / {@link PullRequestCommit#message()}
     *         values may be {@code null}.
     */
    default List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        return List.of();
    }

    /**
     * Fetches an issue's title, description, state and author.
     *
     * @return the issue, or empty when the provider does not support this lookup
     */
    default Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        return Optional.empty();
    }

    /**
     * Searches the repository's issues for {@code query}.
     * Default implementation returns an empty list.
     */
    default List<IssueDetails> searchIssues(String owner, String repo, String query) {
        return List.of();
    }

    default Long createIssue(String owner, String repo, String title, String body) {
        throw new UnsupportedOperationException("Creating issues is not supported by this repository provider");
    }

    /**
     * Assigns an issue to the given account.
     * <p>
     * The default implementation throws {@link UnsupportedOperationException};
     * providers that support issue assignment override it. Implementations
     * throw {@link IllegalArgumentException} when the account does not exist
     * or is not assignable on the target repository, and the usual HTTP
     * client exceptions for provider/permission failures.
     */
    default void assignIssue(String owner, String repo, Long issueNumber, String assignee) {
        throw new UnsupportedOperationException("Issue assignment is not supported by this repository provider");
    }

    /**
     * Fetches the pull-request title, body, state and head / base ref and SHA from the provider.
     * Used to "hydrate" webhook payloads that lack the pull-request object —
     * most notably GitHub {@code issue_comment} events which carry only the
     * issue, not the PR.
     *
     * @return the details, or empty when the provider does not support this lookup
     */
    default Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        return Optional.empty();
    }

    /**
     * Fetches the current PR head SHA, or {@code null} if it cannot be determined.
     * Providers may override this to avoid fetching unrelated PR details.
     */
    default String getPullRequestHeadSha(String owner, String repo, Long pullNumber) {
        return getPullRequestDetails(owner, repo, pullNumber).map(PullRequestDetails::headSha).orElse(null);
    }

    /**
     * Returns the reported commit SHA. Providers that abbreviate IDs resolve them in the named
     * repository, returning {@code null} if they cannot confirm the full ID.
     */
    default String resolveCommitSha(String repositoryFullName, String sha) {
        return sha;
    }

    /**
     * Re-fetches whether a PR is open for workflow writes. The default relies on the
     * state mapped by {@link #getPullRequestDetails}; other providers override it. Missing state denies
     * writes, and API failures propagate to the workflow.
     */
    default boolean isPullRequestOpen(String owner, String repo, Long pullNumber) {
        return getPullRequestDetails(owner, repo, pullNumber)
                .map(PullRequestDetails::state)
                .filter(PullRequestState.OPEN::equals)
                .isPresent();
    }

    /**
     * Returns whether writable PR workspaces must resolve the provider's
     * authoritative head repository before cloning. Providers returning
     * {@code true} must implement {@link #getPullRequestHead} and fail closed
     * when the source repository cannot be determined.
     */
    default boolean requiresAuthoritativePullRequestHead() {
        return false;
    }

    /**
     * Resolves the repository and branch that own a pull request head.
     * Called only when {@link #requiresAuthoritativePullRequestHead()} is true.
     */
    default PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                               String expectedBranch) {
        throw new UnsupportedOperationException(
                "Authoritative pull-request head resolution is not supported by this provider");
    }

    /**
     * Returns the ref under which the <em>target</em> repository publishes a pull
     * request's head commit. Gitea and GitHub use {@code refs/pull/<n>/head};
     * GitLab keeps the same commit under {@code refs/merge-requests/<n>/head}.
     * Providers that publish no such ref (Bitbucket Cloud, Azure DevOps) keep the
     * default — it is only a fallback and fails on its own terms there.
     */
    default String getPullRequestHeadRef(Long pullNumber) {
        return "refs/pull/" + pullNumber + "/head";
    }

    // ---- Repository operations ----

    String getDefaultBranch(String owner, String repo);

    /**
     * Returns the recursive tree of {@code repo} at {@code ref}: files, directories
     * and other entries such as submodules (see {@link RepositoryTreeEntry.Type}).
     * Providers with paginated listings may return only the first page, so large
     * repositories can be truncated.
     *
     * @return the tree entries; never {@code null}, empty when the provider returns
     *         no tree
     */
    List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref);

    String getFileContent(String owner, String repo, String path, String ref);


    Long createPullRequest(String owner, String repo, String title, String body,
                           String head, String base);

    // ---- CI workflow operations (M6 — CI action deployment strategy) ----

    /**
     * Triggers a provider-native CI workflow / pipeline. Implementations
     * return an opaque provider-assigned run id ({@code workflow run id} on
     * GitHub / Gitea Actions, {@code pipeline id} on GitLab CI, {@code build
     * uuid} on Bitbucket Pipelines) that the bot persists in
     * {@code deployment_handle_json} and feeds back into
     * {@link #getWorkflowRun(String, String, String)} and
     * {@link #getWorkflowRunOutputs(String, String, String)}.
     *
     * <p>The default implementation throws
     * {@link UnsupportedOperationException} so the bot fails fast when the
     * operator picks a {@code CI_ACTION} deployment target on a provider that
     * has not (yet) been ported.</p>
     */
    default String dispatchWorkflow(WorkflowDispatchRequest request) {
        throw new UnsupportedOperationException(
                "Workflow dispatch is not supported by this repository provider");
    }

    /**
     * Returns the current status of a workflow run / pipeline previously
     * dispatched via {@link #dispatchWorkflow(WorkflowDispatchRequest)}. Must
     * be safe to poll on a tight schedule (polling cadence is operator
     * configurable, default 15 s).
     *
     * <p>Default implementation throws
     * {@link UnsupportedOperationException}; the {@code CiActionPoller}
     * catches this and translates it into {@link WorkflowRunStatus#NOT_FOUND}
     * so the run does not get stuck in {@code WAITING_DEPLOY} forever.</p>
     */
    default WorkflowRunStatus getWorkflowRun(String owner, String repo, String runId) {
        throw new UnsupportedOperationException(
                "Workflow run lookup is not supported by this repository provider");
    }

    /**
     * Returns named outputs produced by the workflow run. Used by the
     * {@code CI_ACTION} deployment strategy to extract a {@code preview_url}
     * after the workflow has completed.
     *
     * <p>Per-provider semantics:</p>
     * <ul>
     *     <li><b>GitLab:</b> pipeline trigger variables ({@code GET
     *         /projects/:id/pipelines/:id/variables}).</li>
     *     <li><b>GitHub / Gitea / Bitbucket:</b> not exposed via REST API in a
     *         generic way; the default implementation returns an empty map and
     *         operators are expected to either echo the preview URL through
     *         the bot's {@code callbackUrl} (preferred) or rely on the
     *         {@code DeploymentTarget.previewUrlTemplate} fallback.</li>
     * </ul>
     */
    default Map<String, String> getWorkflowRunOutputs(String owner, String repo, String runId) {
        return Map.of();
    }
}
