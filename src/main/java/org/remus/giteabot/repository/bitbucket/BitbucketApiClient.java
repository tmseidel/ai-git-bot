package org.remus.giteabot.repository.bitbucket;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.repository.ArtifactCommentRenderer;
import org.remus.giteabot.repository.ArtifactUploadSupport;
import org.remus.giteabot.repository.PullRequestHeads;
import org.remus.giteabot.repository.InlineComments;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.bitbucket.model.BitbucketAccount;
import org.remus.giteabot.repository.bitbucket.model.BitbucketCommit;
import org.remus.giteabot.repository.bitbucket.model.BitbucketContent;
import org.remus.giteabot.repository.bitbucket.model.BitbucketEmail;
import org.remus.giteabot.repository.bitbucket.model.BitbucketInline;
import org.remus.giteabot.repository.bitbucket.model.BitbucketIssue;
import org.remus.giteabot.repository.bitbucket.model.BitbucketIssueComment;
import org.remus.giteabot.repository.bitbucket.model.BitbucketPullRequest;
import org.remus.giteabot.repository.bitbucket.model.BitbucketReviewComment;
import org.remus.giteabot.repository.bitbucket.model.BitbucketTreeEntry;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.InlineComment;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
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
import org.springframework.web.client.RestClientException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Bitbucket Cloud implementation of {@link RepositoryApiClient}.
 * Provides all repository operations against Bitbucket Cloud using the REST API 2.0.
 * <p>
 * API documentation: <a href="https://developer.atlassian.com/cloud/bitbucket/rest/intro/">Bitbucket Cloud REST API</a>
 */
@Slf4j
public class BitbucketApiClient implements RepositoryApiClient {

    private static final Pattern FULL_COMMIT_HASH = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern COMMIT_PREFIX = Pattern.compile("[0-9a-f]{7,63}");
    private static final Pattern REPOSITORY_PATH = Pattern.compile("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+");
    private final RestClient restClient;
    private final String cloneUrl;

    /**
     * Creates a BitbucketApiClient with the given RestClient and clone URL.
     *
     * @param restClient  pre-configured RestClient pointing at the Bitbucket API base URL
     * @param cloneUrl    the credential-free HTTP clone base URL
     */
    public BitbucketApiClient(RestClient restClient, String cloneUrl) {
        this.restClient = restClient;
        this.cloneUrl = cloneUrl;
    }

    /**
     * Bitbucket Cloud has no real usernames: accounts log in with their e-mail address and are
     * best identified by the account id. The username is therefore the primary e-mail address,
     * which Bitbucket only returns from a second endpoint. A token without permission for that
     * yields no e-mail: the username is then the account id and the commit address
     * {@link RepositoryUser#FALLBACK_EMAIL}.
     */
    @Override
    public RepositoryUser getAuthenticatedUser(String owner) {
        BitbucketAccount account = fetchAuthenticatedAccount();
        String email = fetchPrimaryEmail();
        String username = email != null ? email : account.accountId();
        return new RepositoryUser(account.accountId(), username, account.name(), email, account.webUrl());
    }

    private BitbucketAccount fetchAuthenticatedAccount() {
        BitbucketAccount account = restClient.get()
                .uri("/user")
                .retrieve()
                .body(BitbucketAccount.class);
        if (account == null || account.accountId() == null) {
            throw new IllegalStateException("Bitbucket /user returned no account_id");
        }
        return account;
    }

    private String fetchPrimaryEmail() {
        try {
            BitbucketEmail.Page page = restClient.get()
                    .uri("/user/emails")
                    .retrieve()
                    .body(BitbucketEmail.Page.class);
            if (page != null && page.getValues() != null) {
                for (BitbucketEmail email : page.getValues()) {
                    if (email.isPrimary() && email.getEmail() != null) {
                        return email.getEmail();
                    }
                }
            }
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            log.warn("The Bitbucket token may not read the account e-mail, so commits will not link to the profile: "
                    + "check that it has the read:user:bitbucket scope");
        } catch (RestClientException e) {
            // The e-mail is optional: a failure here must not fail the account lookup.
            log.warn("Could not read the Bitbucket account e-mail, so commits will not link to the profile: {}",
                    e.getMessage());
        }
        return null;
    }

