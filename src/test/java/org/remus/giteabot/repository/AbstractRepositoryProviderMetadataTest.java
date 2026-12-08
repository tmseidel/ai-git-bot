package org.remus.giteabot.repository;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.azuredevops.AzureDevopsProviderMetadata;
import org.remus.giteabot.repository.bitbucket.BitbucketProviderMetadata;
import org.remus.giteabot.repository.gitea.GiteaProviderMetadata;
import org.remus.giteabot.repository.github.GitHubProviderMetadata;
import org.remus.giteabot.repository.gitlab.GitLabProviderMetadata;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AbstractRepositoryProviderMetadataTest {

    private static Arguments provider(Function<ObjectProvider<RestClient.Builder>,
            AbstractRepositoryProviderMetadata> factory, String url, String apiUrl, String header, String value) {
        return Arguments.of(factory, url, apiUrl, header, value);
    }

    static Stream<Arguments> providers() {
        return Stream.of(
                provider(GiteaProviderMetadata::new, "https://gitea.example.com", "https://gitea.example.com",
                        HttpHeaders.AUTHORIZATION, "token secret"),
                provider(GitHubProviderMetadata::new, "https://github.com", "https://api.github.com",
                        HttpHeaders.AUTHORIZATION, "Bearer secret"),
                provider(GitLabProviderMetadata::new, "https://gitlab.example.com", "https://gitlab.example.com",
                        "PRIVATE-TOKEN", "secret"),
                provider(BitbucketProviderMetadata::new, "https://bitbucket.org", "https://api.bitbucket.org/2.0",
                        HttpHeaders.AUTHORIZATION, "Bearer secret"),
                provider(builder -> new AzureDevopsProviderMetadata(builder, null), "https://dev.azure.com/org/",
                        "https://dev.azure.com/org", HttpHeaders.AUTHORIZATION, "Basic OnNlY3JldA=="));
    }

    @ParameterizedTest
    @MethodSource("providers")
    void buildRestClient_targetsTheApiUrlWithTheProvidersAuthorizationHeader(
            Function<ObjectProvider<RestClient.Builder>,
                    AbstractRepositoryProviderMetadata> factory,
            String url, String apiUrl, String headerName, String headerValue) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AbstractRepositoryProviderMetadata metadata = factory.apply(TestRestClientBuilders.of(builder));
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        server.expect(requestTo(apiUrl + "/ping"))
                .andExpect(header(headerName, headerValue))
                .andExpect(header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE))
                .andRespond(withSuccess());

        metadata.buildRestClient(integration, "secret").get().uri("/ping").retrieve().toBodilessEntity();

        server.verify();
    }

    @ParameterizedTest
    @MethodSource("providers")
    void createHttpCredentials_usesTheTokenWithoutAUsernameExceptForBitbucket(
            Function<ObjectProvider<RestClient.Builder>,
                    AbstractRepositoryProviderMetadata> factory,
            String url, String apiUrl, String headerName, String headerValue) {
        AbstractRepositoryProviderMetadata metadata = factory.apply(TestRestClientBuilders.fresh());

        HttpCredentials credentials = metadata.createHttpCredentials(new GitIntegration(), "secret");

        String expectedUser = metadata instanceof BitbucketProviderMetadata
                ? BitbucketProviderMetadata.GIT_API_TOKEN_USERNAME : null;
        assertThat(credentials).isEqualTo(new HttpCredentials(expectedUser, "secret"));
    }

    @ParameterizedTest
    @MethodSource("providers")
    void createPlatform_carriesTheIntegrationsFullCloneSetting(
            Function<ObjectProvider<RestClient.Builder>,
                    AbstractRepositoryProviderMetadata> factory,
            String url, String apiUrl, String headerName, String headerValue) {
        AbstractRepositoryProviderMetadata metadata = factory.apply(TestRestClientBuilders.fresh());
        GitIntegration integration = new GitIntegration();
        integration.setUrl(url);
        HttpCredentials credentials = new HttpCredentials(null, "secret");

        RepositoryPlatform shallow = metadata.createPlatform(integration, "secret", credentials, null,
                TestPlatforms.USER_TTL);
        integration.setFullClone(true);
        RepositoryPlatform full = metadata.createPlatform(integration, "secret", credentials, null,
                TestPlatforms.USER_TTL);

        assertThat(shallow.isFullClone()).isFalse();
        assertThat(full.isFullClone()).isTrue();
    }
}
