package org.remus.giteabot.repository.github;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.repository.PullRequestHeads;
import org.remus.giteabot.repository.DeliveryFailures;
import org.remus.giteabot.repository.InlineComments;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.github.model.GitHubCommit;
import org.remus.giteabot.repository.github.model.GitHubEmail;
import org.remus.giteabot.repository.github.model.GitHubGraphQlResponse;
import org.remus.giteabot.repository.github.model.GitHubIssue;
import org.remus.giteabot.repository.github.model.GitHubIssueComment;
import org.remus.giteabot.repository.github.model.GitHubPrivateUser;
import org.remus.giteabot.repository.github.model.GitHubPullRequest;
import org.remus.giteabot.repository.github.model.GitHubReview;
import org.remus.giteabot.repository.github.model.GitHubReviewComment;
import org.remus.giteabot.repository.github.model.GitHubReviewThread;
import org.remus.giteabot.repository.github.model.GitHubTree;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.InlineComment;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;
import org.remus.giteabot.repository.model.WorkflowRunStatus;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * GitHub-specific implementation of {@link RepositoryApiClient}.
 * Provides all repository operations against a GitHub server using the GitHub REST API v3.
 */
@Slf4j
public class GitHubApiClient implements RepositoryApiClient {

    /** The {@code noreply} domain of github.com, the only instance whose format is documented. */
    static final String GITHUB_COM_NOREPLY_DOMAIN = "users.noreply.github.com";

    private static final String REVIEW_THREADS_QUERY = """
            query($owner: String!, $repo: String!, $number: Int!, $cursor: String) {
              repository(owner: $owner, name: $repo) {
                pullRequest(number: $number) {
                  reviewThreads(first: 100, after: $cursor) {
                    pageInfo { hasNextPage endCursor }
                    nodes { id isResolved comments(first: 1) { nodes { body } } }
                  }
                }
              }
            }""";
    private static final String RESOLVE_THREAD_MUTATION = """
            mutation($threadId: ID!) {
              resolveReviewThread(input: {threadId: $threadId}) { thread { id } }
            }""";

    private final RestClient restClient;
    private final boolean githubCom;

    /**
     * Creates a GitHubApiClient for github.com with the given RestClient.
     *
     * @param restClient  pre-configured RestClient pointing at the GitHub API base URL
     */
    public GitHubApiClient(RestClient restClient) {
        this(restClient, true);
    }

    /**
     * Creates a GitHubApiClient with the given RestClient.
     *
     * @param restClient pre-configured RestClient pointing at the GitHub API base URL
     * @param githubCom  whether the client talks to github.com rather than GitHub Enterprise,
     *                   which decides whether a {@code noreply} address may be derived
     */
    public GitHubApiClient(RestClient restClient, boolean githubCom) {
        this.restClient = restClient;
        this.githubCom = githubCom;
    }

    /**
     * Resolves the account. The commit address is, in this order:
     * <ol>
     *   <li>the address the account made public, from {@code /user};</li>
     *   <li>a {@code noreply} address listed by {@code /user/emails}, which needs the
     *       {@code user:email} scope (classic token) or the "Email addresses" read permission
     *       (fine-grained token);</li>
     *   <li>on github.com only, the documented {@code ID+login@users.noreply.github.com}. GitHub
     *       Enterprise documents no format, so nothing is derived there;</li>
     *   <li>otherwise {@link RepositoryUser#FALLBACK_EMAIL}.</li>
     * </ol>
     * A private primary address is never used: it would publish the address in commits, and
     * GitHub rejects such pushes when the account blocks them.
     */
    @Override
    public RepositoryUser getAuthenticatedUser(String owner) {
        GitHubPrivateUser user = restClient.get().uri("/user").retrieve().body(GitHubPrivateUser.class);
        if (user == null) {
            throw new IllegalStateException("GitHub /user returned no body");
        }
        String email = user.getEmail();
        if (email == null || email.isBlank()) {
            email = fetchNoreplyEmail();
        }
        if ((email == null || email.isBlank()) && githubCom && user.getId() != null && user.getLogin() != null) {
            email = "%d+%s@%s".formatted(user.getId(), user.getLogin(), GITHUB_COM_NOREPLY_DOMAIN);
        }
        return user.toGitUser(email);
    }

