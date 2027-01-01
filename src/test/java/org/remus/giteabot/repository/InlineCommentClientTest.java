package org.remus.giteabot.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.repository.azuredevops.AzureDevopsApiClient;
import org.remus.giteabot.repository.bitbucket.BitbucketApiClient;
import org.remus.giteabot.repository.gitea.GiteaApiClient;
import org.remus.giteabot.repository.github.GitHubApiClient;
import org.remus.giteabot.repository.gitlab.GitLabApiClient;
import org.remus.giteabot.repository.model.InlineComment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.response.DefaultResponseCreator;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** How each provider is asked to comment on lines and to offer their replacement. */
class InlineCommentClientTest {

    private static final String BASE_URL = "https://git.example.com";

    /** Replaces lines 10-12, the last of which the pull request did not change. */
    private static final InlineComment RANGE =
            new InlineComment("src/New.java", "src/Old.java", 10, 12, 11, 7, "Fix it", "one\ntwo");
    /** Replaces the added line 20. */
    private static final InlineComment LINE =
            new InlineComment("src/New.java", "src/Old.java", 20, 20, null, 5, "Fix it", "one");
    /** Offers no replacement. */
    private static final InlineComment PLAIN =
            new InlineComment("src/New.java", "src/Old.java", 12, 12, 11, 7, "Look here", null);

    /** Is about the renamed file as a whole. */
    private static final InlineComment FILE =
            new InlineComment("src/New.java", "src/Old.java", 1, 1, 1, 7, "Rename it", null, true);

