package org.remus.giteabot.repository.bitbucket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.RepositoryType;

import static org.assertj.core.api.Assertions.assertThat;

class BitbucketProviderMetadataTest {

    private BitbucketProviderMetadata metadata;

    @BeforeEach
    void setUp() {
        metadata = new BitbucketProviderMetadata(TestRestClientBuilders.fresh());
    }

    @Test
    void getProviderType_returnsBitbucket() {
        assertThat(metadata.getProviderType()).isEqualTo(RepositoryType.BITBUCKET);
    }

    // An empty URL column is null: no URL configured.
    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "public Bitbucket converts to API, https://bitbucket.org,         https://api.bitbucket.org/2.0",
            "API URL unchanged,                https://api.bitbucket.org/2.0, https://api.bitbucket.org/2.0",
            "self-hosted adds /rest/api/1.0,   https://bitbucket.example.com, https://bitbucket.example.com/rest/api/1.0",
            "null URL returns default,         ,                              https://api.bitbucket.org/2.0"
    })
    void resolveApiUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveApiUrl(integration(url))).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "public Bitbucket API converts to web,  https://api.bitbucket.org/2.0,              https://bitbucket.org",
            "self-hosted API removes /rest/api/1.0, https://bitbucket.example.com/rest/api/1.0, https://bitbucket.example.com",
            "regular URL unchanged,                 https://bitbucket.org,                      https://bitbucket.org",
            "null URL returns default,              ,                                           https://bitbucket.org"
    })
    void resolveCloneUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveCloneUrl(integration(url))).isEqualTo(expected);
    }

    @Test
    void buildAuthorizationHeader_apiToken_usesBearerAuth() {
        assertThat(metadata.buildAuthorizationHeader("ATATT3xFfGF0token")).isEqualTo("Bearer ATATT3xFfGF0token");
    }

    @Test
    void buildAuthorizationHeader_withoutToken_returnsEmpty() {
        assertThat(metadata.buildAuthorizationHeader(" ")).isEmpty();
    }

    @Test
    void createHttpCredentials_usesStaticGitUsernameInsteadOfEmail() {
        HttpCredentials credentials = metadata.createHttpCredentials(integration("https://bitbucket.org"), "api-token");

        assertThat(credentials.username()).isEqualTo("x-bitbucket-api-token-auth");
        assertThat(credentials.password()).isEqualTo("api-token");
    }

    private static GitIntegration integration(String url) {
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        integration.setProviderType(RepositoryType.BITBUCKET);
        return integration;
    }
}
