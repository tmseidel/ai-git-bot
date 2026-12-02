package org.remus.giteabot.repository.gitea;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.RepositoryType;

import static org.assertj.core.api.Assertions.assertThat;

class GiteaProviderMetadataTest {

    private GiteaProviderMetadata metadata;

    @BeforeEach
    void setUp() {
        metadata = new GiteaProviderMetadata(TestRestClientBuilders.fresh());
    }

    @Test
    void getProviderType_returnsGitea() {
        assertThat(metadata.getProviderType()).isEqualTo(RepositoryType.GITEA);
    }

    @Test
    void resolveApiUrl_returnsOriginalUrl() {
        String apiUrl = metadata.resolveApiUrl(integration("https://gitea.example.com"));

        assertThat(apiUrl).isEqualTo("https://gitea.example.com");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "removes /api/v1 suffix, https://gitea.example.com/api/v1, https://gitea.example.com",
            "regular URL unchanged,  https://gitea.example.com,        https://gitea.example.com"
    })
    void resolveCloneUrl(String scenario, String url, String expected) {
        assertThat(metadata.resolveCloneUrl(integration(url))).isEqualTo(expected);
    }

    @Test
    void buildAuthorizationHeader_usesTokenPrefix() {
        String header = metadata.buildAuthorizationHeader("mytoken123");

        assertThat(header).isEqualTo("token mytoken123");
    }

    private static GitIntegration integration(String url) {
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        integration.setProviderType(RepositoryType.GITEA);
        return integration;
    }
}