    /** Returns the account's {@code noreply} address from {@code /user/emails}, or {@code null}. */
    private String fetchNoreplyEmail() {
        try {
            List<GitHubEmail> emails = restClient.get()
                    .uri("/user/emails?per_page=100")
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (emails == null) {
                return null;
            }
            return emails.stream()
                    .filter(GitHubEmail::isNoreply)
                    .map(GitHubEmail::getEmail)
                    .findFirst()
                    .orElse(null);
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            log.warn("The GitHub token may not read the account e-mail addresses; give it the user:email scope "
                    + "(classic) or the Email addresses read permission (fine-grained) so commits link to the profile");
            return null;
        } catch (RestClientException e) {
            // The e-mail is optional: a failure here must not fail the account lookup.
            log.warn("Could not read the GitHub account e-mail addresses: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public boolean requiresAuthoritativePullRequestHead() {
        return true;
    }

    /**
     * Resolves the head from {@code GET /repos/{owner}/{repo}/pulls/{n}}: GitHub
     * reports the head repository inline as {@code head.repo}, so a fork PR
     * names the contributor's repository without a second request.
     */
    @Override
    public PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                              String expectedBranch) {
        GitHubPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        GitHubPullRequest.GitHubBranch head = pr != null ? pr.getHead() : null;
        if (head == null) {
            throw new IllegalStateException("GitHub pull request did not provide a head object");
        }
        String branch = PullRequestHeads.requiredString(head.getRef(),
                "GitHub pull request head ref is missing");
        String expected = PullRequestHeads.normalizeBranch(expectedBranch);
        String actual = PullRequestHeads.normalizeBranch(branch);
        if (expected == null || !Objects.equals(actual, expected)) {
            throw new IllegalStateException("GitHub pull request head branch '" + actual
                    + "' does not match expected branch '" + expected + "'");
        }
        GitHubPullRequest.GitHubRepository repository = head.getRepo();
        if (repository == null) {
            throw new IllegalStateException("GitHub pull request head repository is missing");
        }
        String repositoryName = PullRequestHeads.nonBlank(repository.getName());
        String sourceOwner = repository.getOwner() != null
                ? PullRequestHeads.nonBlank(repository.getOwner().getLogin()) : null;
        String fullName = PullRequestHeads.nonBlank(repository.getFullName());
        if ((sourceOwner == null || repositoryName == null) && fullName != null) {
            int separator = fullName.indexOf('/');
            if (separator > 0 && separator < fullName.length() - 1) {
                sourceOwner = sourceOwner == null ? fullName.substring(0, separator) : sourceOwner;
                repositoryName = repositoryName == null ? fullName.substring(separator + 1) : repositoryName;
            }
        }
        if (sourceOwner == null || repositoryName == null) {
            throw new IllegalStateException("GitHub pull request head repository coordinates are incomplete");
        }
        return new PullRequestHead(sourceOwner, repositoryName, actual,
                PullRequestHeads.nonBlank(head.getSha()));
    }

    // ---- Pull request operations ----

    @Override
    public String getPullRequestDiff(String owner, String repo, Long pullNumber) {
        log.info("Fetching diff for PR #{} in {}/{}", pullNumber, owner, repo);
        return restClient.get()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}", owner, repo, pullNumber)
                .header("Accept", "application/vnd.github.v3.diff")
                .retrieve()
                .body(String.class);
    }

