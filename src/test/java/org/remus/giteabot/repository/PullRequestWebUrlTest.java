package org.remus.giteabot.repository;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.repository.azuredevops.AzureDevopsApiClient;
import org.remus.giteabot.repository.azuredevops.AzureDevopsPlatform;
import org.remus.giteabot.repository.bitbucket.BitbucketApiClient;
import org.remus.giteabot.repository.bitbucket.BitbucketPlatform;
import org.remus.giteabot.repository.gitea.GiteaApiClient;
import org.remus.giteabot.repository.gitea.GiteaPlatform;
import org.remus.giteabot.repository.github.GitHubApiClient;
import org.remus.giteabot.repository.github.GitHubPlatform;
import org.remus.giteabot.repository.gitlab.GitLabApiClient;
import org.remus.giteabot.repository.gitlab.GitLabPlatform;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.PullRequestCommentKind;
import org.remus.giteabot.repository.model.RepositoryUser;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.repository.model.PullRequestCommentKind.INLINE_COMMENT;
import static org.remus.giteabot.repository.model.PullRequestCommentKind.PR_COMMENT;
import static org.remus.giteabot.repository.model.PullRequestCommentKind.REVIEW;

/** Browser links to pull requests and their comments, per provider. */
class PullRequestWebUrlTest {

    private static final HttpCredentials CREDENTIALS = new HttpCredentials(null, "token");

    private static GiteaPlatform gitea(String cloneUrl) {
        return new GiteaPlatform(cloneUrl + "/api/v1", cloneUrl, CREDENTIALS, null,
                mock(GiteaApiClient.class), null, TestPlatforms.USER_TTL, false);
    }

    private static GitHubPlatform github(String cloneUrl) {
        return new GitHubPlatform("https://api.github.com", cloneUrl, CREDENTIALS, null,
                mock(GitHubApiClient.class), TestPlatforms.USER_TTL, false);
    }

    private static GitLabPlatform gitlab() {
        return new GitLabPlatform("https://gitlab.com/api/v4", "https://gitlab.com", CREDENTIALS, null,
                mock(GitLabApiClient.class), TestPlatforms.USER_TTL, false);
    }

    private static BitbucketPlatform bitbucket() {
        return new BitbucketPlatform("https://api.bitbucket.org/2.0", "https://bitbucket.org", CREDENTIALS,
                null, mock(BitbucketApiClient.class), TestPlatforms.USER_TTL, false);
    }

    private static AzureDevopsPlatform azure(String cloneUrl) {
        return new AzureDevopsPlatform("https://dev.azure.com", cloneUrl, CREDENTIALS, null,
                mock(AzureDevopsApiClient.class), TestPlatforms.USER_TTL, false);
    }

    /** An account whose profile page is {@code webUrl}; its host is the address users reach the bot at. */
    private static RepositoryUser accountWithProfilePage(String webUrl) {
        return new RepositoryUser("17", "ai_bot", null, null, webUrl);
    }

    /**
     * A Gitea platform talking to {@code internalUrl}, its bot account already resolved from the
     * profile page {@code webUrl}, as the startup warm-up does before any link is built.
     */
    private static GiteaPlatform giteaAt(String internalUrl, String webUrl) {
        GiteaApiClient client = mock(GiteaApiClient.class);
        when(client.getAuthenticatedUser(any())).thenReturn(accountWithProfilePage(webUrl));
        GiteaPlatform platform = new GiteaPlatform(internalUrl, internalUrl, CREDENTIALS, null, client, null,
                TestPlatforms.USER_TTL, false);
        platform.getUser("acme");
        return platform;
    }

