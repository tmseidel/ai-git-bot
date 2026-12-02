package org.remus.giteabot.repository;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.client.RestClient;

/**
 * Base of the Git provider metadata: builds the provider's JSON API {@link RestClient} from its
 * {@link #resolveApiUrl API URL} and {@link #buildAuthorizationHeader authorization header}, and
 * authenticates Git over HTTP with the token alone.
 */
@Slf4j
public abstract class AbstractRepositoryProviderMetadata implements RepositoryProviderMetadata {

    private final ObjectProvider<RestClient.Builder> restClientBuilder;

    protected AbstractRepositoryProviderMetadata(ObjectProvider<RestClient.Builder> restClientBuilder) {
        this.restClientBuilder = restClientBuilder;
    }

    /** The base URL of the provider's REST API for {@code integration}. */
    public abstract String resolveApiUrl(GitIntegration integration);

    /** The value of the {@link #authorizationHeaderName() authorization header} for {@code token}. */
    public abstract String buildAuthorizationHeader(String token);

    /** The header the API token is sent in; {@code Authorization} unless the provider differs. */
    protected String authorizationHeaderName() {
        return "Authorization";
    }

    /**
     * The token alone, without a username: every provider but Bitbucket accepts it that way.
     */
    @Override
    public HttpCredentials createHttpCredentials(GitIntegration integration, String decryptedToken) {
        return new HttpCredentials(null, decryptedToken);
    }

    /** A JSON API client for {@code integration}, authenticated with {@code decryptedToken}. */
    protected RestClient buildRestClient(GitIntegration integration, String decryptedToken) {
        String apiUrl = resolveApiUrl(integration);
        log.debug("Building {} RestClient: apiUrl={}", getProviderType().getDisplayName(), apiUrl);
        return restClientBuilder.getObject()
                .baseUrl(apiUrl)
                .defaultHeader(authorizationHeaderName(), buildAuthorizationHeader(decryptedToken))
                .defaultHeader("Accept", "application/json")
                .build();
    }
}
