package org.remus.giteabot.repository.github;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.RepositoryType;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubProviderMetadataTest {

    private GitHubProviderMetadata metadata;

    @BeforeEach
    void setUp() {
        metadata = new GitHubProviderMetadata(TestRestClientBuilders.fresh());
    }

    @Test
    void getProviderType_returnsGitHub() {
        assertThat(metadata.getProviderType()).isEqualTo(RepositoryType.GITHUB);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "public GitHub converts to API,  https://github.com,         https://api.github.com",
            "API URL unchanged,              https://api.github.com,     https://api.github.com",
            "GitHub Enterprise adds /api/v3, https://github.example.com, https://github.example.com/api/v3"
    })
    void resolveApiUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveApiUrl(integration(url))).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "public GitHub API converts to web,     https://api.github.com,            https://github.com",
            "GitHub Enterprise API removes /api/v3, https://github.example.com/api/v3, https://github.example.com",
            "regular URL unchanged,                 https://github.com,                https://github.com"
    })
    void resolveCloneUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveCloneUrl(integration(url))).isEqualTo(expected);
    }

    @Test
    void buildAuthorizationHeader_usesBearer() {
        String header = metadata.buildAuthorizationHeader("ghp_token123");

        assertThat(header).isEqualTo("Bearer ghp_token123");
    }

    private static GitIntegration integration(String url) {
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        integration.setProviderType(RepositoryType.GITHUB);
        return integration;
    }
}