    @Test
    void linksFollowThePublicAddressTheProfilePageReveals() {
        // The bot reaches Gitea internally; users reach it through a reverse proxy.
        GiteaPlatform platform = giteaAt("http://gitea:3000", "https://git.example.com/ai_bot");

        assertThat(platform.getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://git.example.com/acme/web/pulls/5");
        assertThat(platform.getIssueWebUrl("acme", "web", 7L))
                .contains("https://git.example.com/acme/web/issues/7");
        assertThat(platform.getCommentWebUrl("acme", "web", 5L, PR_COMMENT, "11"))
                .contains("https://git.example.com/acme/web/pulls/5#issuecomment-11");
        assertThat(platform.findWebBaseUrl()).isEqualTo("https://git.example.com");
        // The API and Git remotes keep using the address the bot itself reaches Gitea at.
        assertThat(platform.getRepositoryRemote("acme", "web")).isEqualTo("http://gitea:3000/acme/web.git");
    }

    @Test
    void theAccountDecidesTheAddressAndIsAskedForOnce() {
        GiteaApiClient client = mock(GiteaApiClient.class);
        when(client.getAuthenticatedUser(any())).thenReturn(new RepositoryUser("17", "ai_bot", null, null,
                "https://git.example.com/ai_bot"));
        GiteaPlatform platform = new GiteaPlatform("http://gitea:3000", "http://gitea:3000", CREDENTIALS,
                null, client, null, TestPlatforms.USER_TTL, false);

        // Until the account is known there is nothing to learn from it, and no request is made.
        assertThat(platform.findWebBaseUrl()).isEqualTo("http://gitea:3000");
        platform.getUser("acme");

        assertThat(platform.findWebBaseUrl()).isEqualTo("https://git.example.com");
        assertThat(platform.getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://git.example.com/acme/web/pulls/5");
        assertThat(platform.getIssueWebUrl("acme", "web", 7L))
                .contains("https://git.example.com/acme/web/issues/7");
        verify(client, times(1)).getAuthenticatedUser(any());
    }

    @Test
    void linksKeepTheIntegrationUrlWithoutAProfilePage() {
        assertThat(giteaAt("http://gitea:3000", null).getPullRequestWebUrl("acme", "web", 5L))
                .contains("http://gitea:3000/acme/web/pulls/5");
        assertThat(giteaAt("http://gitea:3000", "https://user:secret@git.example.com/ai_bot")
                .getPullRequestWebUrl("acme", "web", 5L))
                .contains("http://gitea:3000/acme/web/pulls/5");
        assertThat(giteaAt("http://gitea:3000", "not a url").findWebBaseUrl()).isEqualTo("http://gitea:3000");
    }

    @Test
    void linksKeepTheSubPathOfAProviderMountedBelowTheDomain() {
        // Gitea's ROOT_URL https://example.com/gitea/, reached internally without the prefix.
        GiteaPlatform platform = giteaAt("http://gitea:3000", "https://example.com/gitea/ai_bot");

        assertThat(platform.findWebBaseUrl()).isEqualTo("https://example.com/gitea");
        assertThat(platform.getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://example.com/gitea/acme/web/pulls/5");
    }

    @Test
    void linksKeepTheSubPathOfAGitLabRelativeUrlRoot() {
        GitLabApiClient client = mock(GitLabApiClient.class);
        when(client.getAuthenticatedUser(any())).thenReturn(accountWithProfilePage("https://example.com/gitlab/ai_bot"));
        GitLabPlatform platform = new GitLabPlatform("https://example.com/gitlab/api/v4", "https://example.com/gitlab",
                CREDENTIALS, null, client, TestPlatforms.USER_TTL, false);
        platform.getUser("acme");

        assertThat(platform.getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://example.com/gitlab/acme/web/-/merge_requests/5");
    }

    @Test
    void theProfilePageOfABitbucketAccountNamesTheHostOnly() {
        // Bitbucket's profile page ends in a slash after the account id; every platform reads
        // the profile page the same way, so any platform serves to check it.
        assertThat(giteaAt("http://gitea:3000", "https://bitbucket.org/%7B557058:abc%7D/").findWebBaseUrl())
                .isEqualTo("https://bitbucket.org");
    }

    @Test
    void theProfilePageKeepsThePortOfAPublicAddressThatHasOne() {
        assertThat(giteaAt("http://gitea:3000", "https://git.example.com:8443/ai_bot")
                .findWebBaseUrl())
                .isEqualTo("https://git.example.com:8443");
    }

    @Test
    void pullRequestLinksFollowEachProvidersPath() {
        assertThat(gitea("https://git.example/").getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://git.example/acme/web/pulls/5");
        assertThat(github("https://github.com").getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://github.com/acme/web/pull/5");
        assertThat(gitlab().getPullRequestWebUrl("group/sub", "web", 5L))
                .contains("https://gitlab.com/group/sub/web/-/merge_requests/5");
        assertThat(bitbucket().getPullRequestWebUrl("acme", "web", 5L))
                .contains("https://bitbucket.org/acme/web/pull-requests/5");
    }

    @Test
    void commitLinksFollowEachProvidersPath() {
        String sha = "0123456789abcdef0123456789abcdef01234567";
        assertThat(gitea("https://git.example/").getCommitWebUrl("acme", "web", sha))
                .contains("https://git.example/acme/web/commit/" + sha);
        assertThat(github("https://github.com").getCommitWebUrl("acme", "web", sha))
                .contains("https://github.com/acme/web/commit/" + sha);
        assertThat(gitlab().getCommitWebUrl("group/sub", "web", sha))
                .contains("https://gitlab.com/group/sub/web/-/commit/" + sha);
        assertThat(bitbucket().getCommitWebUrl("acme", "web", sha))
                .contains("https://bitbucket.org/acme/web/commits/" + sha);
        assertThat(azure("https://dev.azure.com").getCommitWebUrl("contoso", "MyProject/my-service", sha))
                .contains("https://dev.azure.com/contoso/MyProject/_git/my-service/commit/" + sha);
    }

    @Test
    void commitLinksNeedAHexadecimalCommitId() {
        GiteaPlatform platform = gitea("https://git.example/");
        assertThat(platform.getCommitWebUrl("acme", "web", null)).isEmpty();
        assertThat(platform.getCommitWebUrl("acme", "web", "abc")).isEmpty();
        assertThat(platform.getCommitWebUrl("acme", "web", "main?x=<script>")).isEmpty();
        assertThat(platform.getCommitWebUrl("acme", "web", "abc1234")).contains("https://git.example/acme/web/commit/abc1234");
    }

    @Test
    void issueLinksExistOnlyWhereTheIssuePageIsKnown() {
        assertThat(gitea("https://git.example/").getIssueWebUrl("acme", "web", 7L))
                .contains("https://git.example/acme/web/issues/7");
        assertThat(github("https://github.com").getIssueWebUrl("acme", "web", 7L))
                .contains("https://github.com/acme/web/issues/7");
        assertThat(gitlab().getIssueWebUrl("group/sub", "web", 7L))
                .contains("https://gitlab.com/group/sub/web/-/issues/7");
        assertThat(bitbucket().getIssueWebUrl("acme", "web", 7L)).isEmpty();
        assertThat(azure("https://dev.azure.com").getIssueWebUrl("contoso", "MyProject/my-service", 7L)).isEmpty();
        assertThat(github("https://github.com").getIssueWebUrl("acme", "web", null)).isEmpty();
    }

    @Test
    void azureDevOpsPullRequestsLiveBelowTheGitPage() {
        assertThat(azure("https://dev.azure.com").getPullRequestWebUrl("contoso", "MyProject/my-service", 5L))
                .contains("https://dev.azure.com/contoso/MyProject/_git/my-service/pullrequest/5");
        // A clone base already scoped to the organization does not repeat it.
        assertThat(azure("https://contoso.visualstudio.com")
                .getPullRequestWebUrl("contoso", "MyProject/my-service", 5L))
                .contains("https://contoso.visualstudio.com/MyProject/_git/my-service/pullrequest/5");
        assertThat(azure("https://dev.azure.com").getPullRequestWebUrl("contoso", "My Project/my-service", 5L))
                .contains("https://dev.azure.com/contoso/My%20Project/_git/my-service/pullrequest/5");
    }

    @Test
    void commentAnchorsAreOnlyBuiltWhereTheyAreKnown() {
        GitHubPlatform github = github("https://github.com");
        assertThat(github.getCommentWebUrl("acme", "web", 5L, PR_COMMENT, "11"))
                .contains("https://github.com/acme/web/pull/5#issuecomment-11");
        assertThat(github.getCommentWebUrl("acme", "web", 5L, INLINE_COMMENT, "11"))
                .contains("https://github.com/acme/web/pull/5#discussion_r11");
        assertThat(github.getCommentWebUrl("acme", "web", 5L, REVIEW, "11"))
                .contains("https://github.com/acme/web/pull/5#pullrequestreview-11");

        GiteaPlatform gitea = gitea("https://git.example");
        assertThat(gitea.getCommentWebUrl("acme", "web", 5L, INLINE_COMMENT, "11"))
                .contains("https://git.example/acme/web/pulls/5#issuecomment-11");
        assertThat(gitea.getCommentWebUrl("acme", "web", 5L, REVIEW, "11")).isEmpty();
        assertThat(gitea.getCommentWebUrl("acme", "web", 5L, PR_COMMENT, "thread:11")).isEmpty();
        assertThat(gitea.getCommentWebUrl("acme", "web", 5L, null, "11")).isEmpty();

        assertThat(gitlab().getCommentWebUrl("group", "web", 5L, PR_COMMENT, "11"))
                .contains("https://gitlab.com/group/web/-/merge_requests/5#note_11");
        assertThat(bitbucket().getCommentWebUrl("acme", "web", 5L, INLINE_COMMENT, "11"))
                .contains("https://bitbucket.org/acme/web/pull-requests/5#comment-11");
    }

    @Test
    void azureDevOpsAnchorsEveryCommentKindByItsThread() {
        AzureDevopsPlatform azure = azure("https://dev.azure.com");
        String pullRequest = "https://dev.azure.com/contoso/MyProject/_git/my-service/pullrequest/5";
        for (PullRequestCommentKind kind : PullRequestCommentKind.values()) {
            assertThat(azure.getCommentWebUrl("contoso", "MyProject/my-service", 5L, kind, "42/1"))
                    .contains(pullRequest + "#42");
        }
        assertThat(azure.getCommentWebUrl("contoso", "MyProject/my-service", 5L, PR_COMMENT, "x/1"))
                .isEmpty();
    }

    @Test
    void incompleteCoordinatesHaveNoLinks() {
        GitHubPlatform github = github("https://github.com");
        assertThat(github.getPullRequestWebUrl("acme", "web", null)).isEmpty();
        assertThat(github.getPullRequestWebUrl(null, "web", 5L)).isEmpty();
        assertThat(github.getCommentWebUrl("acme", "web", null, PR_COMMENT, "11")).isEmpty();
        assertThat(azure("https://dev.azure.com").getPullRequestWebUrl("contoso", "no-project", 5L))
                .isEmpty();
        // The default platform knows no pull request page.
        assertThat(TestPlatforms.of(mock(RepositoryApiClient.class)).getPullRequestWebUrl("acme", "web", 5L))
                .isEqualTo(Optional.empty());
    }

    @Test
    void aCredentialBearingCloneBaseYieldsNoLink() {
        assertThat(github("https://user:secret@github.com").getPullRequestWebUrl("acme", "web", 5L))
                .isEmpty();
    }
}
