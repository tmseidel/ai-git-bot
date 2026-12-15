package org.remus.giteabot.repository.gitea;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.SshCredentials;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GiteaPlatformTest {

    private static GiteaPlatform httpPlatform(String cloneUrl) {
        return new GiteaPlatform("https://gitea.example.com", cloneUrl,
                new HttpCredentials(null, "gitea-token"), null, new GiteaApiClient(null), null, TestPlatforms.USER_TTL, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://gitea.example.com", "HTTPS://gitea.example.com"})
    void getRepositoryRemote_buildsCompleteHttpUrlForACaseInsensitiveHttpScheme(String cloneUrl) {
        assertEquals("https://gitea.example.com/owner/repo.git",
                httpPlatform(cloneUrl).getRepositoryRemote("owner", "repo"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://user:secret@gitea.example.com", "ftp://gitea.example.com"})
    void getRepositoryRemote_rejectsCredentialBearingOrNonHttpBase(String cloneUrl) {
        GiteaPlatform platform = httpPlatform(cloneUrl);

        assertThrows(IllegalStateException.class, () -> platform.getRepositoryRemote("owner", "repo"));
    }

    @Test
    void getRepositoryRemote_overSshRejectsAnSshUrlOutsideThePinnedHosts() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://gitea.example.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://gitea.example.com/api/v1/repos/owner/repo"))
                .andRespond(withSuccess("{\"ssh_url\":\"git@other.example.com:owner/repo.git\"}",
                        MediaType.APPLICATION_JSON));
        String knownHosts = "gitea.example.com ssh-ed25519 host-key";
        GiteaPlatform platform = new GiteaPlatform("https://gitea.example.com", "https://gitea.example.com",
                new HttpCredentials(null, "gitea-token"), () -> new SshCredentials("private-key", knownHosts),
                new GiteaApiClient(builder.build()), knownHosts, TestPlatforms.USER_TTL, false);

        assertThrows(IllegalStateException.class, () -> platform.getRepositoryRemote("owner", "repo"));
        server.verify();
    }

    @Test
    void getRepositoryRemote_overHttpIgnoresThePinnedHosts() {
        GiteaPlatform platform = new GiteaPlatform("https://gitea.example.com", "https://gitea.example.com",
                new HttpCredentials(null, "gitea-token"), null, new GiteaApiClient(null),
                "other.example.com ssh-ed25519 host-key", TestPlatforms.USER_TTL, false);

        assertEquals("https://gitea.example.com/owner/repo.git", platform.getRepositoryRemote("owner", "repo"));
    }

    @Test
    void sharesIssueAndPullRequestNumbers() {
        assertTrue(httpPlatform("https://gitea.example.com").sharesIssueAndPullRequestNumbers());
    }
}
