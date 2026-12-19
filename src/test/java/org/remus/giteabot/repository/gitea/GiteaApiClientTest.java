package org.remus.giteabot.repository.gitea;

import java.time.Instant;
import java.util.Optional;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.RepositoryUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.PullRequestState;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.ReviewComment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.HttpClientErrorException;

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
 * Unit tests for {@link GiteaApiClient}.
 */
class GiteaApiClientTest {

    private static final String BASE_URL = "https://gitea.example.com";

    private MockRestServiceServer server;
    private GiteaApiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GiteaApiClient(builder.build());
    }

    @Test
    void implementsRepositoryApiClient() {
        assertInstanceOf(RepositoryApiClient.class, new GiteaApiClient(null));
    }

    @Test
    void managedSsh_detectsEndpointAndRegistersWritableUserKey() {
        server.expect(requestTo(BASE_URL + "/api/v1/repos/search?limit=1&private=true"))
                .andRespond(withSuccess("{\"data\":[{\"ssh_url\":\"ssh://git@gitea.example.com:2222/owner/repo.git\"}]}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/user"))
                .andRespond(withSuccess("{\"id\":17}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.title").value("unique-title"))
                .andExpect(jsonPath("$.key").value("ssh-ed25519 public"))
                .andExpect(jsonPath("$.read_only").value(false))
                .andRespond(withSuccess("{\"id\":42}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys/42"))
                .andExpect(method(HttpMethod.DELETE)).andRespond(withSuccess());
        assertEquals("ssh://git@gitea.example.com:2222/owner/repo.git", client.getAnySshCloneUrl());
        assertEquals(17L, client.getCurrentUserId());
        assertEquals(42L, client.createSshKey("unique-title", "ssh-ed25519 public"));
        client.deleteSshKey(42L);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"data\":[]}", "{\"data\":[{\"ssh_url\":\"git@-evil:repo.git\"}]}",
            "{\"data\":[{\"ssh_url\":\"https://host/repo.git\"}]}"})
    void managedSsh_rejectsMissingOrUnsafeEndpoint(String response) {
        server.expect(requestTo(BASE_URL + "/api/v1/repos/search?limit=1&private=true"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class, client::getAnySshCloneUrl);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"id\":0}", "{\"id\":-1}", "{\"id\":\"42\"}"})
    void managedSsh_rejectsMissingOrInvalidRegistrationId(String response) {
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class, () -> client.createSshKey("title", "public"));
        server.verify();
    }

    @Test
    void managedSsh_titleRecoveryReadsAllPagesEvenWhenServerLimitsPageSize() {
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys?page=1&limit=50"))
                .andRespond(withSuccess("[{\"id\":1,\"title\":\"unrelated\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys?page=2&limit=50"))
                .andRespond(withSuccess("[{\"id\":42,\"title\":\"unique-title\"}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys?page=3&limit=50"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertEquals(List.of(42L), client.getSshKeyIdsByTitle("unique-title"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[{\"title\":\"key\"}]", "[{\"id\":42}]"})
    void managedSsh_ambiguousKeyListIsNotTreatedAsAbsent(String response) {
        server.expect(requestTo(BASE_URL + "/api/v1/user/keys?page=1&limit=50"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class, client::getSshKeyIds);
        server.verify();
    }

    @Test
    void getPullRequestHead_resolvesForkRepositoryAndBranch() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"head":{"ref":"main","sha":"abc123","repo":{
                          "name":"project","full_name":"contributor/project",
                          "owner":{"login":"contributor"}}}}
                        """, MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("base", "project", 7L, "main");

        assertEquals("contributor", head.owner());
        assertEquals("project", head.repository());
        assertEquals("main", head.branch());
        assertEquals("abc123", head.sha());
        server.verify();
    }

    @Test
    void getPullRequestHead_rejectsBranchMismatch() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7"))
                .andRespond(withSuccess("""
                        {"head":{"ref":"feature/source","sha":"abc123","repo":{
                          "name":"project","owner":{"login":"contributor"}}}}
                        """, MediaType.APPLICATION_JSON));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("base", "project", 7L, "main"));

        assertTrue(error.getMessage().contains("does not match"));
        server.verify();
    }

    @Test
    void getPullRequestHead_rejectsMissingSourceRepository() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7"))
                .andRespond(withSuccess("{" + "\"head\":{\"ref\":\"main\",\"sha\":\"abc123\"}}",
                        MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("base", "project", 7L, "main"));
        server.verify();
    }

    @Test
    void getRepositoryTree_mapsBlobAndTreeEntries() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/git/trees/main?recursive=true"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"sha":"abc","truncated":false,"page":1,"total_count":2,"tree":[
                          {"path":"src","mode":"040000","type":"tree","sha":"t1"},
                          {"path":"src/App.java","mode":"100644","type":"blob","sha":"b1","size":42}]}
                        """, MediaType.APPLICATION_JSON));

        List<RepositoryTreeEntry> tree = client.getRepositoryTree("base", "project", "main");

        server.verify();
        assertEquals(List.of(
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY),
                new RepositoryTreeEntry("src/App.java", RepositoryTreeEntry.Type.FILE)), tree);
    }

    @Test
    void getPullRequestCommits_mapsShaAndNestedMessage() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7/commits"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"sha":"abc1234567890","commit":{"message":"Add login","author":{"name":"Jane"}},
                          "html_url":"https://gitea.example.com/base/project/commit/abc1234567890"}]
                        """, MediaType.APPLICATION_JSON));

        List<PullRequestCommit> commits = client.getPullRequestCommits("base", "project", 7L);

        server.verify();
        assertEquals(List.of(new PullRequestCommit("abc1234567890", "Add login")), commits);
    }

    @Test
    void getReviewComments_readsNumericIdIntoCommentId() {
        // The id arrives as a bare number; NumericCommentId must be built from it directly
        // rather than expecting a nested {"id": ...} object.
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7/reviews/3/comments"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":42,"body":"Please rename","path":"src/Foo.java"},
                         {"id":null,"body":"no id"}]
                        """, MediaType.APPLICATION_JSON));

        List<ReviewComment> comments = client.getReviewComments("base", "project", 7L, 3L);

        server.verify();
        assertEquals(2, comments.size());
        assertEquals(CommentId.NumericCommentId.of(42L), comments.get(0).getId());
        assertEquals("Please rename", comments.get(0).getBody());
        assertNull(comments.get(1).getId());
    }

    @Test
    void getPullRequestDetails_mapsTitleBodyAndHead() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/base/project/pulls/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"number":7,"state":"open","merged":false,"title":"Add login","body":"Adds the login page",
                         "head":{"ref":"feature/login","sha":"abc123","label":"feature/login"},
                         "base":{"ref":"main","sha":"def456"}}
                        """, MediaType.APPLICATION_JSON));

        PullRequestDetails details = client.getPullRequestDetails("base", "project", 7L).orElseThrow();

        assertEquals(new PullRequestDetails("Add login", "Adds the login page", PullRequestState.OPEN,
                "feature/login", "abc123", "main", "def456"),
                details);
        server.verify();
    }

    @Test
    void getSshRepositoryRemote_usesRepositorySshUrl() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"ssh_url\":\"git@gitea.example.com:owner/repo.git\"}",
                        MediaType.APPLICATION_JSON));

        assertEquals("git@gitea.example.com:owner/repo.git",
                client.getSshRepositoryRemote("owner", "repo", "gitea.example.com ssh-ed25519 host-key"));
        server.verify();
    }

    @Test
    void getSshRepositoryRemote_acceptsMatchingSshUrlWithCustomPort() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andRespond(withSuccess(
                        "{\"ssh_url\":\"ssh://git@gitea.example.com:2222/owner/repo.git\"}",
                        MediaType.APPLICATION_JSON));

        assertEquals("ssh://git@gitea.example.com:2222/owner/repo.git",
                client.getSshRepositoryRemote("owner", "repo", "[gitea.example.com]:2222 ssh-ed25519 host-key"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "https://gitea.example.com/owner/repo.git", "file:///tmp/repo.git",
            "/tmp/repo.git", "C:/repos/repo.git", "C:../repo.git", "-uploader", "not-a-remote",
            "git@gitea.example.com", "ssh:///owner/repo.git",
            "SSH://git@gitea.example.com/owner/repo.git",
            "ssh://%20-option@gitea.example.com/owner/repo.git",
            "git@[gitea.example.com:owner/repo.git", "git@host]:owner/repo.git",
            "git@[host]suffix:owner/repo.git"
    })
    void getSshRepositoryRemote_rejectsNonSshApiValues(String sshUrl) {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andRespond(withSuccess("{\"ssh_url\":\"" + sshUrl + "\"}", MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class,
                () -> client.getSshRepositoryRemote("owner", "repo", "gitea.example.com ssh-ed25519 host-key"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "git@other.example.com:owner/repo.git",
            "ssh://git@gitea.example.com:2222/owner/repo.git"
    })
    void getSshRepositoryRemote_rejectsCanonicalKnownHostsEndpointMismatch(String sshUrl) {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andRespond(withSuccess("{\"ssh_url\":\"" + sshUrl + "\"}", MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class,
                () -> client.getSshRepositoryRemote("owner", "repo", "gitea.example.com ssh-ed25519 host-key"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "|1|hash|salt ssh-ed25519 host-key",
            "*.example.com ssh-ed25519 host-key"
    })
    void getSshRepositoryRemote_preservesManualKnownHostsCompatibility(String knownHosts) {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andRespond(withSuccess(
                        "{\"ssh_url\":\"git@other.example.com:owner/repo.git\"}",
                        MediaType.APPLICATION_JSON));

        assertEquals("git@other.example.com:owner/repo.git",
                client.getSshRepositoryRemote("owner", "repo", knownHosts));
        server.verify();
    }

    @Test
    void getIssueComments_fetchesIssueCommentsWithLimit() {
        server.expect(requestTo(
                        "https://gitea.example.com/api/v1/repos/owner/repo/issues/42/comments?limit=50"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":401,"body":"First comment","created_at":"2026-11-01T11:00:00+01:00",
                          "user":{"id":3,"login":"alice","full_name":"Alice A."}}]
                        """, MediaType.APPLICATION_JSON));

        List<IssueComment> comments = client.getIssueComments("owner", "repo", 42L);

        server.verify();
        assertEquals(List.of(new IssueComment(new IssueAuthor("3", "alice", "Alice A."), "First comment",
                Instant.parse("2026-11-01T10:00:00Z"))), comments);
    }

    @Test
    void getIssueDetails_mapsTheIssue() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42"))
                .andRespond(withSuccess("""
                        {"number":42,"title":"Crash","body":"Steps","state":"open",
                         "html_url":"https://gitea.example.com/owner/repo/issues/42",
                         "user":{"id":3,"login":"alice","full_name":"Alice A."}}
                        """, MediaType.APPLICATION_JSON));

        Optional<IssueDetails> issue = client.getIssueDetails("owner", "repo", 42L);

        server.verify();
        assertEquals(Optional.of(new IssueDetails(42L, "Crash", "Steps", "open",
                "https://gitea.example.com/owner/repo/issues/42", new IssueAuthor("3", "alice", "Alice A."))), issue);
    }

    @Test
    void postReview_approve_submitsSingleReviewWithBodyAndEvent() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.body").value("The findings"))
                .andExpect(jsonPath("$.event").value("APPROVED"))
                .andRespond(withSuccess());

        client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE);

        server.verify();
    }

    @Test
    void postReview_none_submitsSingleCommentReview() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("Just a comment"))
                .andExpect(jsonPath("$.event").value("COMMENT"))
                .andRespond(withSuccess());

        client.postReview("owner", "repo", 7L, "Just a comment", PostReviewAction.NONE);

        server.verify();
    }

    @Test
    void postReview_refusedDecision_postsTheReviewAsAPlainComment() {
        // e.g. Gitea refusing to let the bot approve its own pull request
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andExpect(jsonPath("$.event").value("APPROVED"))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("The findings"))
                .andExpect(jsonPath("$.event").value("COMMENT"))
                .andRespond(withSuccess());

        client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE);

        server.verify();
    }

    @Test
    void postReview_uncertainDelivery_isRethrownWithoutAFallback() {
        // A 5xx may come from a gateway in front of a provider that took the review.
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThrows(HttpServerErrorException.class,
                () -> client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE));

        server.verify();
    }

    @Test
    void postReview_refusedPlainReview_isRethrown() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/pulls/7/reviews"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThrows(HttpClientErrorException.class,
                () -> client.postReview("owner", "repo", 7L, "Just a comment", PostReviewAction.NONE));

        server.verify();
    }

    @Test
    void assignIssue_patchesAssigneesAndVerifiesAssignment() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.assignees[0]").value("alice"))
                .andRespond(withSuccess());
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"number\":42,\"assignees\":[{\"login\":\"alice\"}]}",
                        MediaType.APPLICATION_JSON));

        client.assignIssue("owner", "repo", 42L, "alice");

        server.verify();
    }

    @Test
    void assignIssue_throwsWhenGiteaSilentlyDropsAssignee() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42"))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"number\":42,\"assignees\":[]}", MediaType.APPLICATION_JSON));

        assertThrows(IllegalArgumentException.class,
                () -> client.assignIssue("owner", "repo", 42L, "ghost"));

        server.verify();
    }

    @Test
    void addPullRequestReaction_postsEyesReactionToThePullRequest() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/42/reactions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("eyes"))
                .andRespond(withSuccess());

        client.addPullRequestReaction("owner", "repo", 42L, "eyes");

        server.verify();
    }

    @Test
    void addIssueReaction_postsEyesReactionToTheIssue() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/12/reactions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("eyes"))
                .andRespond(withSuccess());

        client.addIssueReaction("owner", "repo", 12L, "eyes");

        server.verify();
    }

    @Test
    void getAuthenticatedUser_readsLoginFullNameAndEmail() {
        server.expect(requestTo(BASE_URL + "/api/v1/user"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":17,\"login\":\"ai_bot\",\"full_name\":\"AI Bot\","
                        + "\"email\":\"bot@example.com\"}", MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals(new RepositoryUser("17", "ai_bot", "AI Bot", "bot@example.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_keepsTheProfilePageAsThePublicWebAddress() {
        // Gitea reports html_url on the address its ROOT_URL names, which users reach through a
        // reverse proxy while the bot talks to the container.
        server.expect(requestTo(BASE_URL + "/api/v1/user"))
                .andRespond(withSuccess("{\"id\":17,\"login\":\"ai_bot\",\"full_name\":\"AI Bot\","
                        + "\"email\":\"bot@example.com\","
                        + "\"html_url\":\"https://git.example.com/ai_bot\"}", MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("https://git.example.com/ai_bot", user.webUrl());
        server.verify();
    }

    // ---- attachPullRequestArtifact: native upload as an issue asset ----

    @Test
    void attachPullRequestArtifact_inlineableText_doesNotCallAssetsEndpoint() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/5/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(allOf(
                        containsString("**out.log**"),
                        containsString("ok"),
                        containsString("```"))))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("owner", "repo", 5L,
                "out.log", "text/plain",
                "ok\n".getBytes(StandardCharsets.UTF_8));

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_largeBinary_uploadsAndLinks() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/5/assets"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andRespond(withSuccess(
                        "{\"id\":1,\"name\":\"trace.zip\",\"size\":65536,"
                                + "\"uuid\":\"abc-123\","
                                + "\"browser_download_url\":\"https://gitea.example.com/attachments/abc-123\"}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/5/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(allOf(
                        containsString("**trace.zip**"),
                        containsString("https://gitea.example.com/attachments/abc-123"))))
                .andRespond(withSuccess());

        byte[] payload = new byte[64 * 1024];
        client.attachPullRequestArtifact("owner", "repo", 5L, "trace.zip", "application/zip", payload);

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_uploadFailure_fallsBackToSummaryComment() {
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/5/assets"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo/issues/5/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value(containsString("SHA-256:")))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("owner", "repo", 5L,
                "trace.zip", "application/zip", new byte[64 * 1024]);

        server.verify();
    }
}
