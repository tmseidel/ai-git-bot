package org.remus.giteabot.repository.azuredevops;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.validation.GitDiffService;
import org.remus.giteabot.repository.OwnerRequiredException;
import org.remus.giteabot.repository.PullRequestHeads;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.azuredevops.model.AzureDevopsReview;
import org.remus.giteabot.repository.azuredevops.model.AzureDevopsReviewComment;
import org.remus.giteabot.repository.azuredevops.model.Comment;
import org.remus.giteabot.repository.azuredevops.model.CommentPosition;
import org.remus.giteabot.repository.azuredevops.model.CommentThreadContext;
import org.remus.giteabot.repository.azuredevops.model.ConnectionData;
import org.remus.giteabot.repository.azuredevops.model.GitCommitRef;
import org.remus.giteabot.repository.azuredevops.model.GitPullRequest;
import org.remus.giteabot.repository.azuredevops.model.GitPullRequestCommentThread;
import org.remus.giteabot.repository.azuredevops.model.GitPullRequestIteration;
import org.remus.giteabot.repository.azuredevops.model.IdentityRef;
import org.remus.giteabot.repository.azuredevops.model.ListResponse;
import org.remus.giteabot.repository.azuredevops.model.ThreadCommentId;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.InlineComment;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Azure DevOps implementation of {@link RepositoryApiClient}.
 * <p>
 * Addressing follows the project convention {@code owner = organization} and
 * {@code repo = "Project/Repository"}; see {@link AzureDevopsAddress}.
 * <p>
 * Work Items and Azure Pipelines are intentionally not implemented — those methods keep
 * their interface defaults.
 */
@Slf4j
public class AzureDevopsApiClient implements RepositoryApiClient {

    /**
     * REST API version for every documented endpoint. 6.0 is the highest version Azure
     * DevOps Server 2020 accepts; Services and newer servers accept it too.
     */
    static final String API_VERSION = "6.0";

    /** {@code connectionData} exists only as a preview API and rejects a release version. */
    static final String API_VERSION_CONNECTION_DATA = "6.0-preview.1";

    private static final int VOTE_APPROVE = 10;
    /** "Waiting for author": the closest match to "request changes"; -10 would hard-reject. */
    private static final int VOTE_WAITING_FOR_AUTHOR = -5;

    /** A full Git object id. Anything else in a {@code ref} position is a branch name. */
    private static final Pattern COMMIT_SHA = Pattern.compile("[0-9a-fA-F]{40}");

    private final RestClient restClient;
    private final String baseUrl;
    private final GitDiffService gitDiffService;

    /**
     * The platform this client belongs to, whose remotes and credentials {@link GitDiffService}
     * fetches the diffed commits through. Bound by {@link AzureDevopsProviderMetadata} before it
     * hands the platform out: the platform is built around this client, so it cannot be passed in
     * here.
     */
    private AzureDevopsPlatform platform;

    public AzureDevopsApiClient(RestClient restClient, String baseUrl, GitDiffService gitDiffService) {
        this.restClient = restClient;
        this.baseUrl = baseUrl;
        this.gitDiffService = gitDiffService;
    }

    /** Binds this client to the platform it belongs to, see {@link #platform}. */
    void bindPlatform(AzureDevopsPlatform platform) {
        this.platform = platform;
    }

    // ---- Request scoping ----

    /**
     * A URI path prefix plus the template variables it consumes, in order.
     * <p>
     * Needed because whether the organization appears in the path at all depends on how
     * the instance is addressed — see {@link AzureDevopsAddress#isOrganizationScopedBy}.
     */
    private record Scope(String path, Object[] vars) { }

    /** The path prefix addressing one repository via the Git REST API. */
    private Scope repositoryScope(AzureDevopsAddress addr) {
        // org, project and name stay separate template variables: a combined
        // "Project/Repository" value is encoded to %2F and 404s.
        if (addr.isOrganizationScopedBy(baseUrl)) {
            return new Scope("/{project}/_apis/git/repositories/{name}",
                    new Object[]{addr.project(), addr.name()});
        }
        return new Scope("/{org}/{project}/_apis/git/repositories/{name}",
                new Object[]{addr.organization(), addr.project(), addr.name()});
    }

    /** The path prefix addressing the organization itself, for organization-level APIs. */
    private Scope organizationScope(String organization) {
        if (AzureDevopsAddress.isOrganizationScopedBy(baseUrl, organization)) {
            return new Scope("/_apis", new Object[0]);
        }
        return new Scope("/{org}/_apis", new Object[]{organization});
    }