    private RestClient.Builder builder;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
    }

    @Test
    void theFenceIsLongerThanAnyBacktickRunOfTheCode() {
        assertThat(LINE.body("suggestion")).isEqualTo("Fix it\n\n```suggestion\none\n```");
        assertThat(suggestion("```java\n````").body("suggestion"))
                .isEqualTo("Fix it\n\n`````suggestion\n```java\n````\n`````");
        assertThat(PLAIN.body("suggestion")).isEqualTo("Look here");
        assertThat(suggestion("").body("suggestion")).isEqualTo("Fix it\n\n```suggestion\n```");
        assertThat(suggestion("one\n").body("suggestion")).isEqualTo("Fix it\n\n```suggestion\none\n\n```");
    }

    @Test
    void gitHubPostsAllCommentsInOneReviewOfTheReviewedCommit() {
        server.expect(requestTo(BASE_URL + "/repos/acme/web/pulls/9/reviews"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.commit_id").value("abc"))
                .andExpect(jsonPath("$.event").value("COMMENT"))
                .andExpect(jsonPath("$.comments.length()").value(2))
                .andExpect(jsonPath("$.comments[0].path").value("src/New.java"))
                .andExpect(jsonPath("$.comments[0].start_line").value(10))
                .andExpect(jsonPath("$.comments[0].line").value(12))
                .andExpect(jsonPath("$.comments[0].side").value("RIGHT"))
                .andExpect(jsonPath("$.comments[0].body").value("Fix it\n\n```suggestion\none\ntwo\n```"))
                // GitHub refuses a start line equal to the line.
                .andExpect(jsonPath("$.comments[1].start_line").doesNotExist())
                .andExpect(jsonPath("$.comments[1].line").value(20))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        post(new GitHubApiClient(builder.build()));
    }

    @Test
    void gitLabReadsTheMergeRequestOnceAndCountsTheRangeBackFromTheLastLine() {
        expectMergeRequest();
        server.expect(requestTo(BASE_URL + "/api/v4/projects/acme%2Fweb/merge_requests/9/discussions"))
                .andExpect(jsonPath("$.body").value("Fix it\n\n```suggestion:-2+0\none\ntwo\n```"))
                .andExpect(jsonPath("$.position.old_path").value("src/Old.java"))
                .andExpect(jsonPath("$.position.new_path").value("src/New.java"))
                .andExpect(jsonPath("$.position.old_line").value(11))
                .andExpect(jsonPath("$.position.new_line").value(12))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/api/v4/projects/acme%2Fweb/merge_requests/9/discussions"))
                .andExpect(jsonPath("$.body").value("Fix it\n\n```suggestion:-0+0\none\n```"))
                .andExpect(jsonPath("$.position.old_line").doesNotExist())
                .andExpect(jsonPath("$.position.new_line").value(20))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        post(new GitLabApiClient(builder.build()));
    }

    @Test
    void bitbucketNamesTheFirstLineOfARange() {
        String url = BASE_URL + "/repositories/acme/web/pullrequests/9/comments";
        server.expect(requestTo(url))
                .andExpect(jsonPath("$.inline.path").value("src/New.java"))
                .andExpect(jsonPath("$.inline.start_to").value(10))
                .andExpect(jsonPath("$.inline.to").value(12))
                .andExpect(jsonPath("$.content.raw").value("Fix it\n\n```suggestion\none\ntwo\n```"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(url))
                .andExpect(jsonPath("$.inline.start_to").doesNotExist())
                .andExpect(jsonPath("$.inline.to").value(20))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        post(new BitbucketApiClient(builder.build(), BASE_URL));
    }

    @Test
    void azureDevopsSpansTheThreadOverTheReplacedText() {
        server.expect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.threadContext.filePath").value("/src/New.java"))
                .andExpect(jsonPath("$.threadContext.rightFileStart.line").value(10))
                .andExpect(jsonPath("$.threadContext.rightFileStart.offset").value(1))
                .andExpect(jsonPath("$.threadContext.rightFileEnd.line").value(12))
                .andExpect(jsonPath("$.threadContext.rightFileEnd.offset").value(8))
                .andExpect(jsonPath("$.comments[0].content").value("Fix it\n\n```suggestion\none\ntwo\n```"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), BASE_URL, null)
                .postInlineComments("contoso", "MyProject/web", 9L, "abc", List.of(RANGE));
        server.verify();
    }

    @Test
    void giteaCommentsOnTheLastLineAndHasNoSuggestions() {
        GiteaApiClient gitea = new GiteaApiClient(builder.build());
        server.expect(requestTo(BASE_URL + "/api/v1/repos/acme/web/pulls/9/reviews"))
                .andExpect(jsonPath("$.commit_id").value("abc"))
                .andExpect(jsonPath("$.event").value("COMMENT"))
                .andExpect(jsonPath("$.comments[0].path").value("src/New.java"))
                .andExpect(jsonPath("$.comments[0].new_position").value(12))
                .andExpect(jsonPath("$.comments[0].body").value("Look here"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(gitea.supportsInlineSuggestions()).isFalse();
        assertThat(gitea.postInlineComments("acme", "web", 9L, "abc", List.of(PLAIN))).containsExactly(PLAIN);
        assertThatThrownBy(() -> gitea.postInlineComments("acme", "web", 9L, "abc", List.of(LINE)))
                .isInstanceOf(UnsupportedOperationException.class);
        server.verify();
    }

    @Test
    void gitHubPostsCommentsOnFilesOutsideTheReview() {
        server.expect(requestTo(BASE_URL + "/repos/acme/web/pulls/9/reviews"))
                .andExpect(jsonPath("$.comments.length()").value(1))
                .andExpect(jsonPath("$.comments[0].line").value(20))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        String url = BASE_URL + "/repos/acme/web/pulls/9/comments";
        server.expect(requestTo(url)).andRespond(withBadRequest());
        server.expect(requestTo(url))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.commit_id").value("abc"))
                .andExpect(jsonPath("$.path").value("src/New.java"))
                .andExpect(jsonPath("$.subject_type").value("file"))
                .andExpect(jsonPath("$.line").doesNotExist())
                .andExpect(jsonPath("$.body").value("Rename it"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        InlineComment refused = new InlineComment("a.md", "a.md", 1, 1, 1, 1, "Refused", null, true);

        assertThat(new GitHubApiClient(builder.build())
                .postInlineComments("acme", "web", 9L, "abc", List.of(refused, FILE, LINE)))
                .containsExactly(LINE, FILE);
        server.verify();
    }

    @Test
    void gitHubPostsNoReviewWhenAllCommentsAreOnFiles() {
        server.expect(requestTo(BASE_URL + "/repos/acme/web/pulls/9/comments"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(new GitHubApiClient(builder.build())
                .postInlineComments("acme", "web", 9L, "abc", List.of(FILE))).containsExactly(FILE);
        server.verify();
    }

    @Test
    void gitLabCommentsOnAFileWithoutLines() {
        expectMergeRequest();
        server.expect(requestTo(BASE_URL + "/api/v4/projects/acme%2Fweb/merge_requests/9/discussions"))
                .andExpect(jsonPath("$.body").value("Rename it"))
                .andExpect(jsonPath("$.position.position_type").value("file"))
                .andExpect(jsonPath("$.position.old_path").value("src/Old.java"))
                .andExpect(jsonPath("$.position.new_path").value("src/New.java"))
                .andExpect(jsonPath("$.position.old_line").doesNotExist())
                .andExpect(jsonPath("$.position.new_line").doesNotExist())
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new GitLabApiClient(builder.build()).postInlineComments("acme", "web", 9L, "abc", List.of(FILE));
        server.verify();
    }

    @Test
    void bitbucketCommentsOnAFileWithoutLines() {
        server.expect(requestTo(BASE_URL + "/repositories/acme/web/pullrequests/9/comments"))
                .andExpect(jsonPath("$.inline.path").value("src/New.java"))
                .andExpect(jsonPath("$.inline.length()").value(1))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new BitbucketApiClient(builder.build(), BASE_URL).postInlineComments("acme", "web", 9L, "abc", List.of(FILE));
        server.verify();
    }

    @Test
    void azureDevopsCommentsOnAFileWithoutLines() {
        server.expect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.threadContext.filePath").value("/src/New.java"))
                .andExpect(jsonPath("$.threadContext.rightFileStart").doesNotExist())
                .andExpect(jsonPath("$.threadContext.rightFileEnd").doesNotExist())
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON));

        new AzureDevopsApiClient(builder.build(), BASE_URL, null)
                .postInlineComments("contoso", "MyProject/web", 9L, "abc", List.of(FILE));
        server.verify();
    }

    @Test
    void giteaCommentsOnALineOfTheFile() {
        server.expect(requestTo(BASE_URL + "/api/v1/repos/acme/web/pulls/9/reviews"))
                .andExpect(jsonPath("$.comments[0].path").value("src/New.java"))
                .andExpect(jsonPath("$.comments[0].new_position").value(1))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        new GiteaApiClient(builder.build()).postInlineComments("acme", "web", 9L, "abc", List.of(FILE));
        server.verify();
    }

    @Test
    void azureDevopsReportsACommentItCouldNotPost() {
        server.expect(method(HttpMethod.POST)).andRespond(withBadRequest());

        assertThat(new AzureDevopsApiClient(builder.build(), BASE_URL, null)
                .postInlineComments("contoso", "MyProject/web", 9L, "abc", List.of(RANGE))).isEmpty();
        server.verify();
    }

    @Test
    void gitHubResolvesThreadsThroughGraphQl() {
        String url = BASE_URL + "/graphql";
        server.expect(requestTo(url))
                .andExpect(jsonPath("$.variables.owner").value("acme"))
                .andExpect(jsonPath("$.variables.number").value(9))
                .andRespond(json("""
                        {"data":{"repository":{"pullRequest":{"reviewThreads":{
                          "pageInfo":{"hasNextPage":true,"endCursor":"next"},
                          "nodes":[{"id":"T1","isResolved":false,"comments":{"nodes":[{"body":"mine"}]}},
                                   {"id":"T2","isResolved":true,"comments":{"nodes":[{"body":"mine"}]}},
                                   {"id":"T3","isResolved":false,"comments":{"nodes":[{"body":"other"}]}}]}}}}}"""));
        server.expect(requestTo(url)).andExpect(jsonPath("$.variables.cursor").value("next"))
                .andRespond(json("""
                        {"data":{"repository":{"pullRequest":{"reviewThreads":{
                          "pageInfo":{"hasNextPage":false,"endCursor":null},
                          "nodes":[{"id":"T4","isResolved":false,"comments":{"nodes":[{"body":"mine"}]}}]}}}}}"""));
        server.expect(requestTo(url)).andExpect(jsonPath("$.variables.threadId").value("T1"))
                .andRespond(json("{\"data\":{}}"));
        server.expect(requestTo(url)).andRespond(json("""
                {"data":null,"errors":[{"message":"Resource not accessible"}]}"""));
        GitHubApiClient gitHub = new GitHubApiClient(builder.build());

        assertThat(openThreads(gitHub)).containsExactly("T1", "T4");
        gitHub.resolveInlineThread("acme", "web", 9L, "T1");
        assertThatThrownBy(() -> gitHub.resolveInlineThread("acme", "web", 9L, "T4"))
                .hasMessageContaining("Resource not accessible");
        server.verify();
    }

    @Test
    void gitHubEnterpriseHasItsGraphQlApiNextToTheRestApi() {
        RestClient.Builder enterprise = RestClient.builder().baseUrl(BASE_URL + "/api/v3");
        MockRestServiceServer enterpriseServer = MockRestServiceServer.bindTo(enterprise).build();
        enterpriseServer.expect(requestTo(BASE_URL + "/api/graphql")).andRespond(json("{\"data\":{}}"));

        new GitHubApiClient(enterprise.build(), false).resolveInlineThread("acme", "web", 9L, "T1");
        enterpriseServer.verify();
    }

    @Test
    void gitLabResolvesDiscussions() {
        String url = BASE_URL + "/api/v4/projects/acme%2Fweb/merge_requests/9/discussions";
        server.expect(requestTo(url + "?per_page=100&page=1")).andRespond(json("""
                [{"id":"d1","notes":[{"body":"mine","resolvable":true,"resolved":false},{"body":"reply"}]},
                 {"id":"d2","notes":[{"body":"mine","resolvable":true,"resolved":true}]},
                 {"id":"d3","notes":[{"body":"mine","resolvable":false}]},
                 {"id":"d4","notes":[{"body":"other","resolvable":true,"resolved":false},{"body":"mine"}]}]"""));
        server.expect(requestTo(url + "/d1")).andExpect(method(HttpMethod.PUT))
                .andExpect(jsonPath("$.resolved").value(true)).andRespond(json("{}"));
        GitLabApiClient gitLab = new GitLabApiClient(builder.build());

        assertThat(openThreads(gitLab)).containsExactly("d1");
        gitLab.resolveInlineThread("acme", "web", 9L, "d1");
        server.verify();
    }

    @Test
    void bitbucketResolvesTheFirstCommentOfAThread() {
        String url = BASE_URL + "/repositories/acme/web/pullrequests/9/comments";
        server.expect(requestTo(url + "?pagelen=100&page=1")).andRespond(json("""
                {"next":"…","values":[{"id":1,"inline":{},"content":{"raw":"mine"}},
                 {"id":2,"inline":{},"content":{"raw":"mine"},"parent":{"id":1}},
                 {"id":3,"inline":{},"content":{"raw":"mine"},"resolution":{"type":"x"}},
                 {"id":4,"content":{"raw":"mine"}}]}"""));
        server.expect(requestTo(url + "?pagelen=100&page=2")).andRespond(json("""
                {"values":[{"id":5,"inline":{},"content":{"raw":"mine"}}]}"""));
        server.expect(requestTo(url + "/5/resolve")).andExpect(method(HttpMethod.POST)).andRespond(json("{}"));
        BitbucketApiClient bitbucket = new BitbucketApiClient(builder.build(), BASE_URL);

        assertThat(openThreads(bitbucket)).containsExactly("1", "5");
        bitbucket.resolveInlineThread("acme", "web", 9L, "5");
        server.verify();
    }

    @Test
    void giteaResolvesReviewComments() {
        String url = BASE_URL + "/api/v1/repos/acme/web/pulls";
        server.expect(requestTo(url + "/9/reviews?limit=50&page=1")).andRespond(json("""
                [{"id":3,"comments_count":2},{"id":4,"comments_count":0}]"""));
        server.expect(requestTo(url + "/9/reviews/3/comments")).andRespond(json("""
                [{"id":7,"body":"mine","resolver":null},{"id":8,"body":"mine","resolver":{"id":1}}]"""));
        server.expect(requestTo(url + "/9/reviews?limit=50&page=2")).andRespond(json("[]"));
        server.expect(requestTo(url + "/comments/7/resolve")).andExpect(method(HttpMethod.POST))
                .andRespond(withNoContent());
        GiteaApiClient gitea = new GiteaApiClient(builder.build());

        assertThat(openThreads(gitea)).containsExactly("7");
        gitea.resolveInlineThread("acme", "web", 9L, "7");
        server.verify();
    }

    @Test
    void azureDevopsMarksThreadsAsFixed() {
        server.expect(method(HttpMethod.GET)).andRespond(json("""
                {"value":[{"id":1,"status":"active","threadContext":{},"comments":[{"content":"mine"}]},
                 {"id":2,"status":"closed","threadContext":{},"comments":[{"content":"mine"}]},
                 {"id":3,"status":"active","comments":[{"content":"mine"}]}]}"""));
        server.expect(method(HttpMethod.PATCH))
                .andExpect(requestTo(containsString("/pullRequests/9/threads/1?")))
                .andExpect(jsonPath("$.status").value("fixed")).andRespond(json("{}"));
        AzureDevopsApiClient azure = new AzureDevopsApiClient(builder.build(), BASE_URL, null);

        assertThat(azure.findOpenInlineThreads("contoso", "MyProject/web", 9L, "mine"::equals)).containsExactly("1");
        azure.resolveInlineThread("contoso", "MyProject/web", 9L, "1");
        server.verify();
    }

    private static List<String> openThreads(RepositoryApiClient client) {
        return client.findOpenInlineThreads("acme", "web", 9L, "mine"::equals);
    }

    private static DefaultResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }

    @Test
    void aRefusedCommentDoesNotStopTheOthers() {
        String url = BASE_URL + "/repositories/acme/web/pullrequests/9/comments";
        server.expect(requestTo(url)).andRespond(withBadRequest());
        server.expect(requestTo(url)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(new BitbucketApiClient(builder.build(), BASE_URL)
                .postInlineComments("acme", "web", 9L, "abc", List.of(RANGE, PLAIN))).containsExactly(PLAIN);
        server.verify();
    }

    private void expectMergeRequest() {
        server.expect(requestTo(BASE_URL + "/api/v4/projects/acme%2Fweb/merge_requests/9"))
                .andRespond(withSuccess("""
                        {"diff_refs":{"base_sha":"b","head_sha":"h","start_sha":"s"}}""",
                        MediaType.APPLICATION_JSON));
    }

    private void post(RepositoryApiClient client) {
        assertThat(client.supportsInlineSuggestions()).isTrue();
        assertThat(client.postInlineComments("acme", "web", 9L, "abc", List.of(RANGE, LINE)))
                .containsExactly(RANGE, LINE);
        server.verify();
    }

    private static InlineComment suggestion(String replacement) {
        return new InlineComment("a.md", "a.md", 1, 1, null, 1, "Fix it", replacement);
    }
}
