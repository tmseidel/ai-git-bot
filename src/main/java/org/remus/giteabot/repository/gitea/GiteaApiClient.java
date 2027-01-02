package org.remus.giteabot.repository.gitea;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.remus.giteabot.repository.ArtifactCommentRenderer;
import org.remus.giteabot.repository.ArtifactUploadSupport;
import org.remus.giteabot.repository.PullRequestHeads;
import org.remus.giteabot.repository.DeliveryFailures;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.gitea.model.GiteaCommit;
import org.remus.giteabot.repository.gitea.model.GiteaIssue;
import org.remus.giteabot.repository.gitea.model.GiteaIssueComment;
import org.remus.giteabot.repository.gitea.model.GiteaPullRequest;
import org.remus.giteabot.repository.gitea.model.GiteaReview;
import org.remus.giteabot.repository.gitea.model.GiteaReviewComment;
import org.remus.giteabot.repository.gitea.model.GiteaTree;
import org.remus.giteabot.repository.gitea.model.GiteaUser;
import org.remus.giteabot.repository.github.GitHubApiClient;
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
import org.remus.giteabot.repository.model.SshEndpoint;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;
import org.remus.giteabot.repository.model.WorkflowRunStatus;
import org.remus.giteabot.util.MediaTypes;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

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
 * Gitea-specific implementation of {@link RepositoryApiClient}.
 * Provides all repository operations against a Gitea server using the Gitea REST API v1.
 */
@Slf4j
public class GiteaApiClient implements RepositoryApiClient {

    private static final int REVIEW_PAGE_SIZE = 50;

    private final RestClient giteaRestClient;

    /**
     * Creates a GiteaApiClient.
     *
     * @param restClient pre-configured RestClient pointing at the Gitea API base URL
     */
    public GiteaApiClient(RestClient restClient) {
        this.giteaRestClient = restClient;
    }

    @Override
    public boolean requiresAuthoritativePullRequestHead() {
        return true;
    }

