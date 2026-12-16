package org.remus.giteabot.repository.bitbucket;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.PullRequestState;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.WorkflowDispatchRequest;
import org.remus.giteabot.repository.model.WorkflowRunStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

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
 * Unit tests for {@link BitbucketApiClient} verifying that it correctly implements
 * {@link RepositoryApiClient}.
 */
class BitbucketApiClientTest {

    private static final String CLONE_URL = "https://bitbucket.org";

    private MockRestServiceServer server;
    private BitbucketApiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.bitbucket.org/2.0");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new BitbucketApiClient(builder.build(), CLONE_URL);
    }

    @Test
    void implementsRepositoryApiClient() {
        assertInstanceOf(RepositoryApiClient.class, new BitbucketApiClient(null, CLONE_URL));
    }

    @Test
    void addReaction_noOp() {
        // Bitbucket doesn't support reactions; verify no exception is thrown
        assertDoesNotThrow(() -> client.addReaction("workspace", "repo", CommentId.NumericCommentId.of(1L), "+1"));
    }

    @Test
    void getRepositoryTree_mapsCommitFileAndDirectoryEntries() {
        server.expect(requestTo(
                        "https://api.bitbucket.org/2.0/repositories/workspace/repo/src/main/?max_depth=100&pagelen=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"pagelen":100,"page":1,"values":[
                          {"type":"commit_directory","path":"src","commit":{"hash":"abc"}},
                          {"type":"commit_file","path":"src/App.java","size":42,"mimetype":"text/x-java"}]}
                        """, MediaType.APPLICATION_JSON));

        List<RepositoryTreeEntry> tree = client.getRepositoryTree("workspace", "repo", "main");

        server.verify();
        assertEquals(List.of(
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY),
                new RepositoryTreeEntry("src/App.java", RepositoryTreeEntry.Type.FILE)), tree);
    }

    @Test
    void getPullRequestCommits_mapsHashAndMessage() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/pullrequests/7/commits"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"pagelen":10,"values":[{"type":"commit","hash":"abc1234567890","message":"Fix bug\\n",
                          "author":{"raw":"Jane <jane@example.com>"}}]}
                        """, MediaType.APPLICATION_JSON));

        List<PullRequestCommit> commits = client.getPullRequestCommits("workspace", "repo", 7L);

        server.verify();
        assertEquals(List.of(new PullRequestCommit("abc1234567890", "Fix bug\n")), commits);
    }

    @Test
    void getPullRequestDetails_expandsEachCommitInItsOwnRepository() {
        String headSha = "abc123456789" + "a".repeat(28);
        String baseSha = "def123456789" + "b".repeat(28);

        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/pullrequests/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"title":"Fix bug","description":"Details","state":"OPEN",
                         "source":{"branch":{"name":"feature/fix"},"commit":{"hash":"abc123456789"},
                                   "repository":{"full_name":"contributor/fork"}},
                         "destination":{"branch":{"name":"main"},"commit":{"hash":"def123456789"},
                                        "repository":{"full_name":"workspace/repo"}}}
                        """, MediaType.APPLICATION_JSON));
        expectCommitLookup(server, "contributor/fork", "abc123456789", headSha, "contributor/fork");
        expectCommitLookup(server, "workspace/repo", "def123456789", baseSha, "workspace/repo");

        assertEquals(new PullRequestDetails("Fix bug", "Details", PullRequestState.OPEN,
                        "feature/fix", headSha, "main", baseSha),
                client.getPullRequestDetails("workspace", "repo", 7L).orElseThrow());
        server.verify();
    }

    @Test
    void requiresAuthoritativePullRequestHead() {
        assertTrue(client.requiresAuthoritativePullRequestHead());
    }

    private void expectPullRequest(String sourceRepository, String destinationRepository) {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/pullrequests/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"state":"OPEN",
                         "source":{"branch":{"name":"feature/fix"},"commit":{"hash":"abc123456789"},
                                   "repository":%s},
                         "destination":{"branch":{"name":"main"},"commit":{"hash":"def123456789"},
                                        "repository":%s}}
                        """.formatted(sourceRepository, destinationRepository), MediaType.APPLICATION_JSON));
    }

    @Test
    void getPullRequestHead_sameRepositoryKeepsTheCallersCoordinates() {
        expectPullRequest("{\"full_name\":\"Workspace/Repo\",\"uuid\":\"{1}\"}",
                "{\"full_name\":\"workspace/repo\",\"uuid\":\"{1}\"}");

        assertEquals(new PullRequestHead("workspace", "repo", "feature/fix", "abc123456789"),
                client.getPullRequestHead("workspace", "repo", 7L, "refs/heads/feature/fix"));
        server.verify();
    }

    @Test
    void getPullRequestHead_withoutUuidsComparesTheFullNames() {
        expectPullRequest("{\"full_name\":\"workspace/repo\"}", "{\"full_name\":\"workspace/repo\"}");

        assertEquals(new PullRequestHead("workspace", "repo", "feature/fix", "abc123456789"),
                client.getPullRequestHead("workspace", "repo", 7L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_reportsAForkAsItsOwnWorkspaceAndRepository() {
        expectPullRequest("{\"full_name\":\"contributor/fork\",\"uuid\":\"{2}\"}",
                "{\"full_name\":\"workspace/repo\",\"uuid\":\"{1}\"}");

        assertEquals(new PullRequestHead("contributor", "fork", "feature/fix", "abc123456789"),
                client.getPullRequestHead("workspace", "repo", 7L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_failsInsteadOfReportingTheDestinationForAnUnidentifiableSource() {
        expectPullRequest("{\"uuid\":\"{2}\"}", "{\"full_name\":\"workspace/repo\",\"uuid\":\"{1}\"}");

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("workspace", "repo", 7L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_failsForAnotherBranch() {
        expectPullRequest("{\"full_name\":\"workspace/repo\"}", "{\"full_name\":\"workspace/repo\"}");

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("workspace", "repo", 7L, "feature/other"));
    }

    @ParameterizedTest
    @CsvSource({"other/fork, abc123456789, 40", "contributor/fork, bad123456789, 40",
            "contributor/fork, abc123456789, 12"})
    void resolveCommitSha_rejectsResponsesThatDoNotConfirmTheRequestedCommit(
            String repository, String prefix, int length) {
        expectCommitLookup(server, "contributor/fork", "abc123456789",
                prefix + "a".repeat(length - prefix.length()), repository);

        assertNull(client.resolveCommitSha("contributor/fork", "abc123456789"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 400, 403, 404, 429})
    void resolveCommitSha_doesNotUseFailedLookups(int status) {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/contributor/fork/commit/abc123456789"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.valueOf(status)));

        assertNull(client.resolveCommitSha("contributor/fork", "abc123456789"));
        server.verify();
    }

    @Test
    void resolveCommitSha_doesNotGuessTheRepositoryOrRequestANonCommitRef() {
        assertNull(client.resolveCommitSha(null, "abc123456789"));
        assertNull(client.resolveCommitSha("workspace/..", "abc123456789"));
        assertNull(client.resolveCommitSha("workspace/repo", "main"));
        assertEquals("a".repeat(40), client.resolveCommitSha(null, "a".repeat(40)));
    }

    private static void expectCommitLookup(MockRestServiceServer server, String repository, String hash,
                                           String resolvedSha, String resolvedRepository) {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/" + repository + "/commit/" + hash))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"type":"commit","hash":"%s","repository":{"full_name":"%s"}}
                        """.formatted(resolvedSha, resolvedRepository), MediaType.APPLICATION_JSON));
    }

    @Test
    void getAuthenticatedUser_rejectsBlankIds() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/user"))
                .andRespond(withSuccess("""
                        {"uuid":" ","account_id":"","display_name":"AI Bot"}
                        """, MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class, () -> client.getAuthenticatedUser("owner"));
        server.verify();
    }

    @Test
    void dispatchWorkflow_postsToPipelinesBelowApiBaseUrl() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/pipelines/"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.target.ref_name").value("feature"))
                .andExpect(jsonPath("$.target.selector.pattern").value("preview"))
                .andRespond(withSuccess("{\"uuid\":\"{run-1}\"}", MediaType.APPLICATION_JSON));

        String runId = client.dispatchWorkflow(
                new WorkflowDispatchRequest("workspace", "repo", "preview", "feature", Map.of()));

        server.verify();
        assertEquals("{run-1}", runId);
    }

    @Test
    void getWorkflowRun_readsPipelineBelowApiBaseUrl() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/pipelines/%7Brun-1%7D"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"state\":{\"name\":\"COMPLETED\",\"result\":{\"name\":\"SUCCESSFUL\"}}}",
                        MediaType.APPLICATION_JSON));

        WorkflowRunStatus status = client.getWorkflowRun("workspace", "repo", "{run-1}");

        server.verify();
        assertEquals(WorkflowRunStatus.COMPLETED_SUCCESS, status);
    }

    @Test
    void getIssueComments_fetchesIssueCommentsWithPageLength() {
        server.expect(requestTo(
                        "https://api.bitbucket.org/2.0/repositories/workspace/repo/issues/42/comments?pagelen=50"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"values":[{"id":301,"content":{"raw":"First comment","html":"<p>First comment</p>"},
                          "created_on":"2026-11-01T10:00:00.123456+00:00",
                          "user":{"account_id":"557058:abc","nickname":"alice","display_name":"Alice A."}}]}
                        """, MediaType.APPLICATION_JSON));

        List<IssueComment> comments = client.getIssueComments("workspace", "repo", 42L);

        server.verify();
        assertEquals(List.of(new IssueComment(new IssueAuthor("557058:abc", "alice", "Alice A."), "First comment",
                Instant.parse("2026-11-01T10:00:00.123456Z"))), comments);
    }

    @Test
    void getIssueDetails_mapsTheRawContentReporterAndPageLink() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/workspace/repo/issues/42"))
                .andRespond(withSuccess("""
                        {"id":42,"title":"Crash","content":{"raw":"Steps","html":"<p>Steps</p>"},"state":"new",
                         "links":{"html":{"href":"https://bitbucket.org/workspace/repo/issues/42"}},
                         "reporter":{"account_id":"557058:abc","nickname":"alice","display_name":"Alice A."}}
                        """, MediaType.APPLICATION_JSON));

        Optional<IssueDetails> issue = client.getIssueDetails("workspace", "repo", 42L);

        server.verify();
        assertEquals(Optional.of(new IssueDetails(42L, "Crash", "Steps", "new",
                "https://bitbucket.org/workspace/repo/issues/42",
                new IssueAuthor("557058:abc", "alice", "Alice A."))), issue);
    }

    @Test
    void getAuthenticatedUser_usesThePrimaryEmailAsUsername() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/user"))
                .andRespond(withSuccess("{\"account_id\":\"557058:abc\",\"nickname\":\"ai-bot\","
                        + "\"display_name\":\"AI Bot\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.bitbucket.org/2.0/user/emails"))
                .andRespond(withSuccess("{\"values\":[{\"email\":\"old@example.com\",\"is_primary\":false},"
                        + "{\"email\":\"bot@example.com\",\"is_primary\":true}]}", MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals(new RepositoryUser("557058:abc", "bot@example.com", "AI Bot", "bot@example.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_keepsTheProfilePageAsThePublicWebAddress() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/user"))
                .andRespond(withSuccess("{\"account_id\":\"557058:abc\",\"nickname\":\"ai-bot\","
                        + "\"display_name\":\"AI Bot\",\"links\":{"
                        + "\"html\":{\"href\":\"https://bitbucket.org/%7B557058:abc%7D/\"},"
                        + "\"avatar\":{\"href\":\"https://avatar.example.com/x\"}}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.bitbucket.org/2.0/user/emails"))
                .andRespond(withSuccess("{\"values\":[{\"email\":\"bot@example.com\",\"is_primary\":true}]}",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("https://bitbucket.org/%7B557058:abc%7D/", user.webUrl());
        server.verify();
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"FORBIDDEN", "SERVICE_UNAVAILABLE"})
    void getAuthenticatedUser_fallsBackWhenTheEmailCannotBeRead(HttpStatus emailsStatus) {
        // FORBIDDEN: the token may not read the email; SERVICE_UNAVAILABLE: reading it failed.
        server.expect(requestTo("https://api.bitbucket.org/2.0/user"))
                .andRespond(withSuccess("{\"account_id\":\"557058:abc\",\"display_name\":\"AI Bot\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.bitbucket.org/2.0/user/emails"))
                .andRespond(withStatus(emailsStatus));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("557058:abc", user.username());
        assertEquals(RepositoryUser.FALLBACK_EMAIL, user.email());
        server.verify();
    }

    // ---- attachPullRequestArtifact: native upload to the repository downloads ----

    @Test
    void attachPullRequestArtifact_inlineableText_doesNotCallDownloadsEndpoint() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/pullrequests/3/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content.raw").value(allOf(
                        containsString("**out.log**"),
                        containsString("ok"))))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("ws", "repo", 3L,
                "out.log", "text/plain",
                "ok\n".getBytes(StandardCharsets.UTF_8));

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_largeBinary_uploadsAndLinks() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/downloads"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andRespond(withStatus(HttpStatus.CREATED));

        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/pullrequests/3/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content.raw").value(allOf(
                        containsString("**trace.zip**"),
                        containsString("https://bitbucket.org/ws/repo/downloads/trace.zip"))))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("ws", "repo", 3L,
                "trace.zip", "application/zip", new byte[64 * 1024]);

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_uploadFailure_fallsBackToSummaryComment() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/downloads"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/pullrequests/3/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content.raw").value(containsString("SHA-256:")))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("ws", "repo", 3L,
                "trace.zip", "application/zip", new byte[64 * 1024]);

        server.verify();
    }

    @Test
    void attachPullRequestArtifact_downloadUrlEncodesSpacesAndSpecialChars() {
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/downloads"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CREATED));
        server.expect(requestTo("https://api.bitbucket.org/2.0/repositories/ws/repo/pullrequests/4/comments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content.raw").value(
                        containsString("https://bitbucket.org/ws/repo/downloads/trace%20log.zip")))
                .andRespond(withSuccess());

        client.attachPullRequestArtifact("ws", "repo", 4L,
                "trace log.zip", "application/zip", new byte[64 * 1024]);

        server.verify();
    }
}