    // ---- Pull request operations ----

    @Override
    public boolean requiresAuthoritativePullRequestHead() {
        return true;
    }

    /**
     * Resolves the repository that owns the pull request's source branch. A pull request whose
     * source and destination are the same repository (same {@code uuid}, or same
     * {@code full_name} when Bitbucket reports no uuid) comes from {@code owner/repo} itself, so
     * the caller's coordinates are returned unchanged; any other source is a fork, reported as its
     * {@code workspace/repo_slug}. Incomplete coordinates fail instead of reporting the destination:
     * a fork mistaken for the destination would let a {@code PUSH_BACK} workspace commit to a
     * destination branch that merely shares the contributor's branch name.
     */
    @Override
    public PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                              String expectedBranch) {
        BitbucketPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        if (pr == null) {
            throw new IllegalStateException("Bitbucket did not return pull request #" + pullNumber);
        }
        BitbucketPullRequest.Endpoint source = pr.source();
        String branch = PullRequestHeads.requiredString(source.branchName(),
                "Bitbucket pull request source branch is missing");
        String expected = PullRequestHeads.normalizeBranch(expectedBranch);
        String actual = PullRequestHeads.normalizeBranch(branch);
        if (expected == null || !Objects.equals(actual, expected)) {
            throw new IllegalStateException("Bitbucket pull request source branch '" + actual
                    + "' does not match expected branch '" + expected + "'");
        }
        String sha = PullRequestHeads.nonBlank(source.commitHash());
        if (sameRepository(source, pr.destination())) {
            return new PullRequestHead(owner, repo, actual, sha);
        }
        String fullName = PullRequestHeads.requiredString(source.repositoryFullName(),
                "Bitbucket pull request source repository is missing");
        int separator = fullName.indexOf('/');
        if (separator <= 0 || separator == fullName.length() - 1 || fullName.indexOf('/', separator + 1) >= 0) {
            throw new IllegalStateException("Bitbucket source repository '" + fullName
                    + "' is not a workspace/repository path");
        }
        return new PullRequestHead(fullName.substring(0, separator), fullName.substring(separator + 1), actual, sha);
    }

    private static boolean sameRepository(BitbucketPullRequest.Endpoint source,
                                          BitbucketPullRequest.Endpoint destination) {
        String sourceUuid = PullRequestHeads.nonBlank(source.repositoryUuid());
        String destinationUuid = PullRequestHeads.nonBlank(destination.repositoryUuid());
        if (sourceUuid != null && destinationUuid != null) {
            return sourceUuid.equalsIgnoreCase(destinationUuid);
        }
        String sourceName = PullRequestHeads.nonBlank(source.repositoryFullName());
        String destinationName = PullRequestHeads.nonBlank(destination.repositoryFullName());
        return sourceName != null && sourceName.equalsIgnoreCase(destinationName);
    }

    /** Reads PR details, expanding the source and destination hashes in their respective repositories. */
    @Override
    public Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        BitbucketPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        if (pr == null) {
            return Optional.empty();
        }
        return Optional.of(new PullRequestDetails(pr.title(), pr.description(), pr.toPullRequestState(),
                pr.source().branchName(), pullRequestCommitSha(pr.source()),
                pr.destination().branchName(), pullRequestCommitSha(pr.destination())));
    }

    @Override
    public String getPullRequestHeadSha(String owner, String repo, Long pullNumber) {
        BitbucketPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        return pr == null ? null : pullRequestCommitSha(pr.source());
    }

    private String pullRequestCommitSha(BitbucketPullRequest.Endpoint side) {
        return resolveCommitSha(side.repositoryFullName(), side.commitHash());
    }

    /**
     * Returns a full commit SHA, or {@code null} if Bitbucket cannot confirm an abbreviation in the named repository.
     */
    @Override
    public String resolveCommitSha(String repository, String hash) {
        if (hash == null) {
            return null;
        }
        if (FULL_COMMIT_HASH.matcher(hash).matches()) {
            return hash;
        }
        if (!COMMIT_PREFIX.matcher(hash).matches() || repository == null
                || !REPOSITORY_PATH.matcher(repository).matches()) {
            return null;
        }
        String[] path = repository.split("/", 2);
        if (".".equals(path[1]) || "..".equals(path[1])) {
            return null;
        }
        try {
            var response = restClient.get().uri("/repositories/{workspace}/{repo}/commit/{hash}", path[0], path[1], hash)
                    .retrieve().toEntity(new ParameterizedTypeReference<Map<String, Object>>() {});
            Map<?, ?> commit = object(response.getBody());
            String fullSha = string(commit.get("hash"));
            // shortcut: prefix uniqueness depends on Bitbucket; qualify collisions before stricter publication guarantees.
            if (response.getStatusCode().is2xxSuccessful() && !commit.containsKey("error")
                    && "commit".equals(commit.get("type")) && fullSha != null
                    && FULL_COMMIT_HASH.matcher(fullSha).matches() && fullSha.startsWith(hash)
                    && repository.equals(object(commit.get("repository")).get("full_name"))) {
                return fullSha;
            }
        } catch (RestClientException e) {
            log.debug("Could not resolve a Bitbucket PR commit ({})", e.getClass().getSimpleName());
        }
        return null;
    }

    private static Map<?, ?> object(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String string(Object value) {
        return value instanceof String text ? text : null;
    }

    @Override
    public boolean isPullRequestOpen(String owner, String repo, Long pullNumber) {
        BitbucketPullRequest pr = fetchPullRequest(owner, repo, pullNumber);
        return pr != null && pr.isOpen();
    }

    private BitbucketPullRequest fetchPullRequest(String owner, String repo, Long pullNumber) {
        return restClient.get()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}", owner, repo, pullNumber)
                .retrieve()
                .body(BitbucketPullRequest.class);
    }

    @Override
    public String getPullRequestDiff(String owner, String repo, Long pullNumber) {
        log.info("Fetching diff for PR #{} in {}/{}", pullNumber, owner, repo);
        try {
            // Bitbucket Cloud's diff endpoint returns a 302 redirect to the actual diff
            // content; the auto-configured HttpComponents client follows redirects by default.
            String diff = restClient.get()
                    .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/diff",
                            owner, repo, pullNumber)
                    .header("Accept", "text/plain")
                    .retrieve()
                    .body(String.class);
            log.debug("Diff response length: {}", diff != null ? diff.length() : 0);
            return diff;
        } catch (Exception e) {
            log.error("Failed to fetch diff for PR #{} in {}/{}: {}", pullNumber, owner, repo, e.getMessage(), e);
            return null;
        }
    }


    @Override
    public void postReviewComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting review comment on PR #{} in {}/{}", pullNumber, owner, repo);
        commentCreationRequest(owner, repo, pullNumber, body).toBodilessEntity();
        log.info("Review comment posted successfully");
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
        restClient.put()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments/{comment_id}",
                        owner, repo, pullNumber, commentId)
                .body(Map.of("content", Map.of("raw", body))).retrieve().toBodilessEntity();
    }

    private RestClient.ResponseSpec commentCreationRequest(String owner, String repo, Long pullNumber, String body) {
        return restClient.post()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments",
                        owner, repo, pullNumber)
                .body(Map.of("content", Map.of("raw", body))).retrieve();
    }

    /**
     * Uploads the artifact via Bitbucket Cloud's repository downloads bucket
     * ({@code POST /repositories/{ws}/{repo}/downloads}) and posts a PR
     * comment linking to the resulting file under
     * {@code {cloneUrl}/{ws}/{repo}/downloads/{fileName}}.
     *
     * <p>Bitbucket has no per-PR attachment API; the {@code downloads}
     * endpoint is the only place to host arbitrary files. For inlineable
     * artifacts the shared {@link ArtifactCommentRenderer} is preferred
     * (better reviewer UX); only the renderer's summary-only fallback
     * (large or binary non-image artifacts) triggers a native upload.</p>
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
            String linkMarkdown = uploadRepositoryDownload(owner, repo, fileName, contentType, payload);
            int byteLen = payload == null ? 0 : payload.length;
            postPullRequestComment(owner, repo, pullNumber,
                    ArtifactUploadSupport.buildLinkComment(fileName, byteLen, linkMarkdown));
        } catch (RuntimeException e) {
            log.warn("Bitbucket native artifact upload for PR #{} in {}/{} failed: {} — falling back to summary comment",
                    pullNumber, owner, repo, e.toString());
            postPullRequestComment(owner, repo, pullNumber, rendered.markdown());
        }
    }

    /**
     * Calls the Bitbucket downloads endpoint and returns a Markdown link to
     * the uploaded file. Visible for tests.
     */
    String uploadRepositoryDownload(String owner, String repo, String fileName,
                                    String contentType, byte[] payload) {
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
        form.add("files", filePart);

        restClient.post()
                .uri("/repositories/{workspace}/{repo}/downloads", owner, repo)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .toBodilessEntity();

        String downloadUrl = buildDownloadUrl(owner, repo, safeName);
        return ArtifactUploadSupport.linkMarkdown(safeName, downloadUrl);
    }

    private String buildDownloadUrl(String workspace, String repo, String fileName) {
        String base = cloneUrl;
        if (base == null || base.isBlank()) {
            base = "https://bitbucket.org";
        }
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return trimmed + "/" + workspace + "/" + repo + "/downloads/" + urlEncodePath(fileName);
    }

    private static String urlEncodePath(String s) {
        // Encode but keep typical safe punctuation in download filenames.
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @Override
    public CommentId postIssueComment(String owner, String repo, Long issueNumber, String body) {
        log.info("Posting comment on issue #{} in {}/{}", issueNumber, owner, repo);
        Map<?, ?> response = restClient.post()
                .uri("/repositories/{workspace}/{repo}/issues/{issue_id}/comments",
                        owner, repo, issueNumber)
                .body(Map.of("content", Map.of("raw", body)))
                .retrieve()
                .body(Map.class);
        log.info("Comment posted successfully");
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updateIssueComment(String owner, String repo, Long issueNumber, CommentId commentId, String body) {
        restClient.put()
                .uri("/repositories/{workspace}/{repo}/issues/{issue_id}/comments/{comment_id}",
                        owner, repo, issueNumber, commentId)
                .body(Map.of("content", Map.of("raw", body))).retrieve().toBodilessEntity();
    }

    @Override
    public List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        log.info("Fetching comments for issue #{} in {}/{}", issueNumber, owner, repo);
        BitbucketIssueComment.Page page = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repositories/{workspace}/{repo}/issues/{issue_id}/comments")
                        .queryParam("pagelen", 50)
                        .build(owner, repo, issueNumber))
                .retrieve()
                .body(BitbucketIssueComment.Page.class);
        if (page == null || page.getValues() == null) {
            return List.of();
        }
        return page.getValues().stream().map(BitbucketIssueComment::toIssueComment).toList();
    }

    @Override
    public void addReaction(String owner, String repo, CommentId commentId, String reaction) {
        // Bitbucket Cloud does not support reactions on comments.
        log.debug("Reactions not supported on Bitbucket Cloud, ignoring reaction '{}' on comment #{}",
                reaction, commentId);
    }

    @Override
    public void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                        String filePath, int line, String body) {
        log.info("Posting inline review comment on PR #{} in {}/{} at {}:{}",
                pullNumber, owner, repo, filePath, line);
        restClient.post()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments",
                        owner, repo, pullNumber)
                .body(new CreateComment(BitbucketContent.ofRaw(body), new BitbucketInline(filePath, null, line)))
                .retrieve()
                .toBodilessEntity();
        log.info("Inline review comment posted successfully");
    }

    @Override
    public List<InlineComment> postInlineComments(String owner, String repo, Long pullNumber, String headSha,
                                                  List<InlineComment> comments) {
        log.info("Posting {} inline comment(s) on PR #{} in {}/{}", comments.size(), pullNumber, owner, repo);
        return InlineComments.postEach(comments, "PR #%d in %s/%s".formatted(pullNumber, owner, repo),
                comment -> postInlineComment(owner, repo, pullNumber, comment));
    }

    private void postInlineComment(String owner, String repo, Long pullNumber, InlineComment comment) {
        BitbucketInline inline = new BitbucketInline(comment.path(),
                comment.startLine() == comment.endLine() ? null : comment.startLine(),
                comment.wholeFile() ? null : comment.endLine());
        restClient.post()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments",
                        owner, repo, pullNumber)
                .body(new CreateComment(BitbucketContent.ofRaw(comment.body("suggestion")), inline))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                              Predicate<String> firstComment) {
        List<String> threads = new ArrayList<>();
        BitbucketReviewComment.Page comments;
        int page = 1;
        do {
            comments = restClient.get()
                    .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments?pagelen=100&page={page}",
                            owner, repo, pullNumber, page++)
                    .retrieve()
                    .body(BitbucketReviewComment.Page.class);
            if (comments == null || comments.values() == null) {
                break;
            }
            comments.values().stream()
                    .filter(comment -> comment.isOpenInlineThread() && comment.getBody() != null
                            && firstComment.test(comment.getBody()))
                    .map(comment -> String.valueOf(comment.getId()))
                    .forEach(threads::add);
        } while (comments.next() != null);
        return threads;
    }

    @Override
    public void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        restClient.post()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments/{comment_id}/resolve",
                        owner, repo, pullNumber, threadId)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<Review> getReviews(String owner, String repo, Long pullNumber) {
        log.info("Fetching reviews (activity) for PR #{} in {}/{}", pullNumber, owner, repo);
        // Bitbucket Cloud uses activity endpoint; we look for approval activities.
        // For simplicity, we return an empty list as Bitbucket has no direct review equivalent.
        // The bot primarily needs comment-based interactions which work through the comment endpoints.
        return List.of();
    }

    @Override
    public List<ReviewComment> getReviewComments(String owner, String repo,
                                                 Long pullNumber, Long reviewId) {
        log.info("Fetching comments for PR #{} in {}/{}", pullNumber, owner, repo);
        // Bitbucket doesn't have review IDs; fetch all PR comments instead.
        List<BitbucketReviewComment> comments = restClient.get()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/comments",
                        owner, repo, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return comments != null ? List.copyOf(comments) : List.of();
    }

    // ---- PR context enrichment ----

    @Override
    public List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        log.info("Fetching commits for PR #{} in {}/{}", pullNumber, owner, repo);
        BitbucketCommit.Page page = restClient.get()
                .uri("/repositories/{workspace}/{repo}/pullrequests/{pr_id}/commits",
                        owner, repo, pullNumber)
                .retrieve()
                .body(BitbucketCommit.Page.class);
        if (page == null || page.getValues() == null) {
            return List.of();
        }
        return page.getValues().stream().map(BitbucketCommit::toPullRequestCommit).toList();
    }

    @Override
    public Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        log.info("Fetching issue #{} in {}/{}", issueNumber, owner, repo);
        BitbucketIssue issue = restClient.get()
                .uri("/repositories/{workspace}/{repo}/issues/{issue_id}",
                        owner, repo, issueNumber)
                .retrieve()
                .body(BitbucketIssue.class);
        return Optional.ofNullable(issue).map(BitbucketIssue::toIssueDetails);
    }

    // ---- Repository operations ----

    @Override
    public String getDefaultBranch(String owner, String repo) {
        log.info("Fetching default branch for {}/{}", owner, repo);
        Map<String, Object> result = restClient.get()
                .uri("/repositories/{workspace}/{repo}", owner, repo)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (result != null && result.get("mainbranch") instanceof Map<?, ?> mainbranch) {
            return (String) mainbranch.get("name");
        }
        return "main";
    }

    @Override
    public List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref) {
        log.info("Fetching repository tree for {}/{} at ref={}", owner, repo, ref);
        BitbucketTreeEntry.Page page = restClient.get()
                .uri("/repositories/{workspace}/{repo}/src/{ref}/?max_depth=100&pagelen=100",
                        owner, repo, ref)
                .retrieve()
                .body(BitbucketTreeEntry.Page.class);
        if (page == null || page.getValues() == null) {
            return List.of();
        }
        return page.getValues().stream().map(BitbucketTreeEntry::toRepositoryTreeEntry).toList();
    }

    @Override
    public String getFileContent(String owner, String repo, String path, String ref) {
        log.info("Fetching file content for {}/{}/{} at ref={}", owner, repo, path, ref);
        // Build URI manually to avoid Spring encoding slashes in the file path.
        String content = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/repositories/{workspace}/{repo}/src/{ref}/")
                        .path(path)
                        .build(owner, repo, ref))
                .header("Accept", "text/plain")
                .retrieve()
                .body(String.class);
        return content != null ? content : "";
    }



    @Override
    public Long createPullRequest(String owner, String repo, String title, String body,
                                  String head, String base) {
        log.info("Creating pull request '{}' in {}/{} from {} to {}", title, owner, repo, head, base);
        Map<String, Object> result = restClient.post()
                .uri("/repositories/{workspace}/{repo}/pullrequests", owner, repo)
                .body(Map.of(
                        "title", title,
                        "description", body != null ? body : "",
                        "source", Map.of("branch", Map.of("name", head)),
                        "destination", Map.of("branch", Map.of("name", base)),
                        "close_source_branch", true
                ))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        Long prId = null;
        if (result != null && result.containsKey("id")) {
            prId = ((Number) result.get("id")).longValue();
        }
        log.info("Pull request created: #{}", prId);
        return prId;
    }

    // ---- Internal helpers ----

    // ---- CI workflow operations (M6) ----

    @Override
    public String dispatchWorkflow(WorkflowDispatchRequest request) {
        log.info("Triggering Bitbucket Pipelines custom pipeline '{}' on branch {} for {}/{}",
                request.workflowRef(), request.gitRef(), request.owner(), request.repo());

        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("target", Map.of(
                "type", "pipeline_ref_target",
                "ref_type", "branch",
                "ref_name", request.gitRef(),
                "selector", Map.of("type", "custom", "pattern", request.workflowRef())
        ));
        if (!request.inputs().isEmpty()) {
            List<Map<String, Object>> variables = new ArrayList<>();
            request.inputs().forEach((k, v) -> variables.add(Map.of(
                    "key", k, "value", v, "secured", false
            )));
            body.put("variables", variables);
        }
        Map<String, Object> response = restClient.post()
                .uri("/repositories/{owner}/{repo}/pipelines/", request.owner(), request.repo())
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (response == null) {
            throw new IllegalStateException(
                    "Bitbucket Pipelines accepted the trigger but returned no body for " + request.owner() + "/" + request.repo());
        }
        Object uuid = response.get("uuid");
        if (uuid == null) {
            throw new IllegalStateException(
                    "Bitbucket Pipelines accepted the trigger but returned no uuid for " + request.owner() + "/" + request.repo());
        }
        return uuid.toString();
    }

    @Override
    public WorkflowRunStatus getWorkflowRun(String owner, String repo, String runId) {
        try {
            Map<String, Object> pipeline = restClient.get()
                    .uri("/repositories/{owner}/{repo}/pipelines/{uuid}", owner, repo, runId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (pipeline == null) return WorkflowRunStatus.NOT_FOUND;
            Object stateObj = pipeline.get("state");
            String name = null;
            String resultName = null;
            if (stateObj instanceof Map<?, ?> state) {
                Object nameVal = state.get("name");
                if (nameVal != null) name = nameVal.toString();
                Object result = state.get("result");
                if (result instanceof Map<?, ?> resultMap && resultMap.get("name") != null) {
                    resultName = resultMap.get("name").toString();
                }
            }
            return mapBitbucketStatus(name, resultName);
        } catch (HttpClientErrorException.NotFound e) {
            return WorkflowRunStatus.NOT_FOUND;
        }
    }

    public static WorkflowRunStatus mapBitbucketStatus(String state, String result) {
        if (state == null) return WorkflowRunStatus.NOT_FOUND;
        return switch (state) {
            case "PENDING" -> WorkflowRunStatus.QUEUED;
            case "IN_PROGRESS", "HALTED", "BUILDING" -> WorkflowRunStatus.IN_PROGRESS;
            case "COMPLETED" -> "SUCCESSFUL".equalsIgnoreCase(result)
                    ? WorkflowRunStatus.COMPLETED_SUCCESS
                    : WorkflowRunStatus.COMPLETED_FAILURE;
            default -> WorkflowRunStatus.IN_PROGRESS;
        };
    }

    // ---- Request DTOs ----

    record CreateComment(BitbucketContent content, BitbucketInline inline) {}
}
