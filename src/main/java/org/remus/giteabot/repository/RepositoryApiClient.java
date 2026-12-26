package org.remus.giteabot.repository;

import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.InlineComment;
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
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Provider-agnostic interface for the REST API of a repository provider (pull requests,
 * reviews, comments, issues, branches, files and CI workflows).
 * <p>
 * A client exposes the provider's API operations. Everything else about reaching an integration —
 * URLs, Git remotes, transport and credentials, provider naming conventions — belongs to its
 * {@link RepositoryPlatform}, whose {@linkplain RepositoryPlatform#getClient() client} this is.
 * Both are built per {@link org.remus.giteabot.admin.entity.GitIntegration} by
 * {@link org.remus.giteabot.admin.RepositoryPlatformFactory}. Most clients only talk to the API;
 * Azure DevOps also computes pull request diffs through the platform's Git remote because it
 * exposes no patch endpoint.
 * <p>
 * Support varies by provider: an operation a provider does not implement either does nothing or
 * throws {@link UnsupportedOperationException}, as documented on the method. Several Azure DevOps
 * comment and lookup operations are best-effort and log a failed request instead of propagating
 * it; the method documentation calls out where that affects the contract.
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
     *
     * @param owner repository owner to ask in; only used by Azure DevOps, and may be {@code null}
     *              or blank when the integration URL names the organization
     * @return the account the token authenticates as; never {@code null}
     * @throws OwnerRequiredException when Azure DevOps is asked without an owner and the
     *                                integration URL names no organization
     */
    RepositoryUser getAuthenticatedUser(String owner);

    // ---- Pull request operations ----

    /**
     * Returns the unified diff of a pull request, or {@code null} when it could not be
     * determined.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull request number
     * @return the unified diff, or {@code null} when the provider cannot determine it
     */
    String getPullRequestDiff(String owner, String repo, Long pullNumber);

    /**
     * Posts a review-style comment on a pull request. GitHub and Gitea submit it as a review
     * with state {@code COMMENT}; GitLab and Bitbucket post a pull/merge request comment;
     * Azure DevOps opens an active comment thread. No formal review state is changed; use
     * {@link #postReview} or {@link #postReviewAction} to approve or request changes.
     * <p>
     * Only workflows that take a formal decision may use this: Gitea and GitHub show the latest
     * review of a reviewer, and a {@code COMMENT} review replaces the bot's approve or
     * request-changes there. Workflows that only report a result use
     * {@link #postPullRequestComment} instead.
     * <p>
     * Unlike {@link #postPullRequestComment}, no comment ID is returned, so the posted comment
     * cannot be addressed later. Provider failures propagate, except on Azure DevOps, which logs
     * the failure and returns.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param body       comment body (Markdown)
     */
    void postReviewComment(String owner, String repo, Long pullNumber, String body);

    /**
     * Applies a formal review action to a pull request independently of a review body.
     * GitLab and Azure DevOps override this: GitLab approves or requests changes on the merge
     * request, and Azure DevOps casts the matching reviewer vote. GitHub, Gitea and Bitbucket
     * Cloud inherit the default no-op; GitHub and Gitea submit the action together with the
     * review in {@link #postReview}. {@link PostReviewAction#NONE} is a no-op on every provider.
     * Provider failures propagate, except on Azure DevOps, which logs the failure and continues.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param action     the formal action to apply; must not be {@code null}, and
     *                   {@link PostReviewAction#NONE} does nothing
     */
    default void postReviewAction(String owner, String repo, Long pullNumber, PostReviewAction action) {
        // Most providers do not support post-review state changes.
    }

    /**
     * Submits the review {@code body} together with the final {@code action}. GitHub and Gitea
     * override this to land both in one review entry; the default posts the comment via
     * {@link #postReviewComment} and then applies the action via {@link #postReviewAction} for
     * providers (e.g. GitLab) where the state change is a distinct operation.
     * <p>
     * In the default the review is already posted when the action is sent, so an action the
     * provider refuses (see {@link DeliveryFailures#isDefiniteRefusal}), e.g. GitLab's 401 for
     * approving a merge request the bot already approved, is logged and skipped: posting the
     * review again would duplicate it. Uncertain failures are rethrown.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param body       review body (Markdown)
     * @param action     formal review action to submit; {@link PostReviewAction#NONE} posts a
     *                   comment review
     */
    default void postReview(String owner, String repo, Long pullNumber, String body, PostReviewAction action) {
        postReviewComment(owner, repo, pullNumber, body);
        try {
            postReviewAction(owner, repo, pullNumber, action);
        } catch (RuntimeException e) {
            if (!DeliveryFailures.isDefiniteRefusal(e)) {
                throw e;
            }
            LoggerFactory.getLogger(RepositoryApiClient.class).warn("""
                    The provider refused the {} decision on PR #{} in {}/{}: {} — the review stays posted \
                    without it""", action, pullNumber, owner, repo, e.getMessage());
        }
    }

    /**
     * Posts a regular top-level comment on a pull/merge request conversation.
     * <p>
     * Providers like GitHub and Gitea reuse the same underlying endpoint as issue comments, while
     * GitLab requires a merge-request-specific endpoint. Azure DevOps creates a comment thread
     * that it closes immediately, so bot comments do not count as unresolved discussions.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param body       comment body (Markdown)
     * @return the provider-specific ID addressing the new comment (a numeric ID on GitHub, Gitea,
     *         GitLab and Bitbucket Cloud, or a thread/comment pair on Azure DevOps) for
     *         {@link #updatePullRequestComment}, or {@code null} if the response has no usable ID;
     *         on Azure DevOps it is also {@code null} when the request fails. Callers that only
     *         need to publish a comment can ignore the return value.
     */
    CommentId postPullRequestComment(String owner, String repo, Long pullNumber, String body);

    /**
     * Updates a top-level PR comment owned by the authenticated account.
     * The default implementation throws {@link UnsupportedOperationException}; every bundled
     * provider overrides it.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param commentId  an ID returned by this client's {@link #postPullRequestComment}
     * @param body       replacement comment body (Markdown)
     * @throws UnsupportedOperationException when the provider does not support updating comments
     */
    default void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        throw new UnsupportedOperationException("Updating PR comments is not supported");
    }

    /**
     * Returns the positive integral ID from a comment response, or {@code null} if unavailable.
     *
     * @param response decoded JSON response, may be {@code null}
     * @return the comment ID, or {@code null} when the response carries no positive integral
     *         {@code id}
     */
    static CommentId.NumericCommentId commentId(Map<?, ?> response) {
        Long id = positiveIntegral(response == null ? null : response.get("id"));
        return id == null ? null : CommentId.NumericCommentId.of(id);
    }

    /**
     * Returns {@code value} as a positive number when a JSON response decoded it as an
     * {@link Integer} or {@link Long}; {@code null} for anything else (absent, fractional,
     * textual, zero or negative).
     *
     * @param value decoded JSON value
     * @return the positive number, or {@code null} when {@code value} is not a positive
     *         {@link Integer} or {@link Long}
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
     * Posts a regular top-level comment on an issue. Azure DevOps does not support work item
     * comments and throws {@link UnsupportedOperationException}.
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @param body        comment body (Markdown)
     * @return the ID addressing the new comment for {@link #updateIssueComment}, or {@code null}
     *         if the response has no usable ID. Callers that only need to publish a comment can
     *         ignore the return value.
     */
    CommentId postIssueComment(String owner, String repo, Long issueNumber, String body);

    /**
     * Updates a top-level issue comment owned by the authenticated account. The default
     * implementation throws {@link UnsupportedOperationException}; every bundled provider with
     * issue comments overrides it.
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @param commentId   an ID returned by this client's {@link #postIssueComment}
     * @param body        replacement comment body (Markdown)
     * @throws UnsupportedOperationException when the provider does not support updating comments
     */
    default void updateIssueComment(String owner, String repo, Long issueNumber, CommentId commentId, String body) {
        throw new UnsupportedOperationException("Updating issue comments is not supported");
    }

    /**
     * Returns top-level comments on an issue, in the order the provider lists them. The order is
     * not normalized across providers; callers that need chronological order sort by
     * {@link IssueComment#createdAt()}. Notes the provider generates itself are included and
     * marked {@linkplain IssueComment#system() system}. GitHub and Gitea share the issue comment
     * endpoint with pull request conversations; GitLab has separate issue and merge request note
     * endpoints. Default implementation returns an empty list.
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @return the comments; never {@code null}, empty when there are none or the provider does
     *         not support the lookup
     */
    default List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        return List.of();
    }

    /**
     * Adds an emoji reaction to a comment.
     * <p>
     * GitHub and Gitea post the reaction to the comment. GitLab, Bitbucket Cloud and Azure DevOps
     * do not support reacting through the comment ID alone and ignore the call, so callers should
     * treat reactions as best-effort. The reaction is a provider-neutral name such as
     * {@link Reactions#EYES}.
     *
     * @param owner     repository owner
     * @param repo      repository name
     * @param commentId ID of the comment to react to, as returned by this client
     * @param reaction  reaction name, e.g. {@link Reactions#EYES}
     */
    void addReaction(String owner, String repo, CommentId commentId, String reaction);

    /**
     * Adds a reaction to a pull request itself, rather than to a comment.
     * Default implementation is a no-op for providers without support.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param reaction   reaction name, e.g. {@link Reactions#EYES}
     */
    default void addPullRequestReaction(String owner, String repo, Long pullNumber, String reaction) {
        // no-op by default; override where the provider supports it
    }

    /**
     * Adds a reaction to an issue itself.
     * Default implementation is a no-op for providers without support.
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @param reaction    reaction name, e.g. {@link Reactions#EYES}
     */
    default void addIssueReaction(String owner, String repo, Long issueNumber, String reaction) {
        // no-op by default; override where the provider supports it
    }

    /**
     * Posts a comment anchored to a file and line in a pull request's diff.
     * <p>
     * GitHub and Gitea submit a review containing one inline comment; GitLab creates a positioned
     * discussion at the new-file line (and skips posting if the merge request cannot be read);
     * Bitbucket posts an inline pull request comment; Azure DevOps opens a comment thread anchored
     * to the file's right-hand side.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param filePath   repository-relative path of the file to comment on
     * @param line       1-based line number in the new version of the file
     * @param body       comment body (Markdown)
     */
    void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                 String filePath, int line, String body);

    /**
     * Whether the provider lets a reader apply a suggested change from a pull request comment.
     * GitHub, GitLab, Bitbucket Cloud and Azure DevOps do; Gitea does not.
     */
    default boolean supportsInlineSuggestions() {
        return false;
    }

    /**
     * Posts a comment on lines of the pull request's diff, with the replacement it offers, if any,
     * in the provider's form for applying it with one click. A comment on a whole file goes on the file
     * itself; on Gitea, which has no such comments, on the comment's line.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param comment    the comment; it may only offer a replacement when
     *                   {@link #supportsInlineSuggestions()} is {@code true}
     */
    default void postInlineComment(String owner, String repo, Long pullNumber, InlineComment comment) {
        throw new UnsupportedOperationException(
                "Comments on a range of lines are not supported by this repository provider");
    }

    /**
     * Posts several comments as {@link #postInlineComment} does and returns those that were posted; a
     * failure is logged and does not stop the others. GitHub and Gitea post the comments on lines in
     * one review instead, so either all or none arrive, and a failure is thrown.
     *
     * @param headSha  head commit the line numbers refer to, or {@code null} for the current head;
     *                 only GitHub and Gitea use it
     * @param comments the comments to post; not empty
     */
    default List<InlineComment> postInlineComments(String owner, String repo, Long pullNumber, String headSha,
                                                   List<InlineComment> comments) {
        List<InlineComment> posted = new ArrayList<>();
        for (InlineComment comment : comments) {
            try {
                postInlineComment(owner, repo, pullNumber, comment);
                posted.add(comment);
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(RepositoryApiClient.class).warn(
                        "Could not comment on {}:{} of PR #{} in {}/{}: {}", comment.path(),
                        comment.endLine(), pullNumber, owner, repo, e.getMessage());
            }
        }
        return posted;
    }

    /**
     * Finds the unresolved threads on the pull request's lines whose first comment matches.
     *
     * @param firstComment tests the Markdown of the comment that opened a thread
     * @return the ids of the threads, for {@link #resolveInlineThread}
     */
    default List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                               Predicate<String> firstComment) {
        throw new UnsupportedOperationException("Threads cannot be resolved on this repository provider");
    }

    /**
     * Marks a thread as resolved. Gitea supports it from version 1.26 on.
     *
     * @param threadId an id returned by {@link #findOpenInlineThreads}
     */
    default void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        throw new UnsupportedOperationException("Threads cannot be resolved on this repository provider");
    }

    /**
     * Returns the reviews of a pull request in the order the provider reports them.
     * <p>
     * What counts as a review depends on the provider: GitHub and Gitea return their review
     * entries, GitLab maps each merge request discussion to a {@link Review}, Azure DevOps maps
     * each reviewer and their vote, and Bitbucket Cloud has no review equivalent and returns an
     * empty list. Fields without a provider equivalent may be {@code null}.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @return the reviews; never {@code null}, empty when there are none or the provider does
     *         not support the lookup
     */
    List<Review> getReviews(String owner, String repo, Long pullNumber);

    /**
     * Returns the comments belonging to one review, as scoped by the provider.
     * <p>
     * GitHub and Gitea return the comments of the review with {@code reviewId}. GitLab treats
     * {@code reviewId} as a note ID and returns every note in the discussion containing it.
     * Bitbucket Cloud and Azure DevOps have no review-scoped comments: both ignore
     * {@code reviewId} and return all comments on the pull request (Bitbucket pull request
     * comments, Azure DevOps thread comments).
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @param reviewId   review identifier from {@link #getReviews}; interpretation varies by
     *                   provider
     * @return the comments; never {@code null}, empty when none match or the lookup is
     *         unsupported
     */
    List<ReviewComment> getReviewComments(String owner, String repo,
                                          Long pullNumber, Long reviewId);

    /**
     * Returns the commits of a pull request in the order the provider reports them. Each provider
     * requests a single page, so very large pull requests may be truncated. Default implementation
     * returns an empty list.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @return the commits; never {@code null}, empty when the pull request has no
     *         commits or the provider does not support this lookup. Individual
     *         {@link PullRequestCommit#sha()} / {@link PullRequestCommit#message()}
     *         values may be {@code null}.
     */
    default List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        return List.of();
    }

    /**
     * Fetches an issue's number, title, description, state, web URL and author. GitHub, Gitea,
     * GitLab and Bitbucket Cloud implement this; Azure DevOps has no work item support and
     * inherits the empty default.
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @return the issue, or empty when the provider does not support this lookup
     */
    default Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        return Optional.empty();
    }

    /**
     * Searches the repository's issues for {@code query}. GitHub, Gitea and GitLab implement
     * this; Bitbucket Cloud and Azure DevOps do not support issue search and inherit the empty
     * default. How {@code query} is matched is provider-defined.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param query search query
     * @return matching issues; never {@code null}, empty when none match or the provider does
     *         not support the lookup
     */
    default List<IssueDetails> searchIssues(String owner, String repo, String query) {
        return List.of();
    }

    /**
     * Creates an issue in the repository with the given title and body.
     * <p>
     * GitHub, Gitea and GitLab implement this. The default implementation throws
     * {@link UnsupportedOperationException}; Bitbucket Cloud and Azure DevOps do not support
     * issue creation through this client.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param title issue title
     * @param body  issue body (Markdown)
     * @return the number of the created issue (GitLab: the issue IID), or {@code null} when the
     *         provider's response contains no usable ID
     * @throws UnsupportedOperationException when the provider does not support creating issues
     */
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
     *
     * @param owner       repository owner
     * @param repo        repository name
     * @param issueNumber issue number
     * @param assignee    username of the account to assign
     * @throws UnsupportedOperationException when the provider does not support issue assignment
     * @throws IllegalArgumentException when the account does not exist or is not assignable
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
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @return the details, or empty when the provider does not support this lookup
     */
    default Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        return Optional.empty();
    }

    /**
     * Fetches the current PR head SHA, or {@code null} if it cannot be determined.
     * Providers may override this to avoid fetching unrelated PR details.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @return the head commit SHA, or {@code null} when it cannot be determined
     */
    default String getPullRequestHeadSha(String owner, String repo, Long pullNumber) {
        return getPullRequestDetails(owner, repo, pullNumber).map(PullRequestDetails::headSha).orElse(null);
    }

    /**
     * Returns the reported commit SHA. Providers that abbreviate IDs resolve them in the named
     * repository, returning {@code null} if they cannot confirm the full ID.
     *
     * @param repositoryFullName repository full name (e.g. {@code owner/repo})
     * @param sha                reported commit SHA, possibly abbreviated
     * @return the full SHA, or {@code null} when the provider cannot resolve it
     */
    default String resolveCommitSha(String repositoryFullName, String sha) {
        return sha;
    }

    /**
     * Re-fetches whether a PR is open for workflow writes. The default relies on the
     * state mapped by {@link #getPullRequestDetails}; other providers override it. Missing state denies
     * writes, and API failures propagate to the workflow.
     *
     * @param owner      repository owner
     * @param repo       repository name
     * @param pullNumber pull/merge request number
     * @return {@code true} when the pull request is open; {@code false} when it is closed, its
     *         state is unknown, or the provider does not support the lookup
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
     *
     * @return {@code true} when the provider requires authoritative head resolution before
     *         cloning; {@code false} by default
     */
    default boolean requiresAuthoritativePullRequestHead() {
        return false;
    }

    /**
     * Resolves the repository and branch that own a pull request head.
     * Called only when {@link #requiresAuthoritativePullRequestHead()} is true.
     *
     * @param owner          repository owner
     * @param repo           repository name
     * @param pullNumber     pull/merge request number
     * @param expectedBranch branch the caller expects the pull request to come from
     * @return the resolved head repository and branch
     * @throws IllegalStateException when the provider cannot resolve the head or its source
     *                               branch does not match {@code expectedBranch}
     * @throws UnsupportedOperationException when the provider does not support authoritative
     *                                       head resolution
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
     *
     * @param pullNumber pull/merge request number
     * @return the head ref name
     */
    default String getPullRequestHeadRef(Long pullNumber) {
        return "refs/pull/" + pullNumber + "/head";
    }

    // ---- Repository operations ----

    /**
     * Returns the repository's default branch name. Falls back to {@code main} when the provider
     * does not report one.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @return the default branch name, or {@code main} when none is reported
     */
    String getDefaultBranch(String owner, String repo);

    /**
     * Returns the recursive tree of {@code repo} at {@code ref}: files, directories
     * and other entries such as submodules (see {@link RepositoryTreeEntry.Type}).
     * Providers with paginated listings may return only the first page, so large
     * repositories can be truncated.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param ref   branch name, tag or commit SHA
     * @return the tree entries; never {@code null}, empty when the provider returns
     *         no tree
     */
    List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref);

    /**
     * Returns the text content of a file at a given revision, using the provider's raw-content
     * lookup so the content is not base64-encoded.
     * <p>
     * Returns an empty string when the response has no body. On GitHub, Gitea, GitLab and
     * Bitbucket Cloud, lookup failures propagate as the REST client's exceptions; Azure DevOps
     * logs the failure and returns an empty string.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param path  repository-relative file path; must not be blank
     * @param ref   branch name, tag or commit SHA
     * @return the file content; never {@code null}, empty when the file has no content or the
     *         lookup fails on Azure DevOps
     */
    String getFileContent(String owner, String repo, String path, String ref);


    /**
     * Creates a pull request (GitLab: merge request) from {@code head} into {@code base}.
     * <p>
     * {@code head} and {@code base} are branch names. Returns the provider-assigned pull request
     * number (GitLab: merge request IID; Bitbucket Cloud and Azure DevOps: pull request ID), or
     * {@code null} when the provider's response contains no usable ID. On Azure DevOps a failed
     * request also returns {@code null}; on the other providers failures propagate.
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param title pull request title
     * @param body  pull request description (Markdown)
     * @param head  source branch name, without {@code refs/heads/}
     * @param base  target branch name, without {@code refs/heads/}
     * @return the pull request number/ID, or {@code null} when none was returned
     */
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
     *
     * @param request dispatch request naming the workflow, ref and inputs
     * @return the provider-assigned run id
     * @throws UnsupportedOperationException when the provider does not support workflow dispatch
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
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param runId provider-assigned run id returned by {@link #dispatchWorkflow}
     * @return the current run status; never {@code null}
     * @throws UnsupportedOperationException when the provider does not support workflow lookup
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
     *
     * @param owner repository owner
     * @param repo  repository name
     * @param runId provider-assigned run id returned by {@link #dispatchWorkflow}
     * @return the outputs by name; never {@code null}, empty when the provider exposes none or
     *         does not support the lookup
     */
    default Map<String, String> getWorkflowRunOutputs(String owner, String repo, String runId) {
        return Map.of();
    }
}
