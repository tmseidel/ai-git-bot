package org.remus.giteabot.repository.gitlab;

import java.time.Instant;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.RepositoryUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.PullRequestState;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Unit tests for {@link GitLabApiClient} verifying that it correctly implements
 * {@link RepositoryApiClient} and exposes the expected base URL, clone URL, and token.
 */
class GitLabApiClientTest {

    private static final String NOTES =
            "https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/7/notes";
    private static final String APPROVE =
            "https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/7/approve";

    private static final String BASE_URL = "https://gitlab.example.com";

    private MockRestServiceServer server;
    private GitLabApiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GitLabApiClient(builder.build());
    }

    @Test
    void implementsRepositoryApiClient() {
        assertInstanceOf(RepositoryApiClient.class, new GitLabApiClient(null));
    }

    @Test
    void encodeProjectPath_buildsProjectPath() {
        assertEquals("owner/repo", GitLabApiClient.encodeProjectPath("owner", "repo"));
        assertEquals("my-org/my-project", GitLabApiClient.encodeProjectPath("my-org", "my-project"));
    }

    @Test
    void addPullRequestReaction_postsEyesToMergeRequestAwardEndpoint() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/42/award_emoji"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("eyes"))
                .andRespond(withSuccess());

        client.addPullRequestReaction("owner", "repo", 42L, "eyes");

        server.verify();
    }

    @Test
    void addIssueReaction_postsEyesToIssueAwardEndpoint() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues/12/award_emoji"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.name").value("eyes"))
                .andRespond(withSuccess());

        client.addIssueReaction("owner", "repo", 12L, "eyes");

        server.verify();
    }

    @Test
    void postReview_refusedApproval_keepsTheAlreadyPostedReviewWithoutPostingItAgain() {
        // GitLab answers 401 e.g. when the bot approves a merge request it already approved.
        server.expect(requestTo(NOTES))
                .andExpect(jsonPath("$.body").value("The findings"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(APPROVE))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE);

        server.verify();
    }

    @Test
    void postReview_uncertainApproval_isRethrown() {
        server.expect(requestTo(NOTES))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(APPROVE))
                .andRespond(withServerError());

        assertThrows(HttpServerErrorException.class,
                () -> client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE));

        server.verify();
    }

    @Test
    void postReviewActionRequestChanges_postsTheRequestChangesQuickAction() {
        // GitLab has no REST endpoint for it; the quick action sets the reviewer state.
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/7/notes"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("/request_changes"))
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body(
                        "{\"commands_changes\":{},\"summary\":[\"Changes requested to the current merge request.\"]}"));

        client.postReviewAction("owner", "repo", 7L, PostReviewAction.REQUEST_CHANGES);

        server.verify();
    }

    @Test
    void getRepositoryTree_mapsBlobAndTreeEntries() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/repository/tree"
                        + "?recursive=true&ref=main&per_page=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":"t1","name":"src","type":"tree","path":"src","mode":"040000"},
                         {"id":"b1","name":"App.java","type":"blob","path":"src/App.java","mode":"100644"}]
                        """, MediaType.APPLICATION_JSON));

        List<RepositoryTreeEntry> tree = client.getRepositoryTree("owner", "repo", "main");

        server.verify();
        assertEquals(List.of(
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY),
                new RepositoryTreeEntry("src/App.java", RepositoryTreeEntry.Type.FILE)), tree);
    }

    @Test
    void getPullRequestCommits_mapsIdAndMessage() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/7/commits"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":"abc1234567890","short_id":"abc1234","title":"Add feature",
                          "message":"Add feature\\n\\nDetails"}]
                        """, MediaType.APPLICATION_JSON));

        List<PullRequestCommit> commits = client.getPullRequestCommits("owner", "repo", 7L);

        server.verify();
        assertEquals(List.of(new PullRequestCommit("abc1234567890", "Add feature\n\nDetails")), commits);
    }

    @Test
    void searchIssues_returnsIssueList() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues?search=authentication%20bug&scope=all"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "[{\"id\":901,\"iid\":1,\"title\":\"Auth bug\",\"description\":\"Login fails\",\"state\":\"opened\","
                                + "\"web_url\":\"https://gitlab.example.com/owner/repo/-/issues/1\","
                                + "\"author\":{\"id\":5,\"username\":\"alice\",\"name\":\"Alice A.\"}}]",
                        MediaType.APPLICATION_JSON));

        List<IssueDetails> issues = client.searchIssues("owner", "repo", "authentication bug");

        server.verify();
        assertEquals(List.of(new IssueDetails(1L, "Auth bug", "Login fails", "opened",
                "https://gitlab.example.com/owner/repo/-/issues/1", new IssueAuthor("5", "alice", "Alice A."))), issues);
    }

    @Test
    void searchIssues_returnsEmptyListForEmptyResults() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues?search=&scope=all"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        List<IssueDetails> issues = client.searchIssues("owner", "repo", "");

        server.verify();
        assertTrue(issues.isEmpty());
    }

    @Test
    void getIssueComments_keepsGitLabsOrderAndMarksSystemNotes() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues/42/notes?per_page=50"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":201,"body":"First note","system":false,"created_at":"2026-11-01T10:00:00.000Z",
                          "author":{"id":5,"username":"alice","name":"Alice A."}},
                         {"id":202,"body":"changed the description","system":true,"created_at":"2026-11-01T11:00:00.000Z",
                          "author":{"id":5,"username":"alice","name":"Alice A."}}]
                        """, MediaType.APPLICATION_JSON));

        List<IssueComment> comments = client.getIssueComments("owner", "repo", 42L);

        server.verify();
        assertEquals(List.of(
                new IssueComment(new IssueAuthor("5", "alice", "Alice A."), "First note",
                        Instant.parse("2026-11-01T10:00:00Z")),
                new IssueComment(new IssueAuthor("5", "alice", "Alice A."), "changed the description",
                        Instant.parse("2026-11-01T11:00:00Z"), true)), comments);
    }

    @Test
    void createIssue_returnsIssueIid() {
        server.expect(requestTo(
                        "https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"iid\":42,\"title\":\"My Issue\",\"description\":\"Issue body\"}",
                        MediaType.APPLICATION_JSON));

        Long issueNumber = client.createIssue("owner", "repo", "My Issue", "Issue body");

        server.verify();
        assertEquals(42L, issueNumber);
    }

    @Test
    void assignIssue_resolvesUserThenUpdatesIssue() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/users?username=alice"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":7,\"username\":\"alice\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/issues/42"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.assignee_ids[0]").value(7))
                .andRespond(withSuccess("{\"iid\":42}", MediaType.APPLICATION_JSON));

        client.assignIssue("owner", "repo", 42L, "alice");

        server.verify();
    }

    @Test
    void assignIssue_unknownUserThrowsWithoutUpdatingIssue() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/users?username=ghost"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertThrows(IllegalArgumentException.class,
                () -> client.assignIssue("owner", "repo", 42L, "ghost"));

        server.verify();
    }

    @Test
    void requiresAuthoritativePullRequestHead_isEnabled() {
        assertTrue(new GitLabApiClient(null).requiresAuthoritativePullRequestHead());
    }

    @Test
    void getPullRequestHeadRef_isTheMergeRequestHeadRef() {
        // GitLab publishes the head commit under its own ref namespace; the
        // inherited refs/pull/<n>/head does not exist there.
        assertEquals("refs/merge-requests/7/head",
                new GitLabApiClient(null).getPullRequestHeadRef(7L));
    }

    @ParameterizedTest
    @CsvSource({
            "opened, OPEN, 12",
            "opened, OPEN, null",
            "opened, OPEN, 12.5",
            "closed, CLOSED_WITHOUT_MERGE, 12",
            "merged, MERGED, 12",
            "locked, , 12"
    })
    void getPullRequestDetails_mapsStateAndCurrentSourceCommit(
            String state, PullRequestState expectedState, String sourceProjectIdJson) {
        String sha = "a".repeat(40);
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fsub%2Fproject/merge_requests/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"title":"Fix login","description":"Details","state":"%s","sha":"%s",
                         "source_project_id":%s,"target_project_id":7,
                         "source_branch":"feature/login","target_branch":"develop",
                         "diff_refs":{"head_sha":"%s","start_sha":"%s"}}
                        """.formatted(state, "b".repeat(40), sourceProjectIdJson, "b".repeat(40), "c".repeat(40)),
                        MediaType.APPLICATION_JSON));
        boolean hasLiveHead = expectedState == PullRequestState.OPEN && sourceProjectIdJson.equals("12");
        if (hasLiveHead) {
            server.expect(requestTo("https://gitlab.example.com/api/v4/projects/12/repository/branches/feature%2Flogin"))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess("""
                            {"name":"feature/login","commit":{"id":"%s"}}
                            """.formatted(sha), MediaType.APPLICATION_JSON));
        }

        assertEquals(new PullRequestDetails("Fix login", "Details", expectedState,
                        "feature/login", hasLiveHead ? sha : null, "develop", null),
                client.getPullRequestDetails("group/sub", "project", 7L).orElseThrow());
        server.verify();
    }

    @Test
    void getPullRequestHead_resolvesForkedProjectPath() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/base%2Fproject/merge_requests/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/login","sha":"abc123",
                         "source_project_id":12,"target_project_id":7}
                        """, MediaType.APPLICATION_JSON));
        // The merge request only names the source project *id*; its cloneable path
        // is a second lookup — the endpoint that makes GitLab differ from Gitea/GitHub.
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/12"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"path_with_namespace\":\"contributor/project\"}",
                        MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("base", "project", 7L, "feature/login");

        assertEquals("contributor", head.owner());
        assertEquals("project", head.repository());
        assertEquals("feature/login", head.branch());
        assertEquals("abc123", head.sha());
        server.verify();
    }

    @Test
    void getPullRequestHead_splitsNestedNamespaceOfForkedProject() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fproject/merge_requests/7"))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/login","sha":"abc123",
                         "source_project_id":12,"target_project_id":7}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/12"))
                .andRespond(withSuccess("{\"path_with_namespace\":\"contributor/sub/project\"}",
                        MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("group", "project", 7L, "feature/login");

        assertEquals("contributor/sub", head.owner());
        assertEquals("project", head.repository());
        server.verify();
    }

    @Test
    void getPullRequestHead_sameProjectSkipsTheExtraProjectLookup() {
        // Identical source and target ids: no fork, so no second request. The
        // single expectation makes MockRestServiceServer fail on any extra call.
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fproject/merge_requests/7"))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/login","sha":"abc123",
                         "source_project_id":7,"target_project_id":7}
                        """, MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("group", "project", 7L, "feature/login");

        assertEquals("group", head.owner());
        assertEquals("project", head.repository());
        server.verify();
    }

    @Test
    void getPullRequestHead_rejectsBranchMismatch() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fproject/merge_requests/7"))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/source","sha":"abc123",
                         "source_project_id":7,"target_project_id":7}
                        """, MediaType.APPLICATION_JSON));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("group", "project", 7L, "main"));

        assertTrue(error.getMessage().contains("does not match"));
        server.verify();
    }

    @Test
    void getPullRequestHead_failsWhenTheSourceProjectPathIsMissing() {
        // Different source and target ids, so this is a fork — but the project
        // lookup answers without a path. Reporting the target instead would make
        // WorkspaceService believe this is a same-repository MR.
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fproject/merge_requests/7"))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/login","sha":"abc123",
                         "source_project_id":12,"target_project_id":7}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/12"))
                .andRespond(withSuccess("{\"id\":12}", MediaType.APPLICATION_JSON));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("group", "project", 7L, "feature/login"));

        assertTrue(error.getMessage().contains("did not report the project path"));
        server.verify();
    }

    @Test
    void getPullRequestHead_failsWithoutASourceProjectId() {
        // Without the source project id the head repository cannot be named at all;
        // assuming the target would hide a possible fork.
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/group%2Fproject/merge_requests/7"))
                .andRespond(withSuccess("""
                        {"source_branch":"feature/login","sha":"abc123","target_project_id":7}
                        """, MediaType.APPLICATION_JSON));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("group", "project", 7L, "feature/login"));

        assertTrue(error.getMessage().contains("did not report a source project id"));
        server.verify();
    }

    @Test
    void getAuthenticatedUser_prefersCommitEmail() {
        server.expect(requestTo(BASE_URL + "/api/v4/user"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":7,\"username\":\"ai_bot\",\"name\":\"AI Bot\","
                        + "\"email\":\"private@example.com\",\"commit_email\":\"commits@example.com\"}",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals(new RepositoryUser("7", "ai_bot", "AI Bot", "commits@example.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_keepsTheProfilePageAsThePublicWebAddress() {
        server.expect(requestTo(BASE_URL + "/api/v4/user"))
                .andRespond(withSuccess("{\"id\":7,\"username\":\"ai_bot\",\"name\":\"AI Bot\","
                        + "\"commit_email\":\"commits@example.com\","
                        + "\"web_url\":\"https://gitlab.example.com/ai_bot\"}", MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("https://gitlab.example.com/ai_bot", user.webUrl());
        server.verify();
    }

    // ---- attachPullRequestArtifact: native upload through /uploads ----

    @Test
    void attachPullRequestArtifact_inlineableText_doesNotCallUploadsEndpoint() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/9/notes"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(allOf(
                        containsString("**run.log**"),
                        containsString("hello world"),
                        containsString("```"))))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact(
                "owner", "repo", 9L,
                "run.log", "text/plain",
                "hello world\n".getBytes(StandardCharsets.UTF_8));

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_largeBinary_uploadsAndLinks() {
        // 1) Multipart upload
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/uploads"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andRespond(withSuccess(
                        "{\"alt\":\"trace.zip\",\"url\":\"/uploads/HASH/trace.zip\","
                                + "\"markdown\":\"[trace.zip](/uploads/HASH/trace.zip)\"}",
                        MediaType.APPLICATION_JSON));

        // 2) Comment with the returned markdown
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/9/notes"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(allOf(
                        containsString("**trace.zip**"),
                        containsString("[trace.zip](/uploads/HASH/trace.zip)"))))
                .andRespond(withSuccess());

        byte[] payload = new byte[64 * 1024];  // 64 KiB binary, beyond the inline image cap
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i & 0xFF);
        client.attachPullRequestArtifact("owner", "repo", 9L, "trace.zip", "application/zip", payload);

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_uploadFailure_fallsBackToSummaryComment() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/uploads"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/9/notes"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(containsString("SHA-256:")))
                .andRespond(withSuccess());

        byte[] payload = new byte[64 * 1024];
        client.attachPullRequestArtifact("owner", "repo", 9L, "trace.zip", "application/zip", payload);

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_unknownContentType_doesNotThrow() {
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/uploads"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"markdown\":\"[x.bin](/uploads/AAA/x.bin)\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://gitlab.example.com/api/v4/projects/owner%2Frepo/merge_requests/1/notes"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess());

        byte[] payload = new byte[80 * 1024];
        client.attachPullRequestArtifact("owner", "repo", 1L, "x.bin", "!not-a-mime!", payload);

        server.verify();
    }
}
