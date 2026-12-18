package org.remus.giteabot.repository.github;

import java.time.Instant;
import java.util.Optional;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueComment;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.RepositoryUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Unit tests for {@link GitHubApiClient} verifying that it correctly implements
 * {@link RepositoryApiClient} and exposes the expected base URL, clone URL, and token.
 */
class GitHubApiClientTest {

    private static final String BASE_URL = "https://api.github.com";

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private GitHubApiClient client;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GitHubApiClient(builder.build());
    }

    @Test
    void implementsRepositoryApiClient() {
        assertInstanceOf(RepositoryApiClient.class, new GitHubApiClient(null));
    }

    @Test
    void getIssueComments_fetchesIssueCommentsWithPageLimit() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/issues/42/comments?per_page=50"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":101,"body":"First comment","created_at":"2026-11-01T10:00:00Z",
                          "user":{"id":7,"login":"alice"}}]
                        """, MediaType.APPLICATION_JSON));

        List<IssueComment> comments = client.getIssueComments("owner", "repo", 42L);

        server.verify();
        assertEquals(List.of(new IssueComment(new IssueAuthor("7", "alice", null), "First comment",
                Instant.parse("2026-11-01T10:00:00Z"))), comments);
    }

    @Test
    void getIssueDetails_mapsTheIssue() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/issues/42"))
                .andRespond(withSuccess("""
                        {"number":42,"title":"Crash","body":"Steps","state":"open",
                         "html_url":"https://github.com/owner/repo/issues/42","user":{"id":7,"login":"alice"}}
                        """, MediaType.APPLICATION_JSON));

        Optional<IssueDetails> issue = client.getIssueDetails("owner", "repo", 42L);

        server.verify();
        assertEquals(Optional.of(new IssueDetails(42L, "Crash", "Steps", "open",
                "https://github.com/owner/repo/issues/42", new IssueAuthor("7", "alice", null))), issue);
    }

    @Test
    void searchIssues_mapsTheSearchResultItems() {
        server.expect(requestTo("https://api.github.com/search/issues?q=repo:owner/repo%20is:issue%20crash"))
                .andRespond(withSuccess("""
                        {"total_count":1,"items":[{"number":42,"title":"Crash","state":"open"}]}
                        """, MediaType.APPLICATION_JSON));

        List<IssueDetails> issues = client.searchIssues("owner", "repo", "crash");

        server.verify();
        assertEquals(List.of(new IssueDetails(42L, "Crash", null, "open", null, null)), issues);
    }

    @Test
    void addPullRequestReaction_postsEyesToIssueReactionEndpoint() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/issues/42/reactions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("eyes"))
                .andRespond(withSuccess());

        client.addPullRequestReaction("owner", "repo", 42L, "eyes");

        server.verify();
    }

    @Test
    void getRepositoryTree_mapsBlobTreeAndSubmoduleEntries() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/git/trees/main?recursive=1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"sha":"abc","truncated":false,"tree":[
                          {"path":"src","mode":"040000","type":"tree","sha":"t1"},
                          {"path":"src/App.java","mode":"100644","type":"blob","sha":"b1","size":42},
                          {"path":"vendor/lib","mode":"160000","type":"commit","sha":"c1"}]}
                        """, MediaType.APPLICATION_JSON));

        List<RepositoryTreeEntry> tree = client.getRepositoryTree("owner", "repo", "main");

        server.verify();
        assertEquals(List.of(
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY),
                new RepositoryTreeEntry("src/App.java", RepositoryTreeEntry.Type.FILE),
                new RepositoryTreeEntry("vendor/lib", RepositoryTreeEntry.Type.OTHER)), tree);
    }

    @Test
    void getPullRequestCommits_mapsShaAndNestedMessage() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/42/commits"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"sha":"abc1234567890","commit":{"message":"Add login","author":{"name":"Jane"}},
                          "author":{"login":"jane"}}]
                        """, MediaType.APPLICATION_JSON));

        List<PullRequestCommit> commits = client.getPullRequestCommits("owner", "repo", 42L);

        server.verify();
        assertEquals(List.of(new PullRequestCommit("abc1234567890", "Add login")), commits);
    }

    @Test
    void getPullRequestDetails_mapsTitleBodyAndHead() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/42"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"number":42,"state":"open","merged":false,"title":"Add login","body":"Adds the login page",
                         "head":{"ref":"feature/login","sha":"abc123","repo":{"full_name":"fork/repo"}},
                         "base":{"ref":"main","sha":"def456"}}
                        """, MediaType.APPLICATION_JSON));

        PullRequestDetails details = client.getPullRequestDetails("owner", "repo", 42L).orElseThrow();

        assertEquals(new PullRequestDetails("Add login", "Adds the login page", PullRequestState.OPEN,
                "feature/login", "abc123", "main", "def456"),
                details);
        server.verify();
    }

    @Test
    void addIssueReaction_postsEyesToIssueReactionEndpoint() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/issues/12/reactions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("eyes"))
                .andRespond(withSuccess());

        client.addIssueReaction("owner", "repo", 12L, "eyes");

        server.verify();
    }

    @Test
    void postReview_requestChanges_submitsSingleReviewWithBodyAndEvent() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("The findings"))
                .andExpect(jsonPath("$.event").value("REQUEST_CHANGES"))
                .andRespond(withSuccess());

        client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.REQUEST_CHANGES);

        server.verify();
    }

    @Test
    void postReview_none_submitsSingleCommentReview() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.body").value("Just a comment"))
                .andExpect(jsonPath("$.event").value("COMMENT"))
                .andRespond(withSuccess());

        client.postReview("owner", "repo", 7L, "Just a comment", PostReviewAction.NONE);

        server.verify();
    }

    @Test
    void postReview_refusedDecision_postsTheReviewAsAPlainComment() {
        // e.g. GitHub refusing to let the bot approve its own pull request
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
                .andExpect(jsonPath("$.event").value("APPROVE"))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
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
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThrows(HttpServerErrorException.class,
                () -> client.postReview("owner", "repo", 7L, "The findings", PostReviewAction.APPROVE));

        server.verify();
    }

    @Test
    void postReview_refusedPlainReview_isRethrown() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/pulls/7/reviews"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThrows(HttpClientErrorException.class,
                () -> client.postReview("owner", "repo", 7L, "Just a comment", PostReviewAction.NONE));

        server.verify();
    }

    @Test
    void assignIssue_postsAssignees() {
        server.expect(requestTo("https://api.github.com/repos/owner/repo/issues/42/assignees"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.assignees[0]").value("alice"))
                .andRespond(withSuccess("{\"number\":42}", MediaType.APPLICATION_JSON));

        client.assignIssue("owner", "repo", 42L, "alice");

        server.verify();
    }

    @Test
    void requiresAuthoritativePullRequestHead_isEnabled() {
        assertTrue(new GitHubApiClient(null).requiresAuthoritativePullRequestHead());
    }

    @Test
    void getPullRequestHead_resolvesForkRepositoryAndBranch() {
        server.expect(requestTo("https://api.github.com/repos/base/project/pulls/7"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"head":{"ref":"bugfix/clone-budget","sha":"abc123","repo":{
                          "name":"project","full_name":"contributor/project",
                          "owner":{"login":"contributor"}}},
                         "base":{"ref":"develop","sha":"def456"}}
                        """, MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("base", "project", 7L, "bugfix/clone-budget");

        assertEquals("contributor", head.owner());
        assertEquals("project", head.repository());
        assertEquals("bugfix/clone-budget", head.branch());
        assertEquals("abc123", head.sha());
        server.verify();
    }

    @Test
    void getPullRequestHead_fillsCoordinatesFromFullNameOnly() {
        server.expect(requestTo("https://api.github.com/repos/base/project/pulls/7"))
                .andRespond(withSuccess("""
                        {"head":{"ref":"main","sha":"abc123","repo":{"full_name":"contributor/project"}}}
                        """, MediaType.APPLICATION_JSON));

        PullRequestHead head = client.getPullRequestHead("base", "project", 7L, "main");

        assertEquals("contributor", head.owner());
        assertEquals("project", head.repository());
        server.verify();
    }

    @Test
    void getPullRequestHead_rejectsBranchMismatch() {
        server.expect(requestTo("https://api.github.com/repos/base/project/pulls/7"))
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
    void getPullRequestHead_rejectsMissingHeadRepository() {
        server.expect(requestTo("https://api.github.com/repos/base/project/pulls/7"))
                .andRespond(withSuccess("{\"head\":{\"ref\":\"main\",\"sha\":\"abc123\"}}",
                        MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("base", "project", 7L, "main"));
        server.verify();
    }

    @Test
    void getAuthenticatedUser_usesThePublicEmail() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":42,\"login\":\"ai-bot\",\"name\":\"AI Bot\",\"email\":\"public@example.com\"}",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals(new RepositoryUser("42", "ai-bot", "AI Bot", "public@example.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_keepsTheProfilePageAsThePublicWebAddress() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess("{\"id\":42,\"login\":\"ai-bot\",\"name\":\"AI Bot\","
                        + "\"email\":\"public@example.com\","
                        + "\"html_url\":\"https://github.example.com/ai-bot\"}", MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("https://github.example.com/ai-bot", user.webUrl());
        server.verify();
    }

    private static final String PRIVATE_USER =
            "{\"id\":42,\"login\":\"ai-bot\",\"name\":\"AI Bot\",\"email\":null}";

    @Test
    void getAuthenticatedUser_prefersTheNoreplyAddressListedByTheServer() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess(PRIVATE_USER, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/user/emails?per_page=100"))
                .andRespond(withSuccess("""
                        [{"email":"private@example.com","primary":true,"verified":true,"visibility":"private"},
                         {"email":"ai-bot@users.noreply.github.com","primary":false,"verified":true,"visibility":null}]""",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        // The legacy username-only form the server lists wins over the derived ID-based form,
        // and the private primary address is never used.
        assertEquals("ai-bot@users.noreply.github.com", user.email());
        server.verify();
    }

    @Test
    void getAuthenticatedUser_usesTheEnterpriseNoreplyAddressListedByTheServer() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess(PRIVATE_USER, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/user/emails?per_page=100"))
                .andRespond(withSuccess("[{\"email\":\"42+ai-bot@users.noreply.ghe.example.com\",\"primary\":false}]",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = new GitHubApiClient(builder.build(), false).getAuthenticatedUser("owner");

        assertEquals("42+ai-bot@users.noreply.ghe.example.com", user.email());
        server.verify();
    }

    @Test
    void getAuthenticatedUser_derivesTheGitHubComNoreplyAddressWhenTheServerListsNone() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess(PRIVATE_USER, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/user/emails?per_page=100"))
                .andRespond(withSuccess("[{\"email\":\"private@example.com\",\"primary\":true}]",
                        MediaType.APPLICATION_JSON));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals(new RepositoryUser("42", "ai-bot", "AI Bot", "42+ai-bot@users.noreply.github.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_derivesTheGitHubComNoreplyAddressWhenTheTokenMayNotReadEmails() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess(PRIVATE_USER, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/user/emails?per_page=100"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        RepositoryUser user = client.getAuthenticatedUser("owner");

        assertEquals("42+ai-bot@users.noreply.github.com", user.email());
        server.verify();
    }

    @Test
    void getAuthenticatedUser_fallsBackOnEnterpriseWhenTheServerListsNoNoreplyAddress() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess(PRIVATE_USER, MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/user/emails?per_page=100"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        RepositoryUser user = new GitHubApiClient(builder.build(), false).getAuthenticatedUser("owner");

        // GitHub Enterprise documents no noreply format, so none is guessed.
        assertEquals(RepositoryUser.FALLBACK_EMAIL, user.email());
        server.verify();
    }

    @Test
    void getAuthenticatedUser_failsClearlyWithoutAnId() {
        server.expect(requestTo(BASE_URL + "/user"))
                .andRespond(withSuccess("{\"login\":\"ai-bot\",\"email\":\"public@example.com\"}",
                        MediaType.APPLICATION_JSON));

        assertThrows(IllegalArgumentException.class, () -> client.getAuthenticatedUser("owner"));
    }

    // ---- dispatchWorkflow run correlation (also used by GiteaApiClient) ----
    // POST .../dispatches returns no run id, so the bot snapshots the existing
    // workflow_dispatch run ids, optionally filtered by branch, and polls until a new
    // matching id appears. Only the branch filter makes that race-safe; refs that name no
    // single branch fall back to "oldest new id" with a WARN log.

    @ParameterizedTest
    @CsvSource({
            "refs/heads/main, main",
            "refs/heads/feature/x-y, feature/x-y",
            "develop, develop",
            "feature/X, feature/X"
    })
    void deriveBranchFilter_extractsTheBranchFromAHeadsRefOrABareName(String ref, String branch) {
        assertEquals(branch, GitHubApiClient.deriveBranchFilter(ref));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ",
            // pull request refs cannot be reduced to a single branch on the runs listing endpoint
            "refs/pull/123/head", "refs/pull/123/merge",
            "refs/tags/v1.2.3",
            // raw SHAs, full and short
            "deadbeefcafe1234567890abcdef0123456789ab", "deadbee"
    })
    void deriveBranchFilter_returnsNullForRefsNamingNoSingleBranch(String ref) {
        assertNull(GitHubApiClient.deriveBranchFilter(ref));
    }
}