    @Override
    public PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                              String expectedBranch) {
        GiteaPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        GiteaPullRequest.GiteaBranch head = pr != null ? pr.getHead() : null;
        if (head == null) {
            throw new IllegalStateException("Gitea pull request did not provide a head object");
        }
        String branch = PullRequestHeads.requiredString(head.getRef(),
                "Gitea pull request head ref is missing");
        String expected = PullRequestHeads.normalizeBranch(expectedBranch);
        String actual = PullRequestHeads.normalizeBranch(branch);
        if (expected == null || !Objects.equals(actual, expected)) {
            throw new IllegalStateException("Gitea pull request head branch '" + actual
                    + "' does not match expected branch '" + expected + "'");
        }
        GiteaPullRequest.GiteaRepository repository = head.getRepo();
        if (repository == null) {
            throw new IllegalStateException("Gitea pull request head repository is missing");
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
            throw new IllegalStateException("Gitea pull request head repository coordinates are incomplete");
        }
        return new PullRequestHead(sourceOwner, repositoryName, actual,
                PullRequestHeads.nonBlank(head.getSha()));
    }

    /**
     * Returns the SSH clone URL Gitea reports for {@code owner/repo}.
     *
     * @param knownHosts the pinned {@code known_hosts} entries the URL's endpoint must match;
     *                   {@code null}, or entries naming no single endpoint, skip that check
     */
    public String getSshRepositoryRemote(String owner, String repo, @Nullable String knownHosts) {
        Map<String, Object> repoInfo = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}", owner, repo)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return validateSshUrl(repoInfo == null ? null : repoInfo.get("ssh_url"), knownHosts,
                "Gitea did not provide an SSH clone URL for " + owner + "/" + repo);
    }

    /**
     * Returns an SSH clone URL from a repository visible to the authenticated user, for the SSH
     * setup to scan the server's host keys from.
     * <p>
     * Deliberately not checked against pinned {@code known_hosts}, unlike
     * {@link #getSshRepositoryRemote}: the scan exists to discover the host keys, so there is
     * nothing trustworthy to pin against yet. The operator confirms the scanned keys instead.
     */
    public String getAnySshCloneUrl() {
        Map<String, Object> searchResult = giteaRestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/v1/repos/search")
                        .queryParam("limit", 1).queryParam("private", true).build())
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        Object data = searchResult == null ? null : searchResult.get("data");
        if (data instanceof List<?> repositories && !repositories.isEmpty()
                && repositories.getFirst() instanceof Map<?, ?> repository) {
            return validateSshUrl(repository.get("ssh_url"), null,
                    "Gitea did not provide an SSH URL for a visible repository");
        }
        throw new IllegalStateException("Gitea did not provide an SSH URL for a visible repository");
    }

    /** Returns the immutable ID of the user authenticated by this client's token. */
    public long getCurrentUserId() {
        return fetchAuthenticatedUser().getId();
    }

    @Override
    public RepositoryUser getAuthenticatedUser(String owner) {
        return fetchAuthenticatedUser().toGitUser();
    }

    private GiteaUser fetchAuthenticatedUser() {
        return giteaRestClient.get().uri("/api/v1/user").retrieve().body(GiteaUser.class);
    }

    /** Returns all SSH key IDs with the exact title, across paginated user keys. */
    public List<Long> getSshKeyIdsByTitle(String title) {
        return getSshKeyIds(title);
    }

    /** Returns all SSH key IDs owned by the authenticated user. */
    public List<Long> getSshKeyIds() {
        return getSshKeyIds(null);
    }

    private List<Long> getSshKeyIds(String title) {
        List<Long> ids = new ArrayList<>();
        for (int page = 1; ; page++) {
            int currentPage = page;
            List<Map<String, Object>> keys = giteaRestClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/api/v1/user/keys")
                            .queryParam("page", currentPage).queryParam("limit", 50).build())
                    .retrieve().body(new ParameterizedTypeReference<>() {});
            if (keys == null) {
                throw new IllegalStateException("Gitea did not return its SSH key list");
            }
            if (keys.isEmpty()) {
                return ids;
            }
            for (Map<String, Object> key : keys) {
                if (!(key.get("id") instanceof Number id) || id.longValue() <= 0
                        || !(key.get("title") instanceof String)) {
                    throw new IllegalStateException("Gitea returned an invalid SSH key entry");
                }
                if (title == null || title.equals(key.get("title"))) {
                    ids.add(id.longValue());
                }
            }
        }
    }

    /** Registers a writable SSH public key for the authenticated Gitea user. */
    public long createSshKey(String title, String publicKey) {
        Map<String, Object> response = giteaRestClient.post().uri("/api/v1/user/keys")
                .body(Map.of("title", title, "key", publicKey, "read_only", false))
                .retrieve().body(new ParameterizedTypeReference<>() {});
        Object id = response == null ? null : response.get("id");
        if (id instanceof Number number && number.longValue() > 0) {
            return number.longValue();
        }
        throw new IllegalStateException("Gitea did not return an ID for the registered SSH key");
    }

    /** Deletes an SSH public key owned by the authenticated Gitea user. */
    public void deleteSshKey(long id) {
        giteaRestClient.delete().uri("/api/v1/user/keys/{id}", id).retrieve().toBodilessEntity();
    }

    @Override
    public Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        return Optional.ofNullable(fetchPullRequest(owner, repo, pullNumber))
                .map(GiteaPullRequest::toPullRequestDetails);
    }

    private GiteaPullRequest fetchPullRequest(String owner, String repo, Long pullNumber) {
        log.info("Fetching pull-request #{} details in {}/{}", pullNumber, owner, repo);
        return giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}", owner, repo, pullNumber)
                .retrieve()
                .body(GiteaPullRequest.class);
    }

    private String validateSshUrl(Object sshUrl, @Nullable String knownHosts, String missingMessage) {
        if (!(sshUrl instanceof String url) || url.isBlank()) {
            throw new IllegalStateException(missingMessage);
        }
        SshEndpoint endpoint;
        try {
            endpoint = SshEndpoint.parse(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Gitea returned an invalid SSH clone URL", e);
        }
        SshEndpoint.fromKnownHosts(knownHosts).ifPresent(expected -> {
            if (!expected.matches(endpoint)) {
                throw new IllegalStateException("Gitea SSH clone URL endpoint " + endpoint.host() + ":"
                        + endpoint.port() + " does not match known_hosts endpoint "
                        + expected.host() + ":" + expected.port());
            }
        });
        return url;
    }

    @Override
    public String getPullRequestDiff(String owner, String repo, Long pullNumber) {
        log.info("Fetching diff for PR #{} in {}/{}", pullNumber, owner, repo);
        return giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}.diff", owner, repo, pullNumber)
                .header("Accept", "text/plain")
                .retrieve()
                .body(String.class);
    }

    @Override
    public void postReviewComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting review comment on PR #{} in {}/{}", pullNumber, owner, repo);
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews", owner, repo, pullNumber)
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
            giteaRestClient.post()
                    .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews", owner, repo, pullNumber)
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
            case APPROVE -> "APPROVED";
            case REQUEST_CHANGES -> "REQUEST_CHANGES";
            case NONE -> "COMMENT";
        };
    }

    @Override
    public CommentId postPullRequestComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting comment on PR #{} in {}/{}", pullNumber, owner, repo);
        Map<?, ?> response = commentCreationRequest(owner, repo, pullNumber, body).body(Map.class);
        log.info("Comment posted successfully");
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        giteaRestClient.patch()
                .uri("/api/v1/repos/{owner}/{repo}/issues/comments/{id}", owner, repo, commentId)
                .body(new CommentRequest(body))
                .retrieve().toBodilessEntity();
    }

    private RestClient.ResponseSpec commentCreationRequest(String owner, String repo, Long number, String body) {
        return giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}/comments", owner, repo, number)
                .body(new CommentRequest(body)).retrieve();
    }

    /**
     * Uploads the artifact via the Gitea issue-assets endpoint
     * ({@code POST /api/v1/repos/{o}/{r}/issues/{n}/assets}) and posts a
     * comment that links to the uploaded asset's
     * {@code browser_download_url}.
     *
     * <p>Mirrors the GitLab override: inlineable images / text still go
     * through {@link ArtifactCommentRenderer} (better reviewer UX); only the
     * renderer's summary-only fallback (large or binary non-image artifacts)
     * is replaced with a native upload. Upload failures degrade gracefully
     * to the renderer summary comment.</p>
     */
    @Override
    public void attachPullRequestArtifact(String owner, String repo, Long pullNumber,
                                          String fileName, String contentType, byte[] payload) {
        ArtifactCommentRenderer.RenderedComment rendered =
                ArtifactCommentRenderer.render(fileName, contentType, payload);
        if (rendered.mode() != ArtifactCommentRenderer.RenderMode.SUMMARY_ONLY) {
            postPullRequestComment(owner, repo, pullNumber, rendered.markdown());
            return;
        }
        try {
            String linkMarkdown = uploadIssueAsset(owner, repo, pullNumber, fileName, contentType, payload);
            int byteLen = payload == null ? 0 : payload.length;
            postPullRequestComment(owner, repo, pullNumber,
                    ArtifactUploadSupport.buildLinkComment(fileName, byteLen, linkMarkdown));
        } catch (RuntimeException e) {
            log.warn("Gitea native artifact upload for PR #{} in {}/{} failed: {} — falling back to summary comment",
                    pullNumber, owner, repo, e.toString());
            postPullRequestComment(owner, repo, pullNumber, rendered.markdown());
        }
    }

    /**
     * Calls the Gitea issue-assets endpoint and returns a Markdown link to
     * the uploaded asset's {@code browser_download_url}. Visible for tests.
     */
    String uploadIssueAsset(String owner, String repo, Long issueNumber,
                            String fileName, String contentType, byte[] payload) {
        String safeName = (fileName == null || fileName.isBlank()) ? "artifact.bin" : fileName.trim();
        MediaType mediaType = MediaTypes.parseOrOctetStream(contentType);

        ByteArrayResource fileResource = new ByteArrayResource(payload == null ? new byte[0] : payload) {
            @Override
            public String getFilename() {
                return safeName;
            }
        };
        HttpHeaders fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(mediaType);
        HttpEntity<ByteArrayResource> filePart = new HttpEntity<>(fileResource, fileHeaders);

        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("attachment", filePart);

        Map<String, Object> response = giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}/assets", owner, repo, issueNumber)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (response == null) {
            throw new IllegalStateException("Gitea issue-assets endpoint returned empty body");
        }
        Object url = response.get("browser_download_url");
        if (url instanceof String u && !u.isBlank()) {
            return ArtifactUploadSupport.linkMarkdown(safeName, u);
        }
        throw new IllegalStateException("Gitea issue-assets response missing 'browser_download_url'");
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
        // Issue and pull request conversations share Gitea's comment endpoint.
        updatePullRequestComment(owner, repo, issueNumber, commentId, body);
    }

    @Override
    public List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        log.info("Fetching comments for issue #{} in {}/{}", issueNumber, owner, repo);
        List<GiteaIssueComment> comments = giteaRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v1/repos/{owner}/{repo}/issues/{index}/comments")
                        .queryParam("limit", 50)
                        .build(owner, repo, issueNumber))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return comments != null ? comments.stream().map(GiteaIssueComment::toIssueComment).toList() : List.of();
    }

    @Override
    public void assignIssue(String owner, String repo, Long issueNumber, String assignee) {
        log.info("Assigning issue #{} in {}/{} to '{}'", issueNumber, owner, repo, assignee);
        giteaRestClient.patch()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}", owner, repo, issueNumber)
                .body(new EditIssueAssigneesRequest(List.of(assignee)))
                .retrieve()
                .toBodilessEntity();
        // Gitea's EditIssue silently drops unknown or non-assignable usernames,
        // so verify the assignment actually took effect.
        Map<String, Object> issue = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}", owner, repo, issueNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        boolean assigned = issue != null
                && issue.get("assignees") instanceof List<?> assignees
                && assignees.stream()
                        .filter(Map.class::isInstance)
                        .map(Map.class::cast)
                        .map(a -> a.get("login"))
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .anyMatch(login -> login.equalsIgnoreCase(assignee));
        if (!assigned) {
            throw new IllegalArgumentException(
                    "User '" + assignee + "' is not assignable on " + owner + "/" + repo);
        }
        log.info("Issue #{} assigned to '{}'", issueNumber, assignee);
    }

    @Override
    public void addReaction(String owner, String repo, CommentId commentId, String reaction) {
        log.info("Adding '{}' reaction to comment #{} in {}/{}", reaction, commentId, owner, repo);
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/issues/comments/{id}/reactions", owner, repo, commentId)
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
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}/reactions", owner, repo, issueNumber)
                .body(new ReactionRequest(reaction))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                        String filePath, int line, String body) {
        log.info("Posting inline review comment on PR #{} in {}/{} at {}:{}", pullNumber, owner, repo, filePath, line);
        var request = new InlineReviewRequest(null, "", "COMMENT",
                List.of(new InlineReviewComment(body, line, filePath)));
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews", owner, repo, pullNumber)
                .body(request)
                .retrieve()
                .toBodilessEntity();
        log.info("Inline review comment posted successfully");
    }

    @Override
    public boolean supportsInlineSuggestions() {
        return false;
    }

    @Override
    public List<InlineComment> postInlineComments(String owner, String repo, Long pullNumber, String headSha,
                                                  List<InlineComment> comments) {
        if (comments.stream().anyMatch(comment -> comment.replacement() != null)) {
            throw new UnsupportedOperationException("Gitea cannot apply suggested changes from a comment");
        }
        log.info("Posting {} inline comment(s) on PR #{} in {}/{}", comments.size(), pullNumber, owner, repo);
        // Gitea comments on a single line, also when the comment is about the whole file.
        List<InlineReviewComment> lineComments = comments.stream()
                .map(comment -> new InlineReviewComment(comment.text(), comment.endLine(), comment.path()))
                .toList();
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews", owner, repo, pullNumber)
                .body(new InlineReviewRequest(headSha, "", "COMMENT", lineComments))
                .retrieve()
                .toBodilessEntity();
        return comments;
    }

    @Override
    public List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                              Predicate<String> firstComment) {
        List<String> threads = new ArrayList<>();
        List<GiteaReview> reviews;
        int page = 1;
        do {
            reviews = giteaRestClient.get()
                    .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews?limit={size}&page={page}",
                            owner, repo, pullNumber, REVIEW_PAGE_SIZE, page++)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (reviews == null) {
                break;
            }
            for (GiteaReview review : reviews) {
                if (review.getCommentsCount() != null && review.getCommentsCount() > 0) {
                    threads.addAll(findOpenComments(owner, repo, pullNumber, review.getId(), firstComment));
                }
            }
        } while (!reviews.isEmpty());
        return threads;
    }

    /** Gitea has no thread object: resolving a comment resolves its conversation. */
    private List<String> findOpenComments(String owner, String repo, Long pullNumber, long reviewId,
                                          Predicate<String> text) {
        List<GiteaReviewComment> comments = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews/{id}/comments",
                        owner, repo, pullNumber, reviewId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (comments == null) {
            return List.of();
        }
        return comments.stream()
                .filter(comment -> comment.getResolver() == null && comment.getBody() != null
                        && text.test(comment.getBody()))
                .map(comment -> String.valueOf(comment.getId()))
                .toList();
    }

    @Override
    public void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/comments/{id}/resolve", owner, repo, threadId)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<Review> getReviews(String owner, String repo, Long pullNumber) {
        log.info("Fetching reviews for PR #{} in {}/{}", pullNumber, owner, repo);
        List<GiteaReview> reviews = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews", owner, repo, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return reviews != null ? List.copyOf(reviews) : List.of();
    }

    @Override
    public List<ReviewComment> getReviewComments(String owner, String repo, Long pullNumber,
                                                       Long reviewId) {
        log.info("Fetching comments for review #{} on PR #{} in {}/{}", reviewId, pullNumber, owner, repo);
        List<GiteaReviewComment> comments = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/reviews/{id}/comments",
                        owner, repo, pullNumber, reviewId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return comments != null ? List.copyOf(comments) : List.of();
    }

    // ---- PR context enrichment ----

    @Override
    public List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        log.info("Fetching commits for PR #{} in {}/{}", pullNumber, owner, repo);
        List<GiteaCommit> commits = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/pulls/{index}/commits", owner, repo, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return commits != null
                ? commits.stream().map(GiteaCommit::toPullRequestCommit).toList()
                : List.of();
    }

    @Override
    public Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        log.info("Fetching issue #{} in {}/{}", issueNumber, owner, repo);
        GiteaIssue issue = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/issues/{index}", owner, repo, issueNumber)
                .retrieve()
                .body(GiteaIssue.class);
        return Optional.ofNullable(issue).map(GiteaIssue::toIssueDetails);
    }

    @Override
    public List<IssueDetails> searchIssues(String owner, String repo, String query) {
        log.info("Searching issues in {}/{} for '{}'", owner, repo, query);
        List<GiteaIssue> issues = giteaRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v1/repos/{owner}/{repo}/issues")
                        .queryParam("state", "all")
                        .queryParam("q", query)
                        .build(owner, repo))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return issues != null ? issues.stream().map(GiteaIssue::toIssueDetails).toList() : List.of();
    }

    // ---- Repository operations for the issue implementation agent ----

    @Override
    public String getDefaultBranch(String owner, String repo) {
        log.info("Fetching default branch for {}/{}", owner, repo);
        Map<String, Object> repoInfo = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}", owner, repo)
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
        GiteaTree result = giteaRestClient.get()
                .uri("/api/v1/repos/{owner}/{repo}/git/trees/{ref}?recursive=true", owner, repo, ref)
                .retrieve()
                .body(GiteaTree.class);
        if (result == null || result.getTree() == null) {
            return List.of();
        }
        return result.getTree().stream().map(GiteaTree.Entry::toRepositoryTreeEntry).toList();
    }

    @Override
    public String getFileContent(String owner, String repo, String path, String ref) {
        log.info("Fetching file content for {}/{}/{} at ref={}", owner, repo, path, ref);
        // Use the raw endpoint to get full file content without base64 encoding or size limits.
        // Build URI manually to avoid Spring encoding slashes in the file path.
        String content = giteaRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v1/repos/{owner}/{repo}/raw/")
                        .path(path)
                        .queryParam("ref", ref)
                        .build(owner, repo))
                .retrieve()
                .body(String.class);
        return content != null ? content : "";
    }




    @Override
    public Long createPullRequest(String owner, String repo, String title, String body,
                                  String head, String base) {
        log.info("Creating pull request '{}' in {}/{} from {} to {}", title, owner, repo, head, base);
        Map<String, Object> result = giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/pulls", owner, repo)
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
        Map<String, Object> result = giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/issues", owner, repo)
                .body(new CreateIssue(title, body))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (result != null && result.get("number") instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    // ---- CI workflow operations (M6) ----

    @Override
    public String dispatchWorkflow(WorkflowDispatchRequest request) {
        log.info("Dispatching Gitea Actions workflow '{}' on ref {} for {}/{}",
                request.workflowRef(), request.gitRef(), request.owner(), request.repo());
        // See GitHubApiClient.dispatchWorkflow for the correlation strategy —
        // Gitea Actions mirrors the GitHub Actions REST shape so the same
        // (event=workflow_dispatch [, branch]) filter applies.
        String branch = GitHubApiClient.deriveBranchFilter(request.gitRef());
        Set<Long> existing = listMatchingRunIds(
                request.owner(), request.repo(), request.workflowRef(), branch);
        var body = new LinkedHashMap<String, Object>();
        body.put("ref", request.gitRef());
        if (!request.inputs().isEmpty()) {
            body.put("inputs", request.inputs());
        }
        giteaRestClient.post()
                .uri("/api/v1/repos/{owner}/{repo}/actions/workflows/{workflow}/dispatches",
                        request.owner(), request.repo(), request.workflowRef())
                .body(body)
                .retrieve()
                .toBodilessEntity();
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            Long candidate = resolveNewRunId(
                    request.owner(), request.repo(), request.workflowRef(), branch, existing);
            if (candidate != null) {
                if (branch == null) {
                    log.warn("Resolved Gitea Actions run id={} for workflow '{}' on ref {} without"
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
                throw new IllegalStateException("Interrupted while resolving new Gitea run id", e);
            }
        }
        throw new IllegalStateException(
                "Gitea Actions accepted the dispatch but no new run for workflow '"
                        + request.workflowRef() + "' appeared within 15s. Make sure Gitea Actions (≥ 1.21) is enabled.");
    }

    @Override
    public WorkflowRunStatus getWorkflowRun(String owner, String repo, String runId) {
        try {
            Map<String, Object> run = giteaRestClient.get()
                    .uri("/api/v1/repos/{owner}/{repo}/actions/runs/{run_id}", owner, repo, runId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (run == null) return WorkflowRunStatus.NOT_FOUND;
            String status = run.get("status") == null ? null : String.valueOf(run.get("status"));
            String conclusion = run.get("conclusion") == null ? null : String.valueOf(run.get("conclusion"));
            // Gitea Actions reuses the GitHub vocabulary (queued / in_progress / completed).
            return GitHubApiClient.mapGitHubStatus(status, conclusion);
        } catch (HttpClientErrorException.NotFound e) {
            return WorkflowRunStatus.NOT_FOUND;
        }
    }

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

    private Long resolveNewRunId(
            String owner, String repo, String workflow, String branch,
            Set<Long> existing) {
        Long bestId = null;
        for (Map<String, Object> run : listRecentRuns(owner, repo, workflow, branch)) {
            Object idObj = run.get("id");
            long id;
            if (idObj instanceof Number n) {
                id = n.longValue();
            } else if (idObj == null) {
                continue;
            } else {
                try { id = Long.parseLong(idObj.toString()); }
                catch (NumberFormatException e) { continue; }
            }
            if (existing.contains(id)) continue;
            if (branch != null) {
                Object headBranch = run.get("head_branch");
                if (headBranch != null && !branch.equals(String.valueOf(headBranch))) continue;
            }
            if (bestId == null || id < bestId) bestId = id;
        }
        return bestId;
    }

    private List<Map<String, Object>> listRecentRuns(
            String owner, String repo, String workflow, String branch) {
        try {
            // NB: Gitea exposes workflow runs under /actions/runs (with the
            // workflow as a query parameter), NOT under the GitHub-shaped
            // /actions/workflows/{workflow}/runs path. Calling the GitHub
            // path returns Gitea's HTML 404 ("404 page not found") which
            // surfaces in the bot log as a hard-to-diagnose error.
            //
            // See Gitea OpenAPI: GET /repos/{owner}/{repo}/actions/runs
            // accepts workflow=, event=, branch=, status=, head_sha=,
            // actor=, limit=, page= and returns {"workflow_runs":[...]}.
            Map<String, Object> response = giteaRestClient.get()
                    .uri(uriBuilder -> {
                        var b = uriBuilder
                                .path("/api/v1/repos/{owner}/{repo}/actions/runs")
                                .queryParam("limit", 10)
                                .queryParam("event", "workflow_dispatch")
                                .queryParam("workflow", workflow);
                        if (branch != null) b.queryParam("branch", branch);
                        return b.build(owner, repo);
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
            log.debug("Could not list Gitea Actions runs for {}/{} workflow={} branch={}: {}",
                    owner, repo, workflow, branch, e.getMessage());
            return List.of();
        }
    }

    record ReviewRequest(String body, String event) {}
    record CommentRequest(String body) {}
    record ReactionRequest(String content) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record InlineReviewRequest(@JsonProperty("commit_id") String commitId, String body, String event,
                               List<InlineReviewComment> comments) {}
    record InlineReviewComment(String body, @JsonProperty("new_position") int newPosition, String path) {}
    record CreatePullRequest(String title, String body, String head, String base) {}
    record CreateIssue(String title, String body) {}
    record EditIssueAssigneesRequest(List<String> assignees) {}
}
