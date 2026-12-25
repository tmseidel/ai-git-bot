package org.remus.giteabot.repository.gitlab;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.repository.ArtifactCommentRenderer;
import org.remus.giteabot.repository.ArtifactUploadSupport;
import org.remus.giteabot.repository.PullRequestHeads;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.gitlab.model.GitLabCommit;
import org.remus.giteabot.repository.gitlab.model.GitLabIssue;
import org.remus.giteabot.repository.gitlab.model.GitLabNote;
import org.remus.giteabot.repository.gitlab.model.GitLabReview;
import org.remus.giteabot.repository.gitlab.model.GitLabReviewComment;
import org.remus.giteabot.repository.gitlab.model.GitLabTreeEntry;
import org.remus.giteabot.repository.gitlab.model.GitLabUserPublic;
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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * GitLab-specific implementation of {@link RepositoryApiClient}.
 * Provides all repository operations against a GitLab server using the GitLab REST API v4.
 */
@Slf4j
public class GitLabApiClient implements RepositoryApiClient {

    private static final String MERGE_PATH = "/api/v4/projects/{projectPath}/merge_requests/{iid}";
    private static final String SOURCE_BRANCH = "source_branch";
    private static final int PAGE_SIZE = 100;
    private static final String DISCUSSION_PATH = "/api/v4/projects/{projectPath}/merge_requests/{iid}/discussions";
    private final RestClient gitlabRestClient;

    /**
     * Creates a GitLabApiClient with the given RestClient.
     *
     * @param restClient  pre-configured RestClient pointing at the GitLab API base URL
     */
    public GitLabApiClient(RestClient restClient) {
        this.gitlabRestClient = restClient;
    }

    @Override
    public RepositoryUser getAuthenticatedUser(String owner) {
        return gitlabRestClient.get().uri("/api/v4/user")
                .retrieve().body(GitLabUserPublic.class).toGitUser();
    }

    @Override
    public boolean requiresAuthoritativePullRequestHead() {
        return true;
    }

    @Override
    public String getPullRequestHeadRef(Long pullNumber) {
        return "refs/merge-requests/" + pullNumber + "/head";
    }

    /**
     * Resolves the head from {@code GET /projects/:id/merge_requests/:iid}.
     * Unlike Gitea and GitHub, whose pull request payload nests the head
     * repository, a merge request names its source branch and commit but only
     * the <em>id</em> of the source project — the cloneable path comes from a
     * second lookup, and a forked merge request is exactly the case that has a
     * different one.
     */
    @Override
    public PullRequestHead getPullRequestHead(String owner, String repo, Long pullNumber,
                                              String expectedBranch) {
        String projectPath = encodeProjectPath(owner, repo);
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH, projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (mr == null) {
            throw new IllegalStateException("GitLab did not return merge request !" + pullNumber);
        }
        String branch = PullRequestHeads.requiredString((String) mr.get(SOURCE_BRANCH),
                "GitLab merge request source branch is missing");
        String expected = PullRequestHeads.normalizeBranch(expectedBranch);
        String actual = PullRequestHeads.normalizeBranch(branch);
        if (expected == null || !Objects.equals(actual, expected)) {
            throw new IllegalStateException("GitLab merge request source branch '" + actual
                    + "' does not match expected branch '" + expected + "'");
        }
        String sourcePath = sourceProjectPath(mr, projectPath, pullNumber);
        int separator = sourcePath.lastIndexOf('/');
        if (separator <= 0 || separator == sourcePath.length() - 1) {
            throw new IllegalStateException("GitLab source project path '" + sourcePath
                    + "' is not a namespace/project path");
        }
        return new PullRequestHead(sourcePath.substring(0, separator),
                sourcePath.substring(separator + 1), actual,
                PullRequestHeads.nonBlank((String) mr.get("sha")));
    }

