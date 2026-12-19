package org.remus.giteabot.repository.azuredevops;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.remus.giteabot.agent.validation.GitDiffService;
import org.remus.giteabot.config.ReviewConfigProperties;
import org.remus.giteabot.prworkflow.review.enrichment.CommitMessagesEnricher;
import org.remus.giteabot.prworkflow.review.enrichment.EnrichmentContext;
import org.remus.giteabot.repository.OwnerRequiredException;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.azuredevops.model.ThreadCommentId;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestCommit;
import org.remus.giteabot.repository.model.RepositoryTreeEntry;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.Review;
import org.remus.giteabot.repository.model.ReviewComment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AzureDevopsApiClientTest {

    private static final String URL = "https://dev.azure.com";

    @Test
    void implementsRepositoryApiClient() {
        assertInstanceOf(RepositoryApiClient.class,
                new AzureDevopsApiClient(null, URL, null));
    }

    // ---- Organization scoping: dev.azure.com needs it in the path, the other two don't ----

    @ParameterizedTest(name = "{0} as {1}")
    @CsvSource(textBlock = """
            https://dev.azure.com,                         contoso,           https://dev.azure.com/contoso
            # https://contoso.visualstudio.com already identifies the organization. Repeating
            # it would put "contoso" where the server expects a collection, and 404.
            https://contoso.visualstudio.com,              contoso,           https://contoso.visualstudio.com
            https://tfs.example.com/tfs/DefaultCollection, DefaultCollection, https://tfs.example.com/tfs/DefaultCollection
            # Only the virtual directory is configured, so the collection still has to be
            # addressed as a path segment. Deciding this from the URL rather than from a host
            # allow-list is what makes both Server layouts work.
            https://tfs.example.com/tfs,                   DefaultCollection, https://tfs.example.com/tfs/DefaultCollection
            # Host "tfs.example.com" serving a collection literally named "tfs": only
            # *.visualstudio.com encodes the organization in the hostname.
            https://tfs.example.com,                       tfs,               https://tfs.example.com/tfs
            # The setup guide says not to enter https://dev.azure.com/contoso. If an operator
            # does anyway, the organization is already the last path segment and not doubled.
            https://dev.azure.com/contoso,                 contoso,           https://dev.azure.com/contoso
            """)
    void requestPath_carriesTheOrganizationOnlyWhereTheBaseUrlDoesNotAlreadyNameIt(
            String base, String organization, String organizationRoot) {
        RestClient.Builder builder = RestClient.builder().baseUrl(base);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(organizationRoot + "/MyProject/_apis/git/repositories/my-service"
                        + "/pullRequests/7/threads?api-version=6.0"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), base, null)
                .postPullRequestComment(organization, "MyProject/my-service", 7L, "hi");

        server.verify();
    }

    @Test
    void postPullRequestComment_doesNotEncodeProjectSeparator() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(
                        "https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                                + "/pullRequests/42/threads?api-version=6.0"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.comments[0].content").value("hello"))
                .andExpect(jsonPath("$.comments[0].commentType").value("text"))
                .andExpect(jsonPath("$.status").value("closed"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .postPullRequestComment("contoso", "MyProject/my-service", 42L, "hello");

        server.verify();
    }

    @Test
    void postPullRequestComment_returnsThreadAndCommentId() {
        // Comment ids are only unique within a thread, so the id must carry both.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":5,\"comments\":[{\"id\":1,\"content\":\"hello\"}]}",
                        MediaType.APPLICATION_JSON));

        CommentId id = new AzureDevopsApiClient(builder.build(), URL, null)
                .postPullRequestComment("contoso", "MyProject/my-service", 42L, "hello");

        assertEquals(ThreadCommentId.of(5L, 1L), id);
        server.verify();
    }

    @Test
    void postPullRequestComment_threadWithoutComments_returnsNoId() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"id\":5,\"comments\":[]}", MediaType.APPLICATION_JSON));

        assertNull(new AzureDevopsApiClient(builder.build(), URL, null)
                .postPullRequestComment("contoso", "MyProject/my-service", 42L, "hello"));
        server.verify();
    }

    @Test
    void updatePullRequestComment_patchesTheCommentInItsThread() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                                + "/pullRequests/42/threads/5/comments/1?api-version=6.0"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.content").value("Review completed"))
                .andRespond(withSuccess());

        new AzureDevopsApiClient(builder.build(), URL, null)
                .updatePullRequestComment("contoso", "MyProject/my-service", 42L,
                        ThreadCommentId.of(5L, 1L), "Review completed");

        server.verify();
    }

    @Test
    void updatePullRequestComment_errorsReachTheCaller() {
        // Like the other providers: the progress boundary, not the client, decides
        // whether a failed update matters.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.PATCH)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        AzureDevopsApiClient client = new AzureDevopsApiClient(builder.build(), URL, null);
        assertThrows(HttpClientErrorException.class, () -> client.updatePullRequestComment(
                "contoso", "MyProject/my-service", 42L, ThreadCommentId.of(5L, 1L), "Review completed"));

        server.verify();
    }

    @Test
    void postReviewComment_postsActiveThread() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(
                        "https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                                + "/pullRequests/42/threads?api-version=6.0"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.comments[0].content").value("summary"))
                .andExpect(jsonPath("$.status").value("active"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .postReviewComment("contoso", "MyProject/my-service", 42L, "summary");

        server.verify();
    }

    @Test
    void postInlineReviewComment_sendsThreadContext() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.threadContext.filePath").value("/src/Foo.java"))
                .andExpect(jsonPath("$.threadContext.rightFileStart.line").value(12))
                // Unset left-side anchors are left out rather than sent as null.
                .andExpect(jsonPath("$.threadContext.leftFileStart").doesNotExist())
                .andExpect(jsonPath("$.threadContext.leftFileEnd").doesNotExist())
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .postInlineReviewComment("contoso", "MyProject/my-service", 42L,
                        "src/Foo.java", 12, "please rename");

        server.verify();
    }

    // ---- versionDescriptor.versionType: Azure DevOps defaults it to "branch" ----

    @Test
    void getFileContent_withCommitSha_asksForACommitVersion() {
        // UnitTestService passes the PR head sha. Without versionType=commit the server
        // looks the sha up as a branch name and finds nothing.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(queryParam("versionDescriptor.versionType", "commit"))
                .andExpect(queryParam("versionDescriptor.version",
                        "aaaa1111bbbb2222cccc3333dddd4444eeee5555"))
                .andRespond(withSuccess("{\"content\":\"hi\"}", MediaType.APPLICATION_JSON));

        String content = new AzureDevopsApiClient(builder.build(), URL, null)
                .getFileContent("contoso", "MyProject/my-service", "/src/Foo.java",
                        "aaaa1111bbbb2222cccc3333dddd4444eeee5555");

        assertEquals("hi", content);
        server.verify();
    }

    @Test
    void getFileContent_withBranchName_asksForABranchVersion() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(queryParam("versionDescriptor.versionType", "branch"))
                .andExpect(queryParam("versionDescriptor.version", "feature/login"))
                .andRespond(withSuccess("{\"content\":\"hi\"}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .getFileContent("contoso", "MyProject/my-service", "/src/Foo.java",
                        "feature/login");

        server.verify();
    }

    @Test
    void getFileContent_makesTheItemPathAbsolute() {
        // Diff parsing and the normalized repository tree both yield slash-free paths,
        // but Azure DevOps addresses items from the repository root.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(queryParam("path", "/src/Foo.java"))
                .andRespond(withSuccess("{\"content\":\"hi\"}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .getFileContent("contoso", "MyProject/my-service", "src/Foo.java", "main");

        server.verify();
    }

    @Test
    void getRepositoryTree_withCommitSha_asksForACommitVersion() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(queryParam("versionDescriptor.versionType", "commit"))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), URL, null)
                .getRepositoryTree("contoso", "MyProject/my-service",
                        "aaaa1111bbbb2222cccc3333dddd4444eeee5555");

        server.verify();
    }

    // ---- Tree entries must arrive in the shape every consumer reads ----

    @Test
    void getRepositoryTree_normalizesPathAndTypeForConsumers() {
        // Azure DevOps items carry gitObjectType/isFolder and an absolute path.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                          {"path":"/","isFolder":true,"gitObjectType":"tree"},
                          {"path":"/src","isFolder":true,"gitObjectType":"tree"},
                          {"path":"/src/Foo.java","gitObjectType":"blob","objectId":"abc"}
                        ]}""", MediaType.APPLICATION_JSON));

        List<RepositoryTreeEntry> tree = new AzureDevopsApiClient(builder.build(), URL, null)
                .getRepositoryTree("contoso", "MyProject/my-service", "main");

        // The scopePath root is dropped; the rest keep their order.
        assertEquals(List.of(
                new RepositoryTreeEntry("src", RepositoryTreeEntry.Type.DIRECTORY),
                new RepositoryTreeEntry("src/Foo.java", RepositoryTreeEntry.Type.FILE)), tree);
        server.verify();
    }

    // ---- Inline comment thread context ----

    @Test
    void getInlineThreadContext_readsFileAnchorFromThread() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(
                        "https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                                + "/pullRequests/42/threads/5?api-version=6.0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"id":5,"threadContext":{"filePath":"/src/Foo.java",
                         "rightFileStart":{"line":12,"offset":1}}}""",
                        MediaType.APPLICATION_JSON));

        var context = new AzureDevopsApiClient(builder.build(), URL, null)
                .getInlineThreadContext("contoso", "MyProject/my-service", 42L, 5L);

        assertNotNull(context);
        // Repository-root-relative, like diff and tree paths — Azure DevOps sends
        // "/src/Foo.java", but the anchor is compared against and printed next to paths
        // that carry no leading slash.
        assertEquals("src/Foo.java", context.path());
        assertEquals(12, context.line());
        server.verify();
    }

    @Test
    void getReviewComments_flattensThreadsAndUsesRelativePaths() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                          {"threadContext":{"filePath":"/src/Foo.java",
                                            "rightFileStart":{"line":12}},
                           "comments":[{"id":1,"content":"first",
                                        "author":{"id":"guid-dev","uniqueName":"dev@contoso.com"}},
                                       {"id":2,"content":"second","author":{"displayName":"Dev"}}]},
                          {"comments":[{"id":3,"content":"top level"}]}
                        ]}""", MediaType.APPLICATION_JSON));

        List<ReviewComment> comments = new AzureDevopsApiClient(builder.build(), URL, null)
                .getReviewComments("contoso", "MyProject/my-service", 42L, null);

        assertEquals(3, comments.size());
        assertEquals("src/Foo.java", comments.getFirst().getPath());
        assertEquals(12, comments.get(0).getLine());
        assertEquals("guid-dev", comments.get(0).getUserId());
        // Every comment of a thread inherits the thread's anchor.
        assertEquals("src/Foo.java", comments.get(1).getPath());
        // displayName is user-editable and never stands in for the author's identity.
        assertNull(comments.get(1).getUserId());
        // A thread without a threadContext is a top-level conversation comment.
        assertNull(comments.get(2).getPath());
        assertNull(comments.get(2).getLine());
        server.verify();
    }

    @Test
    void getReviewComments_unknownStatusAndCommentType_keepTheComments() {
        // One value newer than this client must not fail the whole thread list, which
        // getReviewComments would otherwise silently turn into an empty list.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                          {"id":5,"status":"somethingNew",
                           "comments":[{"id":1,"content":"first","commentType":"somethingElse"}]}
                        ]}""", MediaType.APPLICATION_JSON));

        List<ReviewComment> comments = new AzureDevopsApiClient(builder.build(), URL, null)
                .getReviewComments("contoso", "MyProject/my-service", 42L, null);

        assertEquals(1, comments.size());
        assertEquals(ThreadCommentId.of(5L, 1L), comments.getFirst().getId());
        assertEquals("first", comments.getFirst().getBody());
        server.verify();
    }

    @Test
    void getFileContent_rejectsABlankPathInsteadOfRequestingSlashNull() {
        // "/" + null would be sent as the literal path "/null" and answered with an
        // opaque 404; AzureDevopsAddress.parse fails the same way for a blank repo.
        AzureDevopsApiClient client = new AzureDevopsApiClient(
                RestClient.builder().baseUrl("https://dev.azure.com").build(), URL, null);

        assertThrows(IllegalArgumentException.class,
                () -> client.getFileContent("contoso", "MyProject/my-service", null, "main"));
        assertThrows(IllegalArgumentException.class,
                () -> client.postInlineReviewComment("contoso", "MyProject/my-service", 42L,
                        "  ", 3, "body"));
    }

    @Test
    void getInlineThreadContext_returnsNullForTopLevelThread() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":5}", MediaType.APPLICATION_JSON));

        assertNull(new AzureDevopsApiClient(builder.build(), URL, null)
                .getInlineThreadContext("contoso", "MyProject/my-service", 42L, 5L));
        server.verify();
    }

    @Test
    void getDefaultBranch_stripsRefsHeadsPrefix() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"defaultBranch\":\"refs/heads/main\"}",
                        MediaType.APPLICATION_JSON));

        String branch = new AzureDevopsApiClient(builder.build(), URL, null)
                .getDefaultBranch("contoso", "MyProject/my-service");

        assertEquals("main", branch);
        server.verify();
    }

    @Test
    void getReviews_mapsReviewerVotes() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"reviewers":[
                          {"id":"g1","vote":10,"uniqueName":"a@contoso.com","displayName":"A"},
                          {"id":"g2","vote":-10,"uniqueName":"b@contoso.com","displayName":"B"}
                        ]}""", MediaType.APPLICATION_JSON));

        List<Review> reviews = new AzureDevopsApiClient(builder.build(), URL, null)
                .getReviews("contoso", "MyProject/my-service", 42L);

        assertEquals(2, reviews.size());
        assertEquals("APPROVED", reviews.get(0).getState());
        assertEquals("REJECTED", reviews.get(1).getState());
        server.verify();
    }

    @Test
    void getPullRequestCommits_normalizesToShaAndMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                          {"commitId":"abc1234def5678","comment":"Fix the thing",
                           "author":{"name":"Dev"}}
                        ]}""", MediaType.APPLICATION_JSON));

        List<PullRequestCommit> commits = new AzureDevopsApiClient(builder.build(), URL, null)
                .getPullRequestCommits("contoso", "MyProject/my-service", 42L);

        assertEquals(List.of(new PullRequestCommit("abc1234def5678", "Fix the thing")), commits);
        server.verify();
    }

    @Test
    void getPullRequestCommits_reachesItsOnlyConsumerAsCommitMessages() {
        // The shape above is not cosmetic: CommitMessagesEnricher reads "sha"/"id" and
        // "message"/"commit.message", none of which Azure DevOps sends. Handing it the
        // raw entries yields a "Commit messages:" heading with nothing under it, in
        // every Azure DevOps review prompt, with no error anywhere.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"value":[
                          {"commitId":"abc1234def5678","comment":"Fix the thing"},
                          {"commitId":"9876543210fedc","comment":"Add a test\\nwith a body"}
                        ]}""", MediaType.APPLICATION_JSON));

        String enriched = new CommitMessagesEnricher(
                new AzureDevopsApiClient(builder.build(), URL, null), new ReviewConfigProperties())
                .enrich(new EnrichmentContext("contoso", "MyProject/my-service", 42L,
                        "", "feature", null));

        assertTrue(enriched.contains("- abc1234 Fix the thing"), enriched);
        assertTrue(enriched.contains("- 9876543 Add a test"), enriched);
        // Only the first line of a multi-line message is included.
        assertFalse(enriched.contains("with a body"), enriched);
        server.verify();
    }

    @Test
    void postReviewAction_castsApproveVoteAsTheBotsIdentity() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(
                        "https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                                + "/pullRequests/42/reviewers/reviewer-guid-1?api-version=6.0"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.vote").value(10))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        clientVotingAs(builder, "reviewer-guid-1")
                .postReviewAction("contoso", "MyProject/my-service", 42L, PostReviewAction.APPROVE);

        server.verify();
    }

    @Test
    void postReviewAction_castsWaitingForAuthorVoteForRequestChanges() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.vote").value(-5))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        clientVotingAs(builder, "reviewer-guid-1")
                .postReviewAction("contoso", "MyProject/my-service", 42L, PostReviewAction.REQUEST_CHANGES);

        server.verify();
    }

    @Test
    void postReviewAction_unresolvableIdentity_skipsTheVoteWithoutThrowing() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AzureDevopsPlatform platform = mock(AzureDevopsPlatform.class);
        when(platform.getUser(anyString())).thenThrow(new IllegalStateException("connectionData failed"));
        AzureDevopsApiClient client = new AzureDevopsApiClient(builder.build(), URL, null);
        client.bindPlatform(platform);

        assertDoesNotThrow(() ->
                client.postReviewAction("contoso", "MyProject/my-service", 42L, PostReviewAction.APPROVE));

        server.verify();
    }

    @Test
    void postReviewAction_noneNeitherAsksForTheIdentityNorVotes() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://dev.azure.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AzureDevopsPlatform platform = mock(AzureDevopsPlatform.class);
        AzureDevopsApiClient client = new AzureDevopsApiClient(builder.build(), URL, null);
        client.bindPlatform(platform);

        client.postReviewAction("contoso", "MyProject/my-service", 42L, PostReviewAction.NONE);

        verifyNoInteractions(platform);
        server.verify();
    }

    /**
     * A client bound to a platform whose bot identity in the organization {@code contoso} has the
     * id {@code identityId}. Asked in any other organization it has none, so the vote is skipped
     * and the expected request never arrives.
     */
    private static AzureDevopsApiClient clientVotingAs(RestClient.Builder builder, String identityId) {
        AzureDevopsPlatform platform = mock(AzureDevopsPlatform.class);
        when(platform.getUser("contoso")).thenReturn(new RepositoryUser(identityId, "bot@contoso.com", null, null, null));
        AzureDevopsApiClient client = new AzureDevopsApiClient(builder.build(), URL, null);
        client.bindPlatform(platform);
        return client;
    }

    private static final String IDENTITY = "{\"authenticatedUser\":{\"id\":\"guid-1\","
            + "\"providerDisplayName\":\"AI Bot\","
            + "\"properties\":{\"Account\":{\"$type\":\"System.String\",\"$value\":\"bot@contoso.com\"}}}}";

    private static final String IDENTITIES = "{\"count\":1,\"value\":[{\"id\":\"guid-1\","
            + "\"properties\":{\"Mail\":{\"$type\":\"System.String\",\"$value\":\"bot@example.com\"}}}]}";

    @ParameterizedTest(name = "{0} as {1}")
    @CsvSource(textBlock = """
            # No account-level lookup: a token scoped to the event's organization is enough.
            https://dev.azure.com,                         contoso,           https://dev.azure.com/contoso,                 https://vssps.dev.azure.com/contoso
            https://dev.azure.com/contoso,                 contoso,           https://dev.azure.com/contoso,                 https://vssps.dev.azure.com/contoso
            https://contoso.visualstudio.com,              contoso,           https://contoso.visualstudio.com,              https://contoso.vssps.visualstudio.com
            https://tfs.example.com/tfs,                   DefaultCollection, https://tfs.example.com/tfs/DefaultCollection, https://tfs.example.com/tfs/DefaultCollection
            https://tfs.example.com/tfs/DefaultCollection, DefaultCollection, https://tfs.example.com/tfs/DefaultCollection, https://tfs.example.com/tfs/DefaultCollection
            # Without an owner (at startup and on save there is no event), the URL names the organization.
            https://dev.azure.com/contoso,                 ,                  https://dev.azure.com/contoso,                 https://vssps.dev.azure.com/contoso
            """)
    void getAuthenticatedUser_asksTheOrganizationOfTheEventOrTheUrl(
            String base, String owner, String connectionDataRoot, String identitiesRoot) {
        RestClient.Builder builder = RestClient.builder().baseUrl(base);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(connectionDataRoot + "/_apis/connectionData?api-version=6.0-preview.1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(IDENTITY, MediaType.APPLICATION_JSON));
        server.expect(requestTo(identitiesRoot + "/_apis/identities"
                        + "?identityIds=guid-1&queryMembership=None&api-version=6.0"))
                .andRespond(withSuccess(IDENTITIES, MediaType.APPLICATION_JSON));

        RepositoryUser user = new AzureDevopsApiClient(builder.build(), base, null).getAuthenticatedUser(owner);

        assertEquals(new RepositoryUser("guid-1", "bot@contoso.com", "AI Bot", "bot@example.com", null), user);
        server.verify();
    }

    @Test
    void getAuthenticatedUser_withoutOwnerOnBareDevAzureCom_failsWithoutAsking() {
        RestClient.Builder builder = RestClient.builder().baseUrl(URL);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AzureDevopsApiClient client = new AzureDevopsApiClient(builder.build(), URL, null);

        assertThrows(OwnerRequiredException.class, () -> client.getAuthenticatedUser(null));
        server.verify();
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"FORBIDDEN", "SERVICE_UNAVAILABLE"})
    void getAuthenticatedUser_fallsBackWhenTheEmailCannotBeRead(HttpStatus identitiesStatus) {
        // FORBIDDEN: the token may not read the email; SERVICE_UNAVAILABLE: reading it failed.
        String base = "https://dev.azure.com/contoso";
        RestClient.Builder builder = RestClient.builder().baseUrl(base);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(base + "/_apis/connectionData?api-version=6.0-preview.1"))
                .andRespond(withSuccess(IDENTITY, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://vssps.dev.azure.com/contoso/_apis/identities"
                        + "?identityIds=guid-1&queryMembership=None&api-version=6.0"))
                .andRespond(withStatus(identitiesStatus));

        RepositoryUser user = new AzureDevopsApiClient(builder.build(), base, null).getAuthenticatedUser("contoso");

        assertEquals("guid-1", user.id());
        assertEquals(RepositoryUser.FALLBACK_EMAIL, user.email());
        server.verify();
    }

    @Test
    void getAuthenticatedUser_failsWithoutAnIdentity() {
        String base = "https://dev.azure.com/contoso";
        RestClient.Builder builder = RestClient.builder().baseUrl(base);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(base + "/_apis/connectionData?api-version=6.0-preview.1"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThrows(IllegalStateException.class,
                () -> new AzureDevopsApiClient(builder.build(), base, null).getAuthenticatedUser("contoso"));
    }

    @Test
    void getAuthenticatedUser_failsWithoutAnOrganization() {
        AzureDevopsApiClient client = new AzureDevopsApiClient(null, URL, null);

        assertThrows(OwnerRequiredException.class, () -> client.getAuthenticatedUser(null));
        assertThrows(OwnerRequiredException.class, () -> client.getAuthenticatedUser(" "));
    }

    /** {@link AzureDevopsApiClient#getPullRequestDiff}, which diffs locally through the bound platform. */
    @Nested
    class PullRequestDiff {

        private static final String MERGE_BASE = "1111111111111111111111111111111111111111";
        private static final String TARGET_TIP = "2222222222222222222222222222222222222222";
        private static final String HEAD_SHA = "3333333333333333333333333333333333333333";
        private static final String OLD_HEAD = "4444444444444444444444444444444444444444";

        private final GitDiffService gitDiffService = mock(GitDiffService.class);

        /** The platform the client last built is bound to; the diff must run through it. */
        private AzureDevopsPlatform platform;

        /** A client bound to its platform, as {@link AzureDevopsProviderMetadata} builds it. */
        private AzureDevopsApiClient client(RestClient restClient) {
            AzureDevopsApiClient client = new AzureDevopsApiClient(restClient, URL, gitDiffService);
            platform = new AzureDevopsPlatform(URL, URL,
                    new HttpCredentials(null, "ado_pat"), null, client, TestPlatforms.USER_TTL, false);
            client.bindPlatform(platform);
            return client;
        }

        /** A client whose iterations request answers with the given JSON. */
        private AzureDevopsApiClient client(String iterationsJson) {
            RestClient.Builder builder = RestClient.builder().baseUrl(URL);
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder)
                    .ignoreExpectOrder(true).build();
            server.expect(manyTimes(), anything()).andRespond(request ->
                    withSuccess(iterationsJson, MediaType.APPLICATION_JSON).createResponse(request));
            return client(builder.build());
        }

        /** One iteration; a {@code null} commit leaves its ref out, as Azure DevOps does. */
        private static String iteration(long id, String mergeBase, String source, String target) {
            return "{\"id\":" + id
                    + ref("commonRefCommit", mergeBase)
                    + ref("sourceRefCommit", source)
                    + ref("targetRefCommit", target)
                    + "}";
        }

        private static String ref(String name, String commitId) {
            return commitId != null ? ",\"" + name + "\":{\"commitId\":\"" + commitId + "\"}" : "";
        }

        private static String iterations(String... iterations) {
            return "{\"count\":" + iterations.length + ",\"value\":[" + String.join(",", iterations) + "]}";
        }

        @Test
        void diffsTheLatestIterationsMergeBaseAgainstItsSourceHead() {
            // The target tip moves with unrelated commits; diffing against it would mix their
            // inverse into the patch. Both ends come from the latest (highest id) iteration.
            AzureDevopsApiClient client = client(iterations(
                    iteration(1, TARGET_TIP, OLD_HEAD, TARGET_TIP),
                    iteration(2, MERGE_BASE, HEAD_SHA, TARGET_TIP)));
            when(gitDiffService.diffCommits(platform, "contoso", "MyProject/my-service", MERGE_BASE, HEAD_SHA))
                    .thenReturn("diff --git a/x b/x\n");

            assertEquals("diff --git a/x b/x\n",
                    client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
        }

        @Test
        void picksTheLatestIterationByIdNotByPosition() {
            AzureDevopsApiClient client = client(iterations(
                    iteration(2, MERGE_BASE, HEAD_SHA, TARGET_TIP),
                    iteration(1, TARGET_TIP, OLD_HEAD, TARGET_TIP)));
            when(gitDiffService.diffCommits(platform, "contoso", "MyProject/my-service", MERGE_BASE, HEAD_SHA))
                    .thenReturn("diff");

            assertEquals("diff", client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
        }

        @Test
        void fallsBackToTheTargetTipWithoutAMergeBase() {
            AzureDevopsApiClient client = client(iterations(iteration(1, null, HEAD_SHA, TARGET_TIP)));
            when(gitDiffService.diffCommits(platform, "contoso", "MyProject/my-service", TARGET_TIP, HEAD_SHA))
                    .thenReturn("diff");

            assertEquals("diff", client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
        }

        @Test
        void returnsNullWithoutIterations() {
            AzureDevopsApiClient client = client(iterations());

            assertNull(client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
            verify(gitDiffService, never()).diffCommits(any(), anyString(), anyString(), any(), any());
        }

        @Test
        void returnsNullWhenTheIterationsRequestFails() {
            RestClient.Builder builder = RestClient.builder().baseUrl(URL);
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder)
                    .ignoreExpectOrder(true).build();
            server.expect(manyTimes(), anything()).andRespond(request ->
                    withServerError().createResponse(request));
            AzureDevopsApiClient client = client(builder.build());

            assertNull(client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
            verify(gitDiffService, never()).diffCommits(any(), anyString(), anyString(), any(), any());
        }

        @Test
        void refusesWithoutABoundPlatform() {
            // Without a platform there is no remote or credentials to fetch the commits through.
            AzureDevopsApiClient client = new AzureDevopsApiClient(null, URL, gitDiffService);

            assertThrows(IllegalStateException.class,
                    () -> client.getPullRequestDiff("contoso", "MyProject/my-service", 42L));
            verify(gitDiffService, never()).diffCommits(any(), anyString(), anyString(), any(), any());
        }
    }

    private static AzureDevopsApiClient clientReturningPullRequest(String extraJson, RestClient.Builder builder) {
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://dev.azure.com/contoso/MyProject/_apis/git/repositories/my-service"
                        + "/pullRequests/42?api-version=6.0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"status":"active","sourceRefName":"refs/heads/feature/fix",
                         "lastMergeSourceCommit":{"commitId":"abc123"},
                         "repository":{"id":"target-id","name":"my-service","project":{"name":"MyProject"}}%s}
                        """.formatted(extraJson), MediaType.APPLICATION_JSON));
        return new AzureDevopsApiClient(builder.build(), URL, null);
    }

    @Test
    void requiresAuthoritativePullRequestHead() {
        assertTrue(new AzureDevopsApiClient(RestClient.builder().build(), URL, null)
                .requiresAuthoritativePullRequestHead());
    }

    @Test
    void getPullRequestHead_withoutForkSourceKeepsTheCallersCoordinates() {
        AzureDevopsApiClient client = clientReturningPullRequest("", RestClient.builder().baseUrl(URL));

        assertEquals(new PullRequestHead("contoso", "MyProject/my-service", "feature/fix", "abc123"),
                client.getPullRequestHead("contoso", "MyProject/my-service", 42L, "refs/heads/feature/fix"));
    }

    @Test
    void getPullRequestHead_aForkSourceNamingTheTargetIsNoFork() {
        AzureDevopsApiClient client = clientReturningPullRequest("""
                ,"forkSource":{"name":"refs/heads/feature/fix","repository":{"id":"TARGET-ID","name":"x"}}""",
                RestClient.builder().baseUrl(URL));

        assertEquals(new PullRequestHead("contoso", "MyProject/my-service", "feature/fix", "abc123"),
                client.getPullRequestHead("contoso", "MyProject/my-service", 42L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_reportsAForkAsProjectAndRepositoryOfTheSameOrganization() {
        AzureDevopsApiClient client = clientReturningPullRequest("""
                ,"forkSource":{"name":"refs/heads/feature/fix","repository":{"id":"fork-id",
                 "name":"my-service-fork","project":{"name":"Contributor"}}}""", RestClient.builder().baseUrl(URL));

        assertEquals(new PullRequestHead("contoso", "Contributor/my-service-fork", "feature/fix", "abc123"),
                client.getPullRequestHead("contoso", "MyProject/my-service", 42L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_failsInsteadOfReportingTheTargetForAnIncompleteFork() {
        AzureDevopsApiClient client = clientReturningPullRequest("""
                ,"forkSource":{"name":"refs/heads/feature/fix","repository":{"id":"fork-id"}}""",
                RestClient.builder().baseUrl(URL));

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("contoso", "MyProject/my-service", 42L, "feature/fix"));
    }

    @Test
    void getPullRequestHead_failsForAnotherBranch() {
        AzureDevopsApiClient client = clientReturningPullRequest("", RestClient.builder().baseUrl(URL));

        assertThrows(IllegalStateException.class,
                () -> client.getPullRequestHead("contoso", "MyProject/my-service", 42L, "feature/other"));
    }
}