    /** Appends trailing URI template values to a scope's leading ones. */
    private static Object[] vars(Scope scope, Object... trailing) {
        Object[] all = new Object[scope.vars().length + trailing.length];
        System.arraycopy(scope.vars(), 0, all, 0, scope.vars().length);
        System.arraycopy(trailing, 0, all, scope.vars().length, trailing.length);
        return all;
    }

    // ---- Pull request operations ----

    /**
     * Diffs the pull request with {@code git} via {@link GitDiffService}: Azure DevOps
     * exposes no endpoint returning patch text. The commits are fetched through the
     * {@linkplain #bindPlatform bound platform}'s remote and credentials.
     * <p>
     * The old side is the latest iteration's merge base ({@code commonRefCommit}), not
     * {@code lastMergeTargetCommit}: that is the target branch <em>tip</em>, and diffing
     * against it mixes the inverse of unrelated target-branch commits into the patch.
     * The tip ({@code targetRefCommit}) is only a fallback when that iteration carries no
     * merge base.
     *
     * @throws IllegalStateException when the client is not bound to a platform
     */
    @Override
    public String getPullRequestDiff(String owner, String repo, Long pullNumber) {
        if (platform == null) {
            throw new IllegalStateException("AzureDevopsApiClient is not bound to a platform");
        }
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        DiffRange diffRange;
        try {
            diffRange = diffRange(addr, pullNumber);
        } catch (Exception e) {
            log.error("Failed to resolve diff commits for PR #{} in {}: {}",
                    pullNumber, repo, e.getMessage(), e);
            return null;
        }
        if (diffRange == null) {
            return null;
        }

        return gitDiffService.diffCommits(platform, owner, repo, diffRange.baseSha(), diffRange.headSha());
    }

