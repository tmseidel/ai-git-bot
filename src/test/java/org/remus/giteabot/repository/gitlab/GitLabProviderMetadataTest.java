package org.remus.giteabot.repository.gitlab;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.RepositoryType;

import static org.assertj.core.api.Assertions.assertThat;

class GitLabProviderMetadataTest {

    private GitLabProviderMetadata metadata;

    @BeforeEach
    void setUp() {
        metadata = new GitLabProviderMetadata(TestRestClientBuilders.fresh());
    }

    @Test
    void getProviderType_returnsGitLab() {
        assertThat(metadata.getProviderType()).isEqualTo(RepositoryType.GITLAB);
    }

    @Test
    void resolveApiUrl_returnsOriginalUrl() {
        String apiUrl = metadata.resolveApiUrl(integration("https://gitlab.example.com"));

        assertThat(apiUrl).isEqualTo("https://gitlab.example.com");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "removes /api/v4 suffix,    https://gitlab.example.com/api/v4, https://gitlab.example.com",
            "regular URL unchanged,     https://gitlab.example.com,        https://gitlab.example.com",
            "blank URL returns default, '',                                https://gitlab.com"
    })
    void resolveCloneUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveCloneUrl(integration(url))).isEqualTo(expected);
    }

    @Test
    void buildAuthorizationHeader_returnsTokenDirectly() {
        // GitLab uses PRIVATE-TOKEN header, not Authorization
        String header = metadata.buildAuthorizationHeader("glpat-abc123");

        assertThat(header).isEqualTo("glpat-abc123");
    }

    private static GitIntegration integration(String url) {
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        integration.setProviderType(RepositoryType.GITLAB);
        return integration;
    }
}
