package org.remus.giteabot.review.structured;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.azuredevops.AzureDevopsApiClient;
import org.remus.giteabot.repository.azuredevops.AzureDevopsPlatform;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.RepositoryUser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReviewLinkStylesTest {

    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final ReviewLinkStyle.FileRef REF =
            new ReviewLinkStyle.FileRef("src/Foo.java", null, 10, 12);

    /** A platform at {@code url} whose bot account is {@code account}. */
    private static RepositoryPlatform platformFor(RepositoryUser account) {
        return platformFor(TestPlatforms.URL, TestPlatforms.URL, mock(RepositoryApiClient.class), account);
    }

    /** A platform over {@code client}, talking to {@code url}, with {@code account} as the bot. */
    private static RepositoryPlatform platformFor(String url, String cloneUrl, RepositoryApiClient client,
                                                  RepositoryUser account) {
        when(client.getAuthenticatedUser(any())).thenReturn(account);
        RepositoryPlatform platform = new RepositoryPlatform(url, cloneUrl,
                new HttpCredentials(null, "token"), null, client, TestPlatforms.USER_TTL, false) {
        };
        platform.getUser(null);
        return platform;
    }

    @Test
    void githubLinkIsDerivedFromTheWebBaseUrl() {
        ReviewLinkStyle style = ReviewLinkStyles.forProvider(RepositoryType.GITHUB,
                platformFor(TestPlatforms.USER), "acme", "app", SHA);

        assertEquals(TestPlatforms.URL + "/acme/app/blob/" + SHA + "/src/Foo.java#L10-L12", style.fileUrl(REF));
    }

    @Test
    void githubLinkUsesThePublicAddressWhenTheBotTalksToAnInternalOne() {
        RepositoryPlatform internal = platformFor("http://github:8080", "http://github:8080",
                mock(RepositoryApiClient.class),
                new RepositoryUser("42", "ai-bot", null, null, "https://github.example.com/ai-bot"));

        ReviewLinkStyle style = ReviewLinkStyles.forProvider(RepositoryType.GITHUB, internal, "acme", "app", SHA);

        assertEquals("https://github.example.com/acme/app/blob/" + SHA + "/src/Foo.java#L10-L12",
                style.fileUrl(REF));
    }

    @Test
    void githubLinkFallsBackToTheIntegrationUrlWithoutAProfilePage() {
        RepositoryPlatform platform = platformFor("http://git.internal", "http://git.internal",
                mock(RepositoryApiClient.class), TestPlatforms.USER);

        ReviewLinkStyle style = ReviewLinkStyles.forProvider(RepositoryType.GITHUB, platform, "acme", "app", SHA);

        assertEquals("http://git.internal/acme/app/blob/" + SHA + "/src/Foo.java#L10-L12", style.fileUrl(REF));
    }

    @Test
    void azureLinkComesFromThePlatform() {
        AzureDevopsPlatform platform = new AzureDevopsPlatform("https://dev.azure.com", "https://dev.azure.com",
                new HttpCredentials(null, "pat"), null, mock(AzureDevopsApiClient.class), TestPlatforms.USER_TTL, false);

        ReviewLinkStyle style = ReviewLinkStyles.forProvider(RepositoryType.AZURE_DEVOPS,
                platform, "contoso", "MyProject/my-service", SHA);

        assertEquals("https://dev.azure.com/contoso/MyProject/_git/my-service?path=/src/Foo.java&version=GC" + SHA
                        + "&line=10&lineEnd=13&lineStartColumn=1&lineEndColumn=1&lineStyle=plain&_a=contents",
                style.fileUrl(REF));
    }

    @Test
    void azureLinkIsPlainTextWhenTheRepositoryCannotBeAddressed() {
        AzureDevopsPlatform platform = new AzureDevopsPlatform("https://dev.azure.com", "https://dev.azure.com",
                new HttpCredentials(null, "pat"), null, mock(AzureDevopsApiClient.class), TestPlatforms.USER_TTL, false);

        assertNull(ReviewLinkStyles.forProvider(RepositoryType.AZURE_DEVOPS,
                platform, "contoso", "my-service", SHA).fileUrl(REF));
    }

    @Test
    void unknownRevisionOrPlatformDisablesLinks() {
        assertSame(ReviewLinkStyle.NONE, ReviewLinkStyles.forProvider(RepositoryType.GITHUB,
                platformFor(TestPlatforms.USER), "acme", "app", null));
        assertSame(ReviewLinkStyle.NONE, ReviewLinkStyles.forProvider(RepositoryType.GITHUB,
                null, "acme", "app", SHA));
    }
}