    /**
     * Returns the {@code path_with_namespace} of the merge request's source
     * project.
     *
     * <p>Identical source and target ids mean the merge request does not come
     * from a fork, and the target path <em>is</em> the source path. Every other
     * case is looked up, and an unresolved lookup fails instead of reporting the
     * target: the caller treats the result as the repository that owns the head
     * branch, so answering "target" would make a fork look like a
     * same-repository pull request — a {@code PUSH_BACK} workspace would then
     * commit to a target branch that merely shares the contributor's branch
     * name, and the fork guards of {@code OFFER_AS_PR} would be skipped.</p>
     */
    private String sourceProjectPath(Map<String, Object> mr, String targetProjectPath,
                                     Long pullNumber) {
        if (!(mr.get("source_project_id") instanceof Number sourceId)) {
            throw new IllegalStateException("GitLab merge request !" + pullNumber
                    + " did not report a source project id");
        }
        if (mr.get("target_project_id") instanceof Number targetId
                && targetId.longValue() == sourceId.longValue()) {
            return targetProjectPath;
        }
        Map<String, Object> project = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectId}", sourceId.longValue())
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        Object path = project == null ? null : project.get("path_with_namespace");
        if (!(path instanceof String resolved) || resolved.isBlank()) {
            throw new IllegalStateException("GitLab did not report the project path of source "
                    + "project " + sourceId.longValue() + " of merge request !" + pullNumber);
        }
        return resolved;
    }

    /** Reads merge request metadata and, for an open request, its live source commit. */
    @Override
    public Optional<PullRequestDetails> getPullRequestDetails(String owner, String repo, Long pullNumber) {
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH, encodeProjectPath(owner, repo), pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (mr == null) {
            return Optional.empty();
        }
        PullRequestState state = switch (stringOrNull(mr.get("state"))) {
            case "opened" -> PullRequestState.OPEN;
            case "closed" -> PullRequestState.CLOSED_WITHOUT_MERGE;
            case "merged" -> PullRequestState.MERGED;
            case null, default -> null;
        };
        String sourceBranch = PullRequestHeads.nonBlank(stringOrNull(mr.get(SOURCE_BRANCH)));
        // The MR's sha and diff_refs can lag the live branch tips.
        String headSha = state == PullRequestState.OPEN
                ? readSourceBranchSha(mr.get("source_project_id"), sourceBranch)
                : null;
        return Optional.of(new PullRequestDetails(
                stringOrNull(mr.get("title")), stringOrNull(mr.get("description")), state,
                sourceBranch, headSha, stringOrNull(mr.get("target_branch")), null));
    }

    private String readSourceBranchSha(Object sourceProjectId, String sourceBranch) {
        if (sourceBranch == null || RepositoryApiClient.positiveIntegral(sourceProjectId) == null) {
            return null;
        }
        Map<String, Object> branch = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectId}/repository/branches/{branch}", sourceProjectId, sourceBranch)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return branch != null && branch.get("commit") instanceof Map<?, ?> commit
                ? PullRequestHeads.nonBlank(stringOrNull(commit.get("id")))
                : null;
    }

    private static String stringOrNull(Object value) {
        return value instanceof String text ? text : null;
    }

    @Override
    public boolean isPullRequestOpen(String owner, String repo, Long pullNumber) {
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH,
                        encodeProjectPath(owner, repo), pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        // The transitional "locked" state deliberately denies workflow writes;
        // this does not mean the MR is closed. Only "opened" permits a write.
        return mr != null && "opened".equals(mr.get("state"));
    }

    @Override
    public String getPullRequestDiff(String owner, String repo, Long pullNumber) {
        log.info("Fetching diff for MR !{} in {}/{}", pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);

        // Fetch the MR to get source and target branch
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH, projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (mr == null) {
            return "";
        }

        String targetBranch = (String) mr.get("target_branch");
        String sourceBranch = (String) mr.get(SOURCE_BRANCH);

        // Get the compare diff between the branches
        Map<String, Object> compare = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}/repository/compare?from={from}&to={to}",
                        projectPath, targetBranch, sourceBranch)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (compare == null || !compare.containsKey("diffs")) {
            return "";
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diffs = (List<Map<String, Object>>) compare.get("diffs");
        return buildUnifiedDiff(diffs);
    }

    @Override
    public void postReviewComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting note on MR !{} in {}/{}", pullNumber, owner, repo);
        postPullRequestComment(owner, repo, pullNumber, body);
        log.info("Note posted successfully");
    }

    @Override
    public void postReviewAction(String owner, String repo, Long pullNumber, PostReviewAction action) {
        if (action == null || action == PostReviewAction.NONE) {
            return;
        }
        if (action == PostReviewAction.APPROVE) {
            log.info("Approving MR !{} in {}/{}", pullNumber, owner, repo);
            String projectPath = encodeProjectPath(owner, repo);
            gitlabRestClient.post()
                    .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/approve", projectPath, pullNumber)
                    .retrieve()
                    .toBodilessEntity();
        } else if (action == PostReviewAction.REQUEST_CHANGES) {
            // GitLab's REST API has no request-changes endpoint; a note holding only the
            // /request_changes quick action sets the reviewer state and posts no comment. GitLab
            // applies it only while the bot is a reviewer of the merge request.
            log.info("Requesting changes on MR !{} in {}/{}", pullNumber, owner, repo);
            String projectPath = encodeProjectPath(owner, repo);
            Map<?, ?> response = gitlabRestClient.post()
                    .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/notes", projectPath, pullNumber)
                    .body(Map.of("body", "/request_changes"))
                    .retrieve()
                    .body(Map.class);
            log.info("GitLab answered the change request on MR !{} in {}/{}: {}", pullNumber, owner, repo,
                    response == null ? null : response.get("summary"));
        }
    }

    @Override
    public CommentId postPullRequestComment(String owner, String repo, Long pullNumber, String body) {
        log.info("Posting merge request note on MR !{} in {}/{}", pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        Map<?, ?> response = gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/notes", projectPath, pullNumber)
                .body(Map.of("body", body)).retrieve().body(Map.class);
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updatePullRequestComment(String owner, String repo, Long pullNumber, CommentId commentId, String body) {
        String projectPath = encodeProjectPath(owner, repo);
        gitlabRestClient.put()
                .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/notes/{note_id}",
                        projectPath, pullNumber, commentId)
                .body(Map.of("body", body)).retrieve().toBodilessEntity();
    }

    /**
     * Uploads the artifact to the GitLab project's uploads bucket
     * ({@code POST /api/v4/projects/:id/uploads}) and posts a comment that
     * links to it, instead of inlining the raw bytes as a Markdown comment.
     *
     * <p>Small payloads that the shared {@link ArtifactCommentRenderer} can
     * inline as an image data-URI or a fenced code block still use that
     * representation (better reviewer UX than a download link). Only the
     * {@link ArtifactCommentRenderer.RenderMode#SUMMARY_ONLY} fallback —
     * i.e. large or binary non-image artifacts — is replaced with a native
     * upload. Upload failures degrade silently back to the renderer
     * summary comment so an outage in the uploads endpoint never breaks
     * the {@code E2ETestWorkflow}.</p>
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
            String uploadMarkdown = uploadProjectArtifact(owner, repo, fileName, contentType, payload);
            int byteLen = payload == null ? 0 : payload.length;
            postPullRequestComment(owner, repo, pullNumber,
                    ArtifactUploadSupport.buildLinkComment(fileName, byteLen, uploadMarkdown));
        } catch (RuntimeException e) {
            log.warn("GitLab native artifact upload for MR !{} in {}/{} failed: {} — falling back to summary comment",
                    pullNumber, owner, repo, e.toString());
            postPullRequestComment(owner, repo, pullNumber, rendered.markdown());
        }
    }

    /**
     * Calls the GitLab project-uploads endpoint and returns the ready-to-embed
     * Markdown link from the response. Visible for tests.
     */
    String uploadProjectArtifact(String owner, String repo, String fileName,
                                 String contentType, byte[] payload) {
        String projectPath = encodeProjectPath(owner, repo);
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
        HttpEntity<ByteArrayResource> filePart =
                new HttpEntity<>(fileResource, fileHeaders);

        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", filePart);

        Map<String, Object> response = gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/uploads", projectPath)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (response == null) {
            throw new IllegalStateException("GitLab uploads endpoint returned empty body");
        }
        Object markdown = response.get("markdown");
        if (markdown instanceof String md && !md.isBlank()) {
            return md;
        }
        Object url = response.get("url");
        if (url instanceof String u && !u.isBlank()) {
            return ArtifactUploadSupport.linkMarkdown(safeName, u);
        }
        throw new IllegalStateException("GitLab uploads response missing both 'markdown' and 'url' fields");
    }

    @Override
    public CommentId postIssueComment(String owner, String repo, Long issueNumber, String body) {
        log.info("Posting note on issue #{} in {}/{}", issueNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        Map<?, ?> response = gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/issues/{iid}/notes", projectPath, issueNumber)
                .body(Map.of("body", body))
                .retrieve()
                .body(Map.class);
        log.info("Note posted successfully");
        return RepositoryApiClient.commentId(response);
    }

    @Override
    public void updateIssueComment(String owner, String repo, Long issueNumber, CommentId commentId, String body) {
        String projectPath = encodeProjectPath(owner, repo);
        gitlabRestClient.put()
                .uri("/api/v4/projects/{projectPath}/issues/{iid}/notes/{note_id}",
                        projectPath, issueNumber, commentId)
                .body(Map.of("body", body)).retrieve().toBodilessEntity();
    }

    @Override
    public List<IssueComment> getIssueComments(String owner, String repo, Long issueNumber) {
        log.info("Fetching notes for issue #{} in {}/{}", issueNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        List<GitLabNote> notes = gitlabRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v4/projects/{projectPath}/issues/{iid}/notes")
                        .queryParam("per_page", 50)
                        .build(projectPath, issueNumber))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return notes != null ? notes.stream().map(GitLabNote::toIssueComment).toList() : List.of();
    }

    @Override
    public void addReaction(String owner, String repo, CommentId commentId, String reaction) {
        // GitLab's award emoji API requires the merge request IID in addition to the note ID,
        // but the RepositoryApiClient interface only provides the comment/note ID.
        // This is a known limitation — reactions are best-effort and non-critical.
        log.debug("Skipping reaction '{}' on note #{} in {}/{}: GitLab requires MR IID which is not available",
                reaction, commentId, owner, repo);
    }

    @Override
    public void addPullRequestReaction(String owner, String repo, Long pullNumber, String reaction) {
        log.info("Adding '{}' award emoji to MR !{} in {}/{}", reaction, pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/award_emoji",
                        projectPath, pullNumber)
                .body(Map.of("name", reaction))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void addIssueReaction(String owner, String repo, Long issueNumber, String reaction) {
        log.info("Adding '{}' award emoji to issue #{} in {}/{}", reaction, issueNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/issues/{iid}/award_emoji",
                        projectPath, issueNumber)
                .body(Map.of("name", reaction))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void postInlineReviewComment(String owner, String repo, Long pullNumber,
                                        String filePath, int line, String body) {
        log.info("Posting inline note on MR !{} in {}/{} at {}:{}", pullNumber, owner, repo, filePath, line);
        String projectPath = encodeProjectPath(owner, repo);

        // Fetch the MR to get the diff refs needed for position
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH, projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (mr == null) {
            log.warn("Could not fetch MR !{} to create inline comment", pullNumber);
            return;
        }

        postDiscussion(projectPath, pullNumber, mr, filePath, filePath, null, line, body);
        log.info("Inline note posted successfully");
    }

    @Override
    public boolean supportsInlineSuggestions() {
        return true;
    }

    @Override
    public void postInlineComment(String owner, String repo, Long pullNumber, InlineComment comment) {
        log.info("Posting inline comment on MR !{} in {}/{} at {}:{}", pullNumber, owner, repo,
                comment.path(), comment.endLine());
        String projectPath = encodeProjectPath(owner, repo);
        Map<String, Object> mr = gitlabRestClient.get()
                .uri(MERGE_PATH, projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (mr == null) {
            throw new IllegalStateException("Could not fetch MR !" + pullNumber + " to comment on its lines");
        }
        // The offsets count from the commented line, which is the last one of the range.
        String infoString = "suggestion:-" + (comment.endLine() - comment.startLine()) + "+0";
        postDiscussion(projectPath, pullNumber, mr, comment.oldPath(), comment.path(),
                comment.oldEndLine(), comment.wholeFile() ? null : comment.endLine(), comment.body(infoString));
    }

    /**
     * Opens a discussion on a line of the new version, or on the whole file.
     *
     * @param mr      the merge request, for the diff refs the position needs
     * @param oldLine the same line in the old version; GitLab requires it for an unchanged line and
     *                refuses it for an added one, so {@code null} says the line was added
     * @param newLine the line, or {@code null} for the whole file
     */
    private void postDiscussion(String projectPath, Long pullNumber, Map<String, Object> mr, String oldPath,
                                String newPath, Integer oldLine, Integer newLine, String body) {
        @SuppressWarnings("unchecked")
        Map<String, Object> diffRefs = (Map<String, Object>) mr.get("diff_refs");
        String baseSha = diffRefs != null ? (String) diffRefs.get("base_sha") : null;
        String headSha = diffRefs != null ? (String) diffRefs.get("head_sha") : null;
        String startSha = diffRefs != null ? (String) diffRefs.get("start_sha") : null;

        Map<String, Object> position = new LinkedHashMap<>();
        position.put("position_type", newLine == null ? "file" : "text");
        position.put("base_sha", baseSha);
        position.put("head_sha", headSha);
        position.put("start_sha", startSha);
        position.put("new_path", newPath);
        position.put("old_path", oldPath);
        if (newLine != null) {
            position.put("new_line", newLine);
            if (oldLine != null) {
                position.put("old_line", oldLine);
            }
        }

        Map<String, Object> discussion = new LinkedHashMap<>();
        discussion.put("body", body);
        discussion.put("position", position);

        gitlabRestClient.post()
                .uri(DISCUSSION_PATH,
                        projectPath, pullNumber)
                .body(discussion)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<String> findOpenInlineThreads(String owner, String repo, Long pullNumber,
                                              Predicate<String> firstComment) {
        String projectPath = encodeProjectPath(owner, repo);
        List<String> threads = new ArrayList<>();
        List<Discussion> discussions;
        int page = 1;
        do {
            discussions = gitlabRestClient.get()
                    .uri(DISCUSSION_PATH + "?per_page={size}&page={page}", projectPath, pullNumber, PAGE_SIZE, page++)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (discussions == null) {
                break;
            }
            discussions.stream()
                    .filter(discussion -> discussion.isOpen() && firstComment.test(discussion.notes().getFirst().body()))
                    .map(Discussion::id)
                    .forEach(threads::add);
        } while (discussions.size() == PAGE_SIZE);
        return threads;
    }

    @Override
    public void resolveInlineThread(String owner, String repo, Long pullNumber, String threadId) {
        gitlabRestClient.put()
                .uri(DISCUSSION_PATH + "/{discussionId}", encodeProjectPath(owner, repo), pullNumber, threadId)
                .body(Map.of("resolved", true))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public List<Review> getReviews(String owner, String repo, Long pullNumber) {
        log.info("Fetching discussions for MR !{} in {}/{}", pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        List<GitLabReview> discussions = gitlabRestClient.get()
                .uri(DISCUSSION_PATH,
                        projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return discussions != null ? List.copyOf(discussions) : List.of();
    }

    @Override
    public List<ReviewComment> getReviewComments(String owner, String repo, Long pullNumber,
                                                 Long reviewId) {
        log.info("Fetching notes for discussion on MR !{} in {}/{}", pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);

        // In GitLab, we get all discussions and find the one containing the note with reviewId
        List<GitLabReview> discussions = gitlabRestClient.get()
                .uri(DISCUSSION_PATH,
                        projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        if (discussions == null) {
            return List.of();
        }

        // Find the discussion thread containing the note with the matching ID
        for (GitLabReview discussion : discussions) {
            if (discussion.getNotes() != null) {
                for (GitLabReview.GitLabNote note : discussion.getNotes()) {
                    if (reviewId.equals(note.getId())) {
                        return discussion.getNotes().stream()
                                .map(this::toReviewComment)
                                .toList();
                    }
                }
            }
        }
        return List.of();
    }

    // ---- PR context enrichment ----

    @Override
    public List<PullRequestCommit> getPullRequestCommits(String owner, String repo, Long pullNumber) {
        log.info("Fetching commits for MR !{} in {}/{}", pullNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        List<GitLabCommit> commits = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}/merge_requests/{iid}/commits",
                        projectPath, pullNumber)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return commits != null
                ? commits.stream().map(GitLabCommit::toPullRequestCommit).toList()
                : List.of();
    }

    @Override
    public Optional<IssueDetails> getIssueDetails(String owner, String repo, Long issueNumber) {
        log.info("Fetching issue #{} in {}/{}", issueNumber, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        GitLabIssue issue = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}/issues/{issue_iid}",
                        projectPath, issueNumber)
                .retrieve()
                .body(GitLabIssue.class);
        return Optional.ofNullable(issue).map(GitLabIssue::toIssueDetails);
    }

    @Override
    public List<IssueDetails> searchIssues(String owner, String repo, String query) {
        log.info("Searching issues in {}/{} for '{}'", owner, repo, query);
        String projectPath = encodeProjectPath(owner, repo);
        List<GitLabIssue> issues = gitlabRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v4/projects/{projectPath}/issues")
                        .queryParam("search", query)
                        .queryParam("scope", "all")
                        .build(Map.of("projectPath", projectPath)))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return issues != null ? issues.stream().map(GitLabIssue::toIssueDetails).toList() : List.of();
    }

    @Override
    public Long createIssue(String owner, String repo, String title, String body) {
        log.info("Creating issue '{}' in {}/{}", title, owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        Map<String, Object> result = gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/issues", projectPath)
                .body(Map.of("title", title, "description", body))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (result != null && result.get("iid") instanceof Number iid) {
            return iid.longValue();
        }
        return null;
    }

    @Override
    public void assignIssue(String owner, String repo, Long issueNumber, String assignee) {
        log.info("Assigning issue #{} in {}/{} to '{}'", issueNumber, owner, repo, assignee);
        // GitLab assigns by numeric user id, so resolve the username first.
        List<Map<String, Object>> users = gitlabRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v4/users")
                        .queryParam("username", assignee)
                        .build())
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        Long userId = users != null
                ? users.stream()
                        .filter(u -> assignee.equalsIgnoreCase(String.valueOf(u.get("username"))))
                        .map(u -> u.get("id"))
                        .filter(Number.class::isInstance)
                        .map(Number.class::cast)
                        .map(Number::longValue)
                        .findFirst()
                        .orElse(null)
                : null;
        if (userId == null) {
            throw new IllegalArgumentException("Unknown GitLab user '" + assignee + "'");
        }
        String projectPath = encodeProjectPath(owner, repo);
        gitlabRestClient.put()
                .uri("/api/v4/projects/{projectPath}/issues/{issue_iid}", projectPath, issueNumber)
                .body(Map.of("assignee_ids", List.of(userId)))
                .retrieve()
                .toBodilessEntity();
        log.info("Issue #{} assigned to '{}'", issueNumber, assignee);
    }

    // ---- Repository operations ----

    @Override
    public String getDefaultBranch(String owner, String repo) {
        log.info("Fetching default branch for {}/{}", owner, repo);
        String projectPath = encodeProjectPath(owner, repo);
        Map<String, Object> project = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}", projectPath)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (project != null && project.containsKey("default_branch")) {
            return (String) project.get("default_branch");
        }
        return "main";
    }

    @Override
    public List<RepositoryTreeEntry> getRepositoryTree(String owner, String repo, String ref) {
        log.info("Fetching repository tree for {}/{} at ref={}", owner, repo, ref);
        String projectPath = encodeProjectPath(owner, repo);
        List<GitLabTreeEntry> tree = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}/repository/tree?recursive=true&ref={ref}&per_page=100",
                        projectPath, ref)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (tree == null) {
            return List.of();
        }
        return tree.stream().map(GitLabTreeEntry::toRepositoryTreeEntry).toList();
    }

    @Override
    public String getFileContent(String owner, String repo, String path, String ref) {
        log.info("Fetching file content for {}/{}/{} at ref={}", owner, repo, path, ref);
        String projectPath = encodeProjectPath(owner, repo);
        // Use the raw endpoint to get full file content without base64 encoding or size limits.
        // GitLab expects URL-encoded file paths, which Spring's URI template expansion handles.
        String content = gitlabRestClient.get()
                .uri("/api/v4/projects/{projectPath}/repository/files/{filePath}/raw?ref={ref}",
                        projectPath, path, ref)
                .retrieve()
                .body(String.class);
        return content != null ? content : "";
    }



    @Override
    public Long createPullRequest(String owner, String repo, String title, String body,
                                  String head, String base) {
        log.info("Creating merge request '{}' in {}/{} from {} to {}", title, owner, repo, head, base);
        String projectPath = encodeProjectPath(owner, repo);

        Map<String, Object> mrBody = new LinkedHashMap<>();
        mrBody.put(SOURCE_BRANCH, head);
        mrBody.put("target_branch", base);
        mrBody.put("title", title);
        mrBody.put("description", body);

        Map<String, Object> result = gitlabRestClient.post()
                .uri("/api/v4/projects/{projectPath}/merge_requests", projectPath)
                .body(mrBody)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        Long mrIid = null;
        if (result != null && result.containsKey("iid")) {
            mrIid = ((Number) result.get("iid")).longValue();
        }
        log.info("Merge request created: !{}", mrIid);
        return mrIid;
    }


    // ---- Internal helpers ----

    /**
     * Builds a project path (owner/repo) for use in GitLab API URL templates.
     * GitLab accepts URL-encoded project paths instead of separate owner/repo.
     * The actual URL-encoding is handled by Spring's RestClient URI template expansion,
     * so we must NOT pre-encode here to avoid double-encoding.
     */
    static String encodeProjectPath(String owner, String repo) {
        return owner + "/" + repo;
    }

    /**
     * Builds a unified diff string from GitLab's diff response format.
     */
    private String buildUnifiedDiff(List<Map<String, Object>> diffs) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> fileDiff : diffs) {
            String oldPath = (String) fileDiff.get("old_path");
            String newPath = (String) fileDiff.get("new_path");
            String diff = (String) fileDiff.get("diff");
            Boolean newFile = (Boolean) fileDiff.get("new_file");
            Boolean deletedFile = (Boolean) fileDiff.get("deleted_file");
            Boolean renamedFile = (Boolean) fileDiff.get("renamed_file");

            sb.append("diff --git a/").append(oldPath).append(" b/").append(newPath).append("\n");
            if (Boolean.TRUE.equals(newFile)) {
                sb.append("new file mode 100644\n");
            }
            if (Boolean.TRUE.equals(deletedFile)) {
                sb.append("deleted file mode 100644\n");
            }
            if (Boolean.TRUE.equals(renamedFile)) {
                sb.append("rename from ").append(oldPath).append("\n");
                sb.append("rename to ").append(newPath).append("\n");
            }
            sb.append("--- a/").append(oldPath).append("\n");
            sb.append("+++ b/").append(newPath).append("\n");
            if (diff != null) {
                sb.append(diff);
                if (!diff.endsWith("\n")) {
                    sb.append("\n");
                }
            }
        }
        return sb.toString();
    }


    /**
     * Converts a GitLab note to a ReviewComment.
     */
    private ReviewComment toReviewComment(GitLabReview.GitLabNote note) {
        GitLabReviewComment comment = new GitLabReviewComment();
        comment.setId(CommentId.NumericCommentId.of(note.getId()));
        comment.setBody(note.getBody());
        comment.setCreatedAt(note.getCreatedAt());
        comment.setAuthor(note.getAuthor());
        return comment;
    }

    // ---- CI workflow operations (M6) ----
    //
    // GitLab CI: the {workflowRef} field of {@link WorkflowDispatchRequest} is
    // the pipeline trigger token. The {owner}/{repo} pair gets URL-encoded
    // into a project path so the bot does not need to resolve numeric ids.

    @Override
    public String dispatchWorkflow(WorkflowDispatchRequest request) {
        String projectPath = encodeProject(request.owner(), request.repo());
        log.info("Triggering GitLab pipeline on ref {} for project {}", request.gitRef(), projectPath);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", request.workflowRef());
        form.add("ref", request.gitRef());
        request.inputs().forEach((k, v) -> form.add("variables[" + k + "]", v));

        Map<String, Object> response = gitlabRestClient.post()
                .uri("/api/v4/projects/{path}/trigger/pipeline", projectPath)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        if (response == null || response.get("id") == null) {
            throw new IllegalStateException(
                    "GitLab trigger pipeline returned no id for project " + projectPath);
        }
        Object id = response.get("id");
        return id instanceof Number n ? String.valueOf(n.longValue()) : id.toString();
    }

    @Override
    public WorkflowRunStatus getWorkflowRun(String owner, String repo, String runId) {
        String projectPath = encodeProject(owner, repo);
        try {
            Map<String, Object> pipeline = gitlabRestClient.get()
                    .uri("/api/v4/projects/{path}/pipelines/{id}", projectPath, runId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (pipeline == null) return WorkflowRunStatus.NOT_FOUND;
            String status = pipeline.get("status") == null ? null : String.valueOf(pipeline.get("status"));
            return mapGitLabStatus(status);
        } catch (HttpClientErrorException.NotFound e) {
            return WorkflowRunStatus.NOT_FOUND;
        }
    }

    @Override
    public Map<String, String> getWorkflowRunOutputs(String owner, String repo, String runId) {
        // GitLab exposes the trigger variables of a pipeline; the CI_ACTION
        // strategy uses these as the {preview_url} carrier when configured.
        String projectPath = encodeProject(owner, repo);
        try {
            List<Map<String, Object>> variables = gitlabRestClient.get()
                    .uri("/api/v4/projects/{path}/pipelines/{id}/variables", projectPath, runId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            if (variables == null || variables.isEmpty()) return Map.of();
            Map<String, String> result = new LinkedHashMap<>();
            for (Map<String, Object> variable : variables) {
                Object key = variable.get("key");
                Object value = variable.get("value");
                if (key != null && value != null) {
                    result.put(key.toString(), value.toString());
                }
            }
            return result;
        } catch (Exception e) {
            log.debug("Could not fetch GitLab pipeline variables for {}/{} id={}: {}",
                    owner, repo, runId, e.getMessage());
            return Map.of();
        }
    }

    private static String encodeProject(String owner, String repo) {
        return URLEncoder.encode(owner + "/" + repo, StandardCharsets.UTF_8);
    }

    public static WorkflowRunStatus mapGitLabStatus(String status) {
        if (status == null) return WorkflowRunStatus.NOT_FOUND;
        return switch (status) {
            case "created", "waiting_for_resource", "preparing", "pending", "scheduled", "manual" -> WorkflowRunStatus.QUEUED;
            case "running" -> WorkflowRunStatus.IN_PROGRESS;
            case "success" -> WorkflowRunStatus.COMPLETED_SUCCESS;
            case "failed", "canceled", "cancelled", "skipped" -> WorkflowRunStatus.COMPLETED_FAILURE;
            default -> WorkflowRunStatus.IN_PROGRESS;
        };
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Discussion(String id, List<DiscussionNote> notes) {

        boolean isOpen() {
            return notes != null && !notes.isEmpty() && notes.getFirst().body() != null
                    && Boolean.TRUE.equals(notes.getFirst().resolvable())
                    && !Boolean.TRUE.equals(notes.getFirst().resolved());
        }
    }

    /** GitLab leaves {@code resolved} out of a note that cannot be resolved. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record DiscussionNote(String body, Boolean resolvable, Boolean resolved) {}
}