    @Override
    public void postReviewComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting review comment on PR #{} in {}/{}", pullNumber, owner, repo);
        restClient.post()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews", owner, repo, pullNumber)
                .body(new ReviewRequest(body, "COMMENT"))
                .retrieve()
                .toBodilessEntity();
        log.info("Review comment posted successfully");
    }

    @Override
    public void postReview(String owner, String repo, Long pullNumber, String body, PostReviewAction action) {
        String event = reviewEvent(action);
        log.info("Posting {} review on PR #{} in {}/{}", event, pullNumber, owner, repo);
        try {
            restClient.post()
                    .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews", owner, repo, pullNumber)
                    .body(new ReviewRequest(body, event))
                    .retrieve()
                    .toBodilessEntity();
            log.info("Review posted successfully");
        } catch (RuntimeException e) {
            // A refused review posted nothing: post it without the decision, so it is not lost
            // (e.g. the provider refuses an approval of the bot's own pull request).
            if (action == null || action == PostReviewAction.NONE || !DeliveryFailures.isDefiniteRefusal(e)) {
                throw e;
            }
            log.warn("""
                    The provider refused the {} review on PR #{} in {}/{}: {} — posting the review as a \
                    plain comment""", action, pullNumber, owner, repo, e.getMessage());
            postReviewComment(owner, repo, pullNumber, body);
        }
    }

    private static String reviewEvent(PostReviewAction action) {
        if (action == null) {
            return "COMMENT";
        }
        return switch (action) {
            case APPROVE -> "APPROVE";
            case REQUEST_CHANGES -> "REQUEST_CHANGES";
            case NONE -> "COMMENT";
        };
    }

    @Override
    public CommentId postPullRequestComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting top-level comment on PR #{} in {}/{}", pullNumber, owner, repo);
        Map<?, ?> response = commentCreationRequest(owner, repo, pullNumber, body).body(Map.class);
        log.info("Comment posted successfully");
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        restClient.patch()
                .uri("/repos/{owner}/{repo}/issues/comments/{comment_id}", owner, repo, commentId)
                .body(new CommentRequest(body))
                .retrieve().toBodilessEntity();
    }

    private RestClient.ResponseSpec commentCreationRequest(String owner, String repo, Long number, String body) {
        return restClient.post()
                .uri("/repos/{owner}/{repo}/issues/{issue_number}/comments", owner, repo, number)
                .body(new CommentRequest(body)).retrieve();
    }

    @Override
    public CommentId postIssueComment(String owner, String repo, Long issueNumber, String body) {
        log.info("Posting comment on issue #{} in {}/{}", issueNumber, owner, repo);
        Map<?, ?> response = commentCreationRequest(owner, repo, issueNumber, body).body(Map.class);
        log.info("Comment posted successfully");
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updateIssueComment(String owner, String repo, Long issueNumber, CommentId commentId, String body) {
        // Issue and pull request conversations share GitHub's comment endpoint.
        updatePullRequestComment(owner, repo, issueNumber, commentId, body);
    }

    @Override
    public List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        log.info("Fetching comments for issue #{} in {}/{}", issueNumber, owner, repo);
        List<GitHubIssueComment> comments = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repos/{owner}/{repo}/issues/{issue_number}/comments")
                        .queryParam("per_page", 50)
                        .build(owner, repo, issueNumber))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return comments != null ? comments.stream().map(GitHubIssueComment::toIssueComment).toList() : List.of();
    }

    @Override
    public void assignIssue(String owner, String repo, Long issueNumber, String assignee) {
        log.info("Assigning issue #{} in {}/{} to '{}'", issueNumber, owner, repo, assignee);
        // GitHub rejects unknown or non-collaborator assignees with 422.
        restClient.post()
                .uri("/repos/{owner}/{repo}/issues/{issue_number}/assignees", owner, repo, issueNumber)
                .body(new AssigneesRequest(List.of(assignee)))
                .retrieve()
                .toBodilessEntity();
        log.info("Issue #{} assigned to '{}'", issueNumber, assignee);
    }

    @Override
    public void addReaction(String owner, String repo, CommentId commentId, String reaction) {
        log.info("Adding '{}' reaction to comment #{} in {}/{}", reaction, commentId, owner, repo);
        restClient.post()
                .uri("/repos/{owner}/{repo}/issues/comments/{comment_id}/reactions",
                        owner, repo, commentId)
                .body(new ReactionRequest(reaction))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void addPullRequestReaction(String owner, String repo, Long pullNumber, String reaction) {
        log.info("Adding '{}' reaction to PR #{} in {}/{}", reaction, pullNumber, owner, repo);
        postIssueResourceReaction(owner, repo, pullNumber, reaction);
    }

    @Override
    public void addIssueReaction(String owner, String repo, Long issueNumber, String reaction) {
        log.info("Adding '{}' reaction to issue #{} in {}/{}", reaction, issueNumber, owner, repo);
        postIssueResourceReaction(owner, repo, issueNumber, reaction);
    }

    private void postIssueResourceReaction(String owner, String repo, Long issueNumber, String reaction) {
        restClient.post()
                .uri("/repos/{owner}/{repo}/issues/{issue_number}/reactions",
                        owner, repo, issueNumber)
                .body(new ReactionRequest(reaction))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                        String filePath, int line, String body) {
        log.info("Posting inline review comment on PR #{} in {}/{} at {}:{}",
                pullNumber, owner, repo, filePath, line);
        var comment = new InlineReviewComment(body, filePath, null, line, null);
        var request = new InlineReviewRequest(null, "", "COMMENT", List.of(comment));
        restClient.post()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews", owner, repo, pullNumber)
                .body(request)
                .retrieve()
                .toBodilessEntity();
        log.info("Inline review comment posted successfully");
    }

    @Override
    public List<InlineComment> postInlineComments(String owner, String repo, Long pullNumber, String headSha,
                                                  List<InlineComment> comments) {
        log.info("Posting {} inline comment(s) on PR #{} in {}/{}", comments.size(), pullNumber, owner, repo);
        List<InlineComment> posted = new ArrayList<>(comments.stream()
                .filter(comment -> !comment.wholeFile()).toList());
        if (!posted.isEmpty()) {
            postLineComments(owner, repo, pullNumber, headSha, posted);
        }
        // GitHub takes no comments on whole files in a review.
        posted.addAll(InlineComments.postEach(comments.stream().filter(InlineComment::wholeFile).toList(),
                "PR #%d in %s/%s".formatted(pullNumber, owner, repo),
                comment -> postFileComment(owner, repo, pullNumber, headSha, comment)));
        return posted;
    }

    private void postLineComments(String owner, String repo, Long pullNumber, String headSha,
                                  List<InlineComment> comments) {
        List<InlineReviewComment> lineComments = comments.stream()
                .map(comment -> new InlineReviewComment(comment.body("suggestion"), comment.path(),
                        comment.startLine() == comment.endLine() ? null : comment.startLine(),
                        comment.endLine(), "RIGHT"))
                .toList();
        restClient.post()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews", owner, repo, pullNumber)
                .body(new InlineReviewRequest(headSha, "", "COMMENT", lineComments))
                .retrieve()
                .toBodilessEntity();
    }

    private void postFileComment(String owner, String repo, Long pullNumber, String headSha,
                                 InlineComment comment) {
        restClient.post()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/comments", owner, repo, pullNumber)
                .body(new FileComment(headSha, comment.text(), comment.path(), "file"))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                              Predicate<String> firstComment) {
        List<String> threads = new ArrayList<>();
        String cursor = null;
        do {
            GitHubReviewThread.Page page = graphQl(
                    new GraphQlRequest(REVIEW_THREADS_QUERY,
                            new ReviewThreadsVariables(owner, repo, pullNumber, cursor)),
                    new ParameterizedTypeReference<GitHubGraphQlResponse<GitHubReviewThread.QueryData>>() {})
                    .repository().pullRequest().reviewThreads();
            page.nodes().stream()
                    .filter(thread -> !thread.resolved() && thread.firstBody() != null
                            && firstComment.test(thread.firstBody()))
                    .map(GitHubReviewThread::id)
                    .forEach(threads::add);
            cursor = page.pageInfo().hasNextPage() ? page.pageInfo().endCursor() : null;
        } while (cursor != null);
        return threads;
    }

    @Override
    public void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        graphQl(new GraphQlRequest(RESOLVE_THREAD_MUTATION, new ResolveThreadVariables(threadId)),
                new ParameterizedTypeReference<GitHubGraphQlResponse<GitHubReviewThread.ResolveData>>() {});
    }

    /** GitHub has review threads in its GraphQL API only, which reports errors with status 200. */
    private <T> T graphQl(GraphQlRequest request, ParameterizedTypeReference<GitHubGraphQlResponse<T>> type) {
        GitHubGraphQlResponse<T> response = restClient.post()
                .uri(builder -> builder.replacePath(githubCom ? "/graphql" : "/api/graphql").build())
                .body(request)
                .retrieve()
                .body(type);
        if (response == null || response.hasErrors()) {
            throw new IllegalStateException("GitHub GraphQL request failed: "
                    + (response == null ? "empty response" : response.errors().getFirst().message()));
        }
        return response.data();
    }

    @Override
    public List<Review> getReviews(String owner, String repo, Long pullNumber) {
        log.info("Fetching reviews for PR #{} in {}/{}", pullNumber, owner, repo);
        List<GitHubReview> reviews = restClient.get()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews", owner, repo, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return reviews != null ? List.copyOf(reviews) : List.of();
    }

    @Override
    public List<ReviewComment> getReviewComments(String owner, String repo,
                                                 Long pullNumber, Long reviewId) {
        log.info("Fetching comments for review #{} on PR #{} in {}/{}", reviewId, pullNumber, owner, repo);
        List<GitHubReviewComment> comments = restClient.get()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/reviews/{review_id}/comments",
                        owner, repo, pullNumber, reviewId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return comments != null ? List.copyOf(comments) : List.of();
    }

    // ---- PR context enrichment ----

    @Override
    public List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        log.info("Fetching commits for PR #{} in {}/{}", pullNumber, owner, repo);
        List<GitHubCommit> commits = restClient.get()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}/commits", owner, repo, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return commits != null
                ? commits.stream().map(GitHubCommit::toPullRequestCommit).toList()
                : List.of();
    }

    @Override
    public Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        log.info("Fetching issue #{} in {}/{}", issueNumber, owner, repo);
        GitHubIssue issue = restClient.get()
                .uri("/repos/{owner}/{repo}/issues/{issue_number}", owner, repo, issueNumber)
                .retrieve()
                .body(GitHubIssue.class);
        return Optional.ofNullable(issue).map(GitHubIssue::toIssueDetails);
    }

    @Override
    public Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        return Optional.ofNullable(fetchPullRequest(owner, repo, pullNumber))
                .map(GitHubPullRequest::toPullRequestDetails);
    }

    private GitHubPullRequest fetchPullRequest(String owner, String repo, Long pullNumber) {
        log.info("Fetching pull-request #{} details in {}/{}", pullNumber, owner, repo);
        return restClient.get()
                .uri("/repos/{owner}/{repo}/pulls/{pull_number}", owner, repo, pullNumber)
                .retrieve()
                .body(GitHubPullRequest.class);
    }

    @Override
    public List<IssueDetails> searchIssues(String owner, String repo, String query) {
        log.info("Searching issues in {}/{} for '{}'", owner, repo, query);
        GitHubIssue.SearchResult result = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/search/issues")
                        .queryParam("q", "repo:" + owner + "/" + repo + " is:issue " + query)
                        .build())
                .retrieve()
                .body(GitHubIssue.SearchResult.class);
        if (result == null || result.getItems() == null) {
            return List.of();
        }
        return result.getItems().stream().map(GitHubIssue::toIssueDetails).toList();
    }

    // ---- Repository operations ----

    @Override
    public String getDefaultBranch(String owner, String repo) {
        log.info("Fetching default branch for {}/{}", owner, repo);
        Map<String, Object> repoInfo = restClient.get()
                .uri("/repos/{owner}/{repo}", owner, repo)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (repoInfo != null && repoInfo.containsKey("default_branch")) {
            return (String) repoInfo.get("default_branch");
        }
        return "main";
    }

    @Override
    public List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref) {
        log.info("Fetching repository tree for {}/{} at ref={}", owner, repo, ref);
        GitHubTree result = restClient.get()
                .uri("/repos/{owner}/{repo}/git/trees/{ref}?recursive=1", owner, repo, ref)
                .retrieve()
                .body(GitHubTree.class);
        if (result == null || result.getTree() == null) {
            return List.of();
        }
        return result.getTree().stream().map(GitHubTree.Entry::toRepositoryTreeEntry).toList();
    }

    @Override
    public String getFileContent(String owner, String repo, String path, String ref) {
        log.info("Fetching file content for {}/{}/{} at ref={}", owner, repo, path, ref);
        // Use raw media type to get full file content without base64 encoding or size limits.
        // Build URI manually to avoid Spring encoding slashes in the file path.
        String content = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repos/{owner}/{repo}/contents/")
                        .path(path)
                        .queryParam("ref", ref)
                        .build(owner, repo))
                .header("Accept", "application/vnd.github.raw+json")
                .retrieve()
                .body(String.class);
        return content != null ? content : "";
    }



    @Override
    public Long createPullRequest(String owner, String repo, String title, String body,
                                  String head, String base) {
        log.info("Creating pull request '{}' in {}/{} from {} to {}", title, owner, repo, head, base);
        Map<String, Object> result = restClient.post()
                .uri("/repos/{owner}/{repo}/pulls", owner, repo)
                .body(new CreatePullRequest(title, body, head, base))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        Long prNumber = null;
        if (result != null && result.containsKey("number")) {
            prNumber = ((Number) result.get("number")).longValue();
        }
        log.info("Pull request created: #{}", prNumber);
        return prNumber;
    }

    @Override
    public Long createIssue(String owner, String repo, String title, String body) {
        log.info("Creating issue '{}' in {}/{}", title, owner, repo);
        Map<String, Object> result = restClient.post()
                .uri("/repos/{owner}/{repo}/issues", owner, repo)
                .body(new CreateIssue(title, body))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (result != null && result.get("number") instanceof Number number) {
            return number.longValue();
        }
        return null;
    }


    // ---- Internal helpers ----

    // ---- CI workflow operations (M6) ----

    @Override
    public String dispatchWorkflow(WorkflowDispatchRequest request) {
        log.info("Dispatching GitHub Actions workflow '{}' on ref {} for {}/{}",
                request.workflowRef(), request.gitRef(), request.owner(), request.repo());
        // Snapshot of all existing run ids matching our (workflow, event=workflow_dispatch
        // [, branch]) filter -- so we can detect the *new* run we just triggered without
        // mistaking a concurrent, unrelated dispatch for ours.
        String branch = deriveBranchFilter(request.gitRef());
        Set<Long> existing = listMatchingRunIds(
                request.owner(), request.repo(), request.workflowRef(), branch);
        var body = new LinkedHashMap<String, Object>();
        body.put("ref", request.gitRef());
        if (!request.inputs().isEmpty()) {
            body.put("inputs", request.inputs());
        }
        try {
            restClient.post()
                    .uri("/repos/{owner}/{repo}/actions/workflows/{workflow}/dispatches",
                            request.owner(), request.repo(), request.workflowRef())
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                // GitHub resolves the workflow file via the repository's DEFAULT branch.
                // If the file is missing there (e.g. only present on the feature branch
                // being PR'd), the dispatch endpoint returns 404 even though the file
                // exists on the requested `ref`. Surface an actionable hint so the
                // operator does not have to guess.
                throw new IllegalStateException(
                        "GitHub returned 404 when dispatching workflow '" + request.workflowRef()
                                + "' for " + request.owner() + "/" + request.repo()
                                + " on ref " + request.gitRef() + ". GitHub resolves the workflow"
                                + " file via the repository's DEFAULT branch — make sure '"
                                + request.workflowRef() + "' exists at .github/workflows/"
                                + request.workflowRef() + " on the default branch AND declares"
                                + " 'on: workflow_dispatch:'. Original response: " + e.getMessage(),
                        e);
            }
            if (status == 422) {
                // 422 typically means the workflow file exists but does not declare
                // workflow_dispatch, or required inputs are missing.
                throw new IllegalStateException(
                        "GitHub returned 422 when dispatching workflow '" + request.workflowRef()
                                + "'. The workflow file likely does not declare"
                                + " 'on: workflow_dispatch:' or is missing a required input."
                                + " Original response: " + e.getMessage(),
                        e);
            }
            throw e;
        }
        // GitHub's dispatch endpoint does not return a run id; poll briefly for
        // the next run that appeared after our trigger and matches the same
        // (workflow, event=workflow_dispatch [, branch]) filter. If we know the
        // branch we pick the *oldest* new id (almost always our own dispatch);
        // if we don't (e.g. pull-request head refs), correlation is best-effort
        // and we log a WARN so the operator can spot cross-contamination in
        // very high-concurrency repos.
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            Long candidate = resolveNewRunId(
                    request.owner(), request.repo(), request.workflowRef(), branch, existing);
            if (candidate != null) {
                if (branch == null) {
                    log.warn("Resolved GitHub Actions run id={} for workflow '{}' on ref {} without"
                                    + " branch correlation (non-branch ref). In high-concurrency repos"
                                    + " this may attach to a different dispatch.",
                            candidate, request.workflowRef(), request.gitRef());
                }
                return String.valueOf(candidate);
            }
            try {
                Thread.sleep(1_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while resolving new GitHub run id", e);
            }
        }
        throw new IllegalStateException(
                "GitHub Actions accepted the dispatch but no new run for workflow '"
                        + request.workflowRef() + "' appeared within 15s");
    }

    @Override
    public WorkflowRunStatus getWorkflowRun(String owner, String repo, String runId) {
        try {
            Map<String, Object> run = restClient.get()
                    .uri("/repos/{owner}/{repo}/actions/runs/{run_id}", owner, repo, runId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (run == null) {
                return WorkflowRunStatus.NOT_FOUND;
            }
            String status = run.get("status") == null ? null : String.valueOf(run.get("status"));
            String conclusion = run.get("conclusion") == null ? null : String.valueOf(run.get("conclusion"));
            return mapGitHubStatus(status, conclusion);
        } catch (HttpClientErrorException.NotFound e) {
            return WorkflowRunStatus.NOT_FOUND;
        }
    }

    @Override
    public Map<String, String> getWorkflowRunOutputs(String owner, String repo, String runId) {
        // GitHub Actions does not surface per-job `outputs` via REST. The
        // CI_ACTION strategy falls back to the deployment-target preview-URL
        // template; workflows that need to ship a dynamic URL should POST it
        // to the bot's callbackUrl (see doc/PR_WORKFLOWS_CI_ACTIONS.md).
        return Map.of();
    }

    /**
     * Maps a Git ref to the {@code branch} query-parameter used by GitHub's
     * "list workflow runs" endpoint. Returns {@code null} when the ref does
     * not correspond to a single named branch (e.g. {@code refs/pull/N/head},
     * a raw SHA, or a tag) — in that case run-id correlation has to fall back
     * to "oldest new id matching event=workflow_dispatch".
     */
    public static String deriveBranchFilter(String gitRef) {
        if (gitRef == null || gitRef.isBlank()) return null;
        if (gitRef.startsWith("refs/heads/")) {
            return gitRef.substring("refs/heads/".length());
        }
        if (gitRef.startsWith("refs/") || gitRef.matches("[0-9a-f]{7,40}")) {
            // refs/tags/..., refs/pull/.../head, raw SHAs — not a branch
            return null;
        }
        // bare branch name
        return gitRef;
    }

    /**
     * Returns the set of run ids currently matching our (workflow,
     * {@code event=workflow_dispatch} [, branch]) filter. Used as a "before"
     * snapshot so {@link #resolveNewRunId} can detect the run we just
     * triggered without picking up an unrelated concurrent dispatch.
     */
    private Set<Long> listMatchingRunIds(
            String owner, String repo, String workflow, String branch) {
        Set<Long> ids = new HashSet<>();
        for (Map<String, Object> run : listRecentRuns(owner, repo, workflow, branch)) {
            Object id = run.get("id");
            if (id instanceof Number n) ids.add(n.longValue());
            else if (id != null) {
                try { ids.add(Long.parseLong(id.toString())); } catch (NumberFormatException ignored) {}
            }
        }
        return ids;
    }

    /**
     * After dispatch, pick the oldest run id that (a) was not in the
     * pre-dispatch snapshot and (b) matches our branch filter if we have one.
     * Choosing the *oldest* new id makes us prefer our own dispatch over any
     * dispatch that piled up after ours within the same poll window.
     */
    private Long resolveNewRunId(
            String owner, String repo, String workflow, String branch,
            Set<Long> existing) {
        Long bestId = null;
        for (Map<String, Object> run : listRecentRuns(owner, repo, workflow, branch)) {
            Object idObj = run.get("id");
            Long id = (idObj instanceof Number n) ? Long.valueOf(n.longValue())
                    : (idObj == null ? null : tryParseLong(idObj.toString()));
            if (id == null || existing.contains(id)) continue;
            if (branch != null) {
                Object headBranch = run.get("head_branch");
                if (headBranch != null && !branch.equals(String.valueOf(headBranch))) continue;
            }
            if (bestId == null || id < bestId) bestId = id;
        }
        return bestId;
    }

    private static Long tryParseLong(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return null; }
    }

    private List<Map<String, Object>> listRecentRuns(
            String owner, String repo, String workflow, String branch) {
        try {
            Map<String, Object> response = restClient.get()
                    .uri(uriBuilder -> {
                        var b = uriBuilder
                                .path("/repos/{owner}/{repo}/actions/workflows/{workflow}/runs")
                                .queryParam("per_page", 10)
                                .queryParam("event", "workflow_dispatch");
                        if (branch != null) b.queryParam("branch", branch);
                        return b.build(owner, repo, workflow);
                    })
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (response == null) return List.of();
            Object runs = response.get("workflow_runs");
            if (runs instanceof List<?> list) {
                List<Map<String, Object>> out = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typed = (Map<String, Object>) m;
                        out.add(typed);
                    }
                }
                return out;
            }
            return List.of();
        } catch (Exception e) {
            log.debug("Could not list GitHub Actions runs for {}/{} workflow={} branch={}: {}",
                    owner, repo, workflow, branch, e.getMessage());
            return List.of();
        }
    }

    public static WorkflowRunStatus mapGitHubStatus(String status, String conclusion) {
        if (status == null) return WorkflowRunStatus.NOT_FOUND;
        return switch (status) {
            case "queued", "requested", "waiting", "pending" -> WorkflowRunStatus.QUEUED;
            case "in_progress" -> WorkflowRunStatus.IN_PROGRESS;
            case "completed" -> "success".equals(conclusion)
                    ? WorkflowRunStatus.COMPLETED_SUCCESS
                    : WorkflowRunStatus.COMPLETED_FAILURE;
            default -> WorkflowRunStatus.IN_PROGRESS;
        };
    }

    // ---- Request DTOs ----

    record ReviewRequest(String body, String event) {}
    record CommentRequest(String body) {}
    record ReactionRequest(String content) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record InlineReviewRequest(@JsonProperty("commit_id") String commitId, String body, String event,
                               List<InlineReviewComment> comments) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record InlineReviewComment(String body, String path, @JsonProperty("start_line") Integer startLine, int line,
                               String side) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record FileComment(@JsonProperty("commit_id") String commitId, String body, String path,
                       @JsonProperty("subject_type") String subjectType) {}
    /** @param variables a record with one component per variable of the query */
    record GraphQlRequest(String query, Record variables) {}
    record ReviewThreadsVariables(String owner, String repo, long number, String cursor) {}
    record ResolveThreadVariables(String threadId) {}
    record CreatePullRequest(String title, String body, String head, String base) {}
    record AssigneesRequest(List<String> assignees) {}
    record CreateIssue(String title, String body) {}
}