    /**
     * The diff range of the pull request's latest iteration (highest {@code id}): its
     * {@code commonRefCommit}, or {@code targetRefCommit} without one, against its
     * {@code sourceRefCommit}. {@code null} when the pull request has no iterations.
     * @see <a href="https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-request-iterations/list?view=azure-devops-rest-7.2&tabs=HTTP">Rest API</a>
     */
    private DiffRange diffRange(AzureDevopsAddress addr, Long pullNumber) {

        Scope scope = repositoryScope(addr);
        ListResponse<GitPullRequestIteration> result = restClient.get()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}/iterations")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber)))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        GitCommitRef mergeBase;
        GitCommitRef headSha;
        if (result != null && !result.getValue().isEmpty()) {
            GitPullRequestIteration latest = result.getValue().stream()
                                                   .max(Comparator.comparingLong(GitPullRequestIteration::getId))
                                                   .orElseThrow();
            headSha = latest.getSourceRefCommit();
            mergeBase = latest.getCommonRefCommit();
            if (mergeBase == null) {
                mergeBase = latest.getTargetRefCommit();
            }
            return new DiffRange(mergeBase.getCommitId(), headSha.getCommitId());
        }
        return null;
    }

    private static String stripLeadingSlash(String path) {
        if (path == null) {
            return null;
        }
        return path.startsWith("/") ? path.substring(1) : path;
    }

    /**
     * The repository-root-absolute form Azure DevOps addresses items by, for the items,
     * threads and pushes APIs alike. Callers supply either form: diff parsing and
     * {@link #getRepositoryTree} yield {@code "src/Foo.java"}, an Azure DevOps payload
     * {@code "/src/Foo.java"}.
     * <p>
     * A missing path is rejected rather than turned into the literal {@code "/null"},
     * which the server would answer with an opaque 404. Thrown, not logged, so it
     * surfaces where {@link AzureDevopsAddress#parse} does: both mean the caller passed
     * something it should never have passed.
     */
    private static String itemPath(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Azure DevOps item path must not be blank");
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    /**
     * Picks the {@code versionDescriptor.versionType} matching the shape of {@code ref}.
     * <p>
     * Azure DevOps defaults this to {@code branch}, so passing a commit id without it
     * makes the server look the sha up as a branch name and return nothing. Callers hand
     * over either form: {@code CodeReviewService#resolveHeadRef} yields a branch name,
     * while {@code UnitTestService} prefers the PR head sha. Only a full 40-character
     * object id is treated as a commit — a shorter hex string is far more likely to be a
     * branch than an abbreviated sha.
     */
    private static String versionType(String ref) {
        return isCommitSha(ref) ? "commit" : "branch";
    }

    private static boolean isCommitSha(String value) {
        return value != null && COMMIT_SHA.matcher(value).matches();
    }

    /**
     * Azure DevOps has no review object that comments belong to; every comment is a thread.
     * Bot replies and status messages are therefore posted already closed, so they stay
     * visible without counting as unresolved discussions.
     */
    @Override
    public CommentId postPullRequestComment(String owner, String repo, Long pullNumber,
                                       String body) {
        GitPullRequestCommentThread thread = postThread(owner, repo, pullNumber, body, GitPullRequestCommentThread.CommentThreadStatus.CLOSED);

        if (thread != null && thread.getComments() != null && !thread.getComments().isEmpty()) {
            return ThreadCommentId.of(thread.getId(), thread.getComments().getFirst().getId());
        }

        return null;
    }

    @Override
    public void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        // see: https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-request-thread-comments/update?view=azure-devops-rest-6.0

        ThreadCommentId threadCommentId = (ThreadCommentId) commentId;

        Comment comment = new Comment();
        comment.setContent(body);
        comment.setCommentType(Comment.CommentType.TEXT);

        // Not wrapped in run(): like the other providers, failures reach the caller, which
        // decides whether a lost update matters (ReviewProgress treats it as optional).
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        restClient.patch()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}/threads/{threadId}/comments/{commentId}")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber, threadCommentId.getThreadId(), threadCommentId.getCommentId())))
                .body(comment)
                .retrieve()
                .toBodilessEntity();
    }

    /** A review summary is left active, like the inline findings it accompanies. */
    @Override
    public void postReviewComment(String owner, String repo, Long pullNumber, String body) {
        postThread(owner, repo, pullNumber, body, GitPullRequestCommentThread.CommentThreadStatus.ACTIVE);
    }

    private GitPullRequestCommentThread postThread(String owner, String repo, Long pullNumber, String body,
                                                   GitPullRequestCommentThread.CommentThreadStatus status) {
        // see: https://learn.microsoft.com/en-us/rest/api/azure/devops/git/pull-request-threads/create?view=azure-devops-rest-6.0&tabs=HTTP

        Comment comment = new Comment();
        comment.setParentCommentId(0L);
        comment.setContent(body);
        comment.setCommentType(Comment.CommentType.TEXT);

        GitPullRequestCommentThread thread = new GitPullRequestCommentThread();
        thread.setComments(List.of(comment));
        thread.setStatus(status);

        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> restClient.post()
                        .uri(builder -> builder
                                .path(scope.path() + "/pullRequests/{prId}/threads")
                                .queryParam("api-version", API_VERSION)
                                .build(vars(scope, pullNumber)))
                        .body(thread)
                        .retrieve()
                        .body(GitPullRequestCommentThread.class),
                null, "post comment on PR #{} in {}", pullNumber, repo);
    }

    @Override
    public CommentId postIssueComment(String owner, String repo, Long issueNumber, String body) {
        throw new UnsupportedOperationException("Azure DevOps work items are not supported");
    }

    @Override
    public void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                        String filePath, int line, String body) {
        GitPullRequestCommentThread thread = inlineThread(filePath, new CommentPosition(line, 1),
                new CommentPosition(line, 1), body);
        run(() -> postThread(owner, repo, pullNumber, thread),
                "post inline comment on PR #{} in {} at {}:{}", pullNumber, repo, filePath, line);
    }

    @Override
    public boolean supportsInlineSuggestions() {
        return true;
    }

    @Override
    public void postInlineComment(String owner, String repo, Long pullNumber, InlineComment comment) {
        // A thread without positions is about the whole file.
        CommentPosition start = comment.wholeFile() ? null : new CommentPosition(comment.startLine(), 1);
        CommentPosition end = comment.wholeFile() ? null
                : new CommentPosition(comment.endLine(), comment.endLineLength() + 1);
        postThread(owner, repo, pullNumber,
                inlineThread(comment.path(), start, end, comment.body("suggestion")));
    }

    @Override
    public List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                              Predicate<String> firstComment) {
        Scope scope = repositoryScope(AzureDevopsAddress.parse(owner, repo));
        ListResponse<GitPullRequestCommentThread> threads = restClient.get()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}/threads")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber)))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (threads == null || threads.getValue() == null) {
            return List.of();
        }
        return threads.getValue().stream()
                .filter(thread -> isOpenInline(thread) && firstComment.test(thread.getComments().getFirst().getContent()))
                .map(thread -> String.valueOf(thread.getId()))
                .toList();
    }

    private static boolean isOpenInline(GitPullRequestCommentThread thread) {
        boolean open = thread.getStatus() == GitPullRequestCommentThread.CommentThreadStatus.ACTIVE
                || thread.getStatus() == GitPullRequestCommentThread.CommentThreadStatus.PENDING;
        return open && thread.getThreadContext() != null && thread.getComments() != null
                && !thread.getComments().isEmpty() && thread.getComments().getFirst().getContent() != null;
    }

    @Override
    public void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        Scope scope = repositoryScope(AzureDevopsAddress.parse(owner, repo));
        GitPullRequestCommentThread thread = new GitPullRequestCommentThread();
        thread.setStatus(GitPullRequestCommentThread.CommentThreadStatus.FIXED);
        restClient.patch()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}/threads/{threadId}")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber, threadId)))
                .body(thread)
                .retrieve()
                .toBodilessEntity();
    }

    private static GitPullRequestCommentThread inlineThread(String filePath, CommentPosition start,
                                                            CommentPosition end, String body) {
        Comment comment = new Comment();
        comment.setParentCommentId(0L);
        comment.setContent(body);
        comment.setCommentType(Comment.CommentType.TEXT);

        CommentThreadContext context = new CommentThreadContext();
        context.setFilePath(itemPath(filePath));
        context.setRightFileStart(start);
        context.setRightFileEnd(end);

        GitPullRequestCommentThread thread = new GitPullRequestCommentThread();
        thread.setComments(List.of(comment));
        thread.setStatus(GitPullRequestCommentThread.CommentThreadStatus.ACTIVE);
        thread.setThreadContext(context);
        return thread;
    }

    private void postThread(String owner, String repo, Long pullNumber, GitPullRequestCommentThread thread) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        restClient.post()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}/threads")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber)))
                .body(thread)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void postReviewAction(String owner, String repo, Long pullNumber,
                                 PostReviewAction action) {
        if (action == PostReviewAction.NONE) {
            return;
        }
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        int vote = action == PostReviewAction.APPROVE ? VOTE_APPROVE : VOTE_WAITING_FOR_AUTHOR;
        Scope scope = repositoryScope(addr);
        // The review is already posted: an unresolvable identity only skips the vote, like a
        // failed request, instead of failing the workflow.
        run(() -> {
            String reviewerId = platform.getUser(owner).id();
            restClient.put()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullRequests/{prId}/reviewers/{reviewerId}")
                            .queryParam("api-version", API_VERSION)
                            .build(vars(scope, pullNumber, reviewerId)))
                    .body(Map.of("vote", vote))
                    .retrieve()
                    .toBodilessEntity();
        }, "cast vote on PR #{} in {}", pullNumber, repo);
    }

    @Override
    public List<Review> getReviews(String owner, String repo, Long pullNumber) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullRequests/{prId}")
                            .queryParam("api-version", API_VERSION)
                            .build(vars(scope, pullNumber)))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (result == null || !(result.get("reviewers") instanceof List<?> reviewers)) {
                return null;
            }
            List<Review> mapped = new ArrayList<>();
            for (Object entry : reviewers) {
                if (entry instanceof Map<?, ?> reviewer) {
                    mapped.add(toAzureDevopsReview(reviewer));
                }
            }
            return mapped;
        }, List.of(), "fetch reviews for PR #{} in {}", pullNumber, repo);
    }

    private AzureDevopsReview toAzureDevopsReview(Map<?, ?> reviewer) {
        AzureDevopsReview review = new AzureDevopsReview();
        Object vote = reviewer.get("vote");
        if (vote instanceof Number n) {
            review.setVote(n.intValue());
        }
        return review;
    }

    /**
     * Returns every comment on the pull request, flattened out of its threads.
     * <p>
     * {@code reviewId} is ignored: Azure DevOps has no review object to scope comments to
     * — {@link AzureDevopsReview} is mapped from a reviewer's vote, which owns no
     * comments — so there is nothing narrower than the pull request to return.
     */
    @Override
    public List<ReviewComment> getReviewComments(String owner, String repo,
                                                 Long pullNumber, Long reviewId) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            ListResponse<GitPullRequestCommentThread> threads = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullRequests/{prId}/threads")
                            .queryParam("api-version", API_VERSION)
                            .build(vars(scope, pullNumber)))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (threads == null || threads.getValue() == null) {
                return null;
            }
            List<ReviewComment> mapped = new ArrayList<>();
            for (GitPullRequestCommentThread thread : threads.getValue()) {
                mapped.addAll(toAzureDevopsReviewComments(thread));
            }
            return mapped;
        }, List.of(), "fetch review comments for PR #{} in {}", pullNumber, repo);
    }

    private List<ReviewComment> toAzureDevopsReviewComments(GitPullRequestCommentThread thread) {
        List<ReviewComment> mapped = new ArrayList<>();
        String path = null;
        Integer line = null;
        if (thread.getThreadContext() != null) {
            path = stripLeadingSlash(thread.getThreadContext().getFilePath());
            if (thread.getThreadContext().getRightFileStart() != null) {
                line = thread.getThreadContext().getRightFileStart().getLine();
            }
        }

        if (thread.getComments() != null) {
            for (Comment comment : thread.getComments()) {
                mapped.add(toAzureDevopsReviewComment(thread.getId(), comment, path, line));
            }
        }
        return mapped;
    }

    private AzureDevopsReviewComment toAzureDevopsReviewComment(Long threadId, Comment comment,
                                                                 String path, Integer line) {
        AzureDevopsReviewComment reviewComment = new AzureDevopsReviewComment();
        reviewComment.setId(ThreadCommentId.of(threadId, comment.getId()));

        reviewComment.setBody(comment.getContent());
        reviewComment.setPath(path);
        reviewComment.setLine(line);
        // The identity GUID identifies the author: unlike displayName, nobody can change it to
        // pass for the bot.
        IdentityRef author = comment.getAuthor();
        reviewComment.setUserId(author != null ? author.getId() : null);
        return reviewComment;
    }

    /**
     * Resolves the file anchor of one pull-request comment thread.
     * <p>
     * Needed because the {@code ms.vss-code.git-pullrequest-comment-event} Service Hook
     * payload carries only the comment itself — {@code id}, {@code author},
     * {@code content}, {@code commentType} and {@code _links} — and never the enclosing
     * thread's {@code threadContext}. Without this lookup an inline (per-file) comment is
     * indistinguishable from a top-level one, and
     * {@code AzureDevopsWebhookTranslator} would classify every inline
     * {@code @bot} mention as a top-level pull request comment.
     *
     * @return the thread's anchor, or {@code null} when the thread has no file context
     *         (a top-level conversation comment) or could not be fetched
     */
    public InlineThreadContext getInlineThreadContext(String owner, String repo,
                                                      Long pullNumber, long threadId) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        try {
            Map<String, Object> thread = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullRequests/{prId}/threads/{threadId}")
                            .queryParam("api-version", API_VERSION)
                            .build(vars(scope, pullNumber, threadId)))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (thread == null || !(thread.get("threadContext") instanceof Map<?, ?> ctx)) {
                return null;
            }
            if (!(ctx.get("filePath") instanceof String filePath) || filePath.isBlank()) {
                return null;
            }
            // Repository-root-relative, like every other path the application passes
            // around: the anchor ends up in a prompt ("Regarding `src/Foo.java`") and is
            // compared against diff and tree paths, which carry no leading slash.
            // postInlineReviewComment and getFileContent make it absolute again.
            String path = stripLeadingSlash(filePath);
            Integer line = null;
            if (ctx.get("rightFileStart") instanceof Map<?, ?> start
                    && start.get("line") instanceof Number n) {
                line = n.intValue();
            }
            return new InlineThreadContext(path, line);
        } catch (Exception e) {
            log.warn("Failed to fetch thread {} of PR #{} in {}: {}",
                    threadId, pullNumber, repo, e.getMessage());
            return null;
        }
    }

    /** The file anchor of an inline comment thread. */
    public record InlineThreadContext(String path, Integer line) { }

    @Override
    public void addReaction(String owner, String repo, CommentId commentId, String reaction) {
        // Azure DevOps has only comment likes and PR statuses; neither maps to reactions.
        log.debug("Reactions not supported on Azure DevOps, ignoring reaction '{}' on comment #{}", reaction, commentId);
    }

    @Override
    public List<PullRequestCommit> getPullRequestCommits(String owner, String repo,
                                                          Long pullNumber) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullRequests/{prId}/commits")
                            .queryParam("api-version", API_VERSION)
                            .build(vars(scope, pullNumber)))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return result != null && result.get("value") instanceof List<?> value
                    ? normalizeCommitEntries(value) : null;
        }, List.of(), "fetch commits for PR #{} in {}", pullNumber, repo);
    }

    /**
     * Translates Azure DevOps commit entries into {@link PullRequestCommit}s: Azure DevOps
     * carries the SHA as {@code commitId} and the message as {@code comment}.
     */
    private static List<PullRequestCommit> normalizeCommitEntries(List<?> commits) {
        List<PullRequestCommit> normalized = new ArrayList<>();
        for (Object entry : commits) {
            if (!(entry instanceof Map<?, ?> commit)) {
                continue;
            }
            normalized.add(new PullRequestCommit(stringOrNull(commit.get("commitId")),
                    stringOrNull(commit.get("comment"))));
        }
        return normalized;
    }

    @Override
    public Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo,
                                                               Long pullNumber) {
        return Optional.ofNullable(fetchPullRequest(owner, repo, pullNumber))
                .map(GitPullRequest::toPullRequestDetails);
    }

    private GitPullRequest fetchPullRequest(String owner, String repo, Long pullNumber) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> restClient.get()
                .uri(builder -> builder
                        .path(scope.path() + "/pullRequests/{prId}")
                        .queryParam("api-version", API_VERSION)
                        .build(vars(scope, pullNumber)))
                .retrieve()
                .body(GitPullRequest.class),
                null, "fetch PR #{} details in {}", pullNumber, repo);
    }

    @Override
    public boolean requiresAuthoritativePullRequestHead() {
        return true;
    }

    /**
     * Resolves the repository that owns the pull request's source branch. Azure DevOps reports a
     * {@code forkSource} only for a pull request from a fork; without one, or when it names the
     * target repository itself, the source is {@code owner/repo} and the caller's coordinates are
     * returned unchanged. A fork lives in the same organization (Azure DevOps has no
     * cross-organization forks) and is reported as {@code Project/Repository} of its
     * {@code forkSource}. Incomplete coordinates fail instead of reporting the target: a fork
     * mistaken for the target would let a {@code PUSH_BACK} workspace commit to a target branch
     * that merely shares the contributor's branch name.
     */
    @Override
    public PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                              String expectedBranch) {
        GitPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        if (pr == null) {
            throw new IllegalStateException("Azure DevOps did not return pull request #" + pullNumber);
        }
        String branch = PullRequestHeads.requiredString(pr.sourceRefName(),
                "Azure DevOps pull request source branch is missing");
        String expected = PullRequestHeads.normalizeBranch(expectedBranch);
        String actual = PullRequestHeads.normalizeBranch(branch);
        if (expected == null || !Objects.equals(actual, expected)) {
            throw new IllegalStateException("Azure DevOps pull request source branch '" + actual
                    + "' does not match expected branch '" + expected + "'");
        }
        String sha = PullRequestHeads.nonBlank(pr.lastMergeSourceCommitId());
        if (pr.forkSource() == null) {
            return new PullRequestHead(owner, repo, actual, sha);
        }
        GitPullRequest.GitRepository fork = pr.forkSource().repository();
        String forkId = fork == null ? null : PullRequestHeads.nonBlank(fork.id());
        String targetId = PullRequestHeads.nonBlank(pr.repositoryId());
        if (forkId != null && forkId.equalsIgnoreCase(targetId)) {
            return new PullRequestHead(owner, repo, actual, sha);
        }
        String name = fork == null ? null : PullRequestHeads.nonBlank(fork.name());
        String project = fork == null ? null : PullRequestHeads.nonBlank(fork.projectName());
        if (name == null || project == null) {
            throw new IllegalStateException("Azure DevOps pull request #" + pullNumber
                    + " comes from a fork whose project or repository name is missing");
        }
        return new PullRequestHead(owner, project + "/" + name, actual, sha);
    }

    private static String stringOrNull(Object value) {
        return value instanceof String string ? string : null;
    }

    // ---- Repository operations ----

    @Override
    public String getDefaultBranch(String owner, String repo) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path())
                            .queryParam("api-version", API_VERSION)
                            .build(scope.vars()))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (result == null || !(result.get("defaultBranch") instanceof String branch)) {
                return null;
            }
            return branch.startsWith("refs/heads/")
                    ? branch.substring("refs/heads/".length())
                    : branch;
        }, "main", "fetch default branch for {}", repo);
    }

    @Override
    public List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/items")
                            .queryParam("recursionLevel", "full")
                            .queryParam("scopePath", "/")
                            .queryParam("versionDescriptor.versionType", versionType(ref))
                            .queryParam("versionDescriptor.version", ref)
                            .queryParam("api-version", API_VERSION)
                            .build(scope.vars()))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return result != null && result.get("value") instanceof List<?> value
                    ? normalizeTreeEntries(value) : null;
        }, List.of(), "fetch repository tree for {} at ref={}", repo, ref);
    }

    /**
     * Translates Azure DevOps item entries into {@link RepositoryTreeEntry}s. Azure DevOps
     * reports an absolute {@code path} (stripped of its leading slash here, like the other
     * providers) and marks directories with {@code isFolder} / {@code gitObjectType}.
     */
    private static List<RepositoryTreeEntry> normalizeTreeEntries(List<?> items) {
        List<RepositoryTreeEntry> normalized = new ArrayList<>();
        for (Object entry : items) {
            if (!(entry instanceof Map<?, ?> item)
                    || !(item.get("path") instanceof String rawPath)) {
                continue;
            }
            String path = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
            if (path.isEmpty()) {
                // The scopePath root ("/") is returned as an entry of its own.
                continue;
            }
            boolean folder = Boolean.TRUE.equals(item.get("isFolder"))
                    || "tree".equals(item.get("gitObjectType"));
            normalized.add(new RepositoryTreeEntry(path, folder
                    ? RepositoryTreeEntry.Type.DIRECTORY
                    : RepositoryTreeEntry.Type.FILE));
        }
        return normalized;
    }

    @Override
    public String getFileContent(String owner, String repo, String path, String ref) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        String itemPath = itemPath(path);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.get()
                    .uri(builder -> builder
                            .path(scope.path() + "/items")
                            .queryParam("path", itemPath)
                            .queryParam("includeContent", "true")
                            .queryParam("versionDescriptor.versionType", versionType(ref))
                            .queryParam("versionDescriptor.version", ref)
                            .queryParam("api-version", API_VERSION)
                            .build(scope.vars()))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return result != null && result.get("content") instanceof String content
                    ? content : null;
        }, "", "fetch file content for {}/{} at ref={}", repo, path, ref);
    }

    @Override
    public Long createPullRequest(String owner, String repo, String title, String body,
                                  String head, String base) {
        AzureDevopsAddress addr = AzureDevopsAddress.parse(owner, repo);
        Scope scope = repositoryScope(addr);
        return call(() -> {
            Map<String, Object> result = restClient.post()
                    .uri(builder -> builder
                            .path(scope.path() + "/pullrequests")
                            .queryParam("api-version", API_VERSION)
                            .build(scope.vars()))
                    .body(Map.of(
                            "sourceRefName", "refs/heads/" + head,
                            "targetRefName", "refs/heads/" + base,
                            "title", title,
                            "description", body != null ? body : ""))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return result != null && result.get("pullRequestId") instanceof Number n
                    ? n.longValue() : null;
        }, null, "create pull request '{}' in {}", title, repo);
    }

    // ---- Internal helpers ----

    /**
     * Runs a REST request, returning {@code fallback} when it fails or yields
     * {@code null}. Failures are logged as {@code "Failed to <action>: <message>"}
     * with the stack trace; {@code action} is an SLF4J pattern over {@code args}.
     */
    private <T> T call(Supplier<T> request, T fallback, String action, Object... args) {
        try {
            T result = request.get();
            return result != null ? result : fallback;
        } catch (Exception e) {
            log.error("Failed to {}: {}", action, e.getMessage(), e);
            return fallback;
        }
    }

    /** {@link #call} for requests without a result. */
    private void run(Runnable request, String action, Object... args) {
        call(() -> {
            request.run();
            return Boolean.TRUE;
        }, Boolean.FALSE, action, args);
    }

    /**
     * Resolves the identity from {@code connectionData} inside the organization {@code owner}
     * (the collection on Azure DevOps Server). The identity, its {@code id} and e-mail included, is
     * the same in every organization; the organization only decides where it is asked. The
     * username is the {@code Account} property, which on Azure DevOps Server lacks
     * the domain of the {@code uniqueName}, so it is only informational. It is a UPN or an account
     * name rather than a mailbox, so the e-mail address is read separately. A token without
     * permission for that yields no e-mail, see {@link RepositoryUser#FALLBACK_EMAIL}.
     * <p>
     * {@code connectionData} only answers inside a scope the token may access. Asking inside the
     * event's organization, rather than at account level, is what lets an integration on bare
     * {@code https://dev.azure.com} work with a token scoped to the organizations it serves
     * instead of to all accessible organizations.
     * <p>
     * Without an {@code owner}, as at startup or when an integration is saved, the organization or
     * collection the integration URL names is asked; bare {@code https://dev.azure.com} names none.
     *
     * @throws OwnerRequiredException when neither {@code owner} nor the integration URL names an
     *                                organization
     * @throws IllegalStateException  when the token has no identity there
     */
    @Override
    public RepositoryUser getAuthenticatedUser(String owner) {
        if (owner == null || owner.isBlank()) {
            owner = AzureDevopsAddress.organizationOf(baseUrl);
        }
        if (owner == null) {
            throw new OwnerRequiredException("Azure DevOps is asked for the token's identity inside an organization, "
                    + "but neither the event nor the integration URL names one");
        }
        Scope scope = organizationScope(owner);
        ConnectionData data = restClient.get()
                .uri(builder -> builder
                        .path(scope.path() + "/connectionData")
                        .queryParam("api-version", API_VERSION_CONNECTION_DATA)
                        .build(scope.vars()))
                .retrieve()
                .body(ConnectionData.class);
        ConnectionData.Identity identity = data == null ? null : data.getAuthenticatedUser();
        if (identity != null && identity.getId() != null && !identity.getId().isBlank()
                && identity.getDisplayName() != null) {
            // No profile page: Azure DevOps identities have none, so links keep the integration URL.
            return new RepositoryUser(identity.getId(), identity.getDisplayName(), identity.getProviderDisplayName(),
                    fetchIdentityEmail(owner, identity.getId()), null);
        }
        throw new IllegalStateException("Azure DevOps returned no authenticated identity in organization '"
                + owner + "'");
    }

    /** Reads the e-mail address from the identity service of the organization. */
    private String fetchIdentityEmail(String organization, String identityId) {
        try {
            String identityHost = identityServiceUrl(baseUrl);
            RestClient.RequestHeadersSpec<?> request;
            if (identityHost != null) {
                // Services: the identity service lives on its own host and is addressed like the
                // integration URL, so the organization is added exactly where that URL lacks it.
                String organizationSegment = AzureDevopsAddress.isOrganizationScopedBy(baseUrl, organization)
                        ? "" : "/" + UriUtils.encodePathSegment(organization, StandardCharsets.UTF_8);
                request = restClient.get().uri(URI.create(identityHost + organizationSegment
                        + "/_apis/identities?identityIds=" + UriUtils.encodeQueryParam(identityId, StandardCharsets.UTF_8)
                        + "&queryMembership=None&api-version=" + API_VERSION));
            } else {
                Scope scope = organizationScope(organization);
                request = restClient.get().uri(builder -> builder
                        .path(scope.path() + "/identities")
                        .queryParam("identityIds", identityId)
                        .queryParam("queryMembership", "None")
                        .queryParam("api-version", API_VERSION)
                        .build(scope.vars()));
            }
            ConnectionData.Identities identities = request.retrieve().body(ConnectionData.Identities.class);
            if (identities == null || identities.getValue() == null || identities.getValue().isEmpty()) {
                return null;
            }
            return identities.getValue().getFirst().getMail();
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            log.warn("The Azure DevOps token may not read the account e-mail, so commits will not link to the "
                    + "profile: give it the Identity (Read) scope");
            return null;
        } catch (RestClientException e) {
            // The e-mail is optional: a failure here must not fail the identity lookup.
            log.warn("Could not read the Azure DevOps account e-mail, so commits will not link to the profile: {}",
                    e.getMessage());
            return null;
        }
    }

    /**
     * Returns the identity service of an Azure DevOps Services URL, which lives on its own host,
     * or {@code null} for Azure DevOps Server, which serves it from the integration URL.
     */
    private static String identityServiceUrl(String url) {
        URI uri = URI.create(url);
        String host = uri.getHost();
        if ("dev.azure.com".equalsIgnoreCase(host)) {
            return "https://vssps.dev.azure.com" + uri.getPath().replaceAll("/+$", "");
        }
        if (host != null && host.toLowerCase(Locale.ROOT).endsWith(".visualstudio.com")) {
            return "https://" + host.substring(0, host.length() - ".visualstudio.com".length())
                    + ".vssps.visualstudio.com";
        }
        return null;
    }

    record DiffRange(String baseSha, String headSha) {

    }
}
