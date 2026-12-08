package org.remus.giteabot.repository.gitea;

import org.jspecify.annotations.Nullable;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.repository.AbstractRepositoryProviderMetadata;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.repository.model.SshCredentials;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Metadata and factory for Gitea repository integration.
 * Handles URL transformations and creates properly configured Gitea API clients.
 */
@Component
public class GiteaProviderMetadata extends AbstractRepositoryProviderMetadata {

    private static final String DEFAULT_WEB_URL = "https://gitea.example.com";

    public GiteaProviderMetadata(ObjectProvider<RestClient.Builder> restClientBuilder) {
        super(restClientBuilder);
    }

    @Override
    public RepositoryType getProviderType() {
        return RepositoryType.GITEA;
    }

    @Override
    public String resolveApiUrl(GitIntegration integration) {
        // Gitea's API is at the same base URL, just with /api/v1 paths
        // The RestClient uses the base URL and adds /api/v1 in each request
        return integration.getUrl();
    }

    public String resolveCloneUrl(GitIntegration integration) {
        String url = integration.getUrl();
        if (url == null || url.isBlank()) {
            return DEFAULT_WEB_URL;
        }

        // Remove /api/v1 suffix if present
        if (url.contains("/api/v1")) {
            return url.replaceAll("/api/v1/?$", "");
        }

        return url;
    }

    @Override
    public String buildAuthorizationHeader(String token) {
        // Gitea uses "token <token>" format
        return "token " + token;
    }

    @Override
    public RepositoryPlatform createPlatform(GitIntegration integration, String decryptedToken,
                                             HttpCredentials httpCredentials,
                                             @Nullable Supplier<SshCredentials> sshCredentials,
                                             Duration userTtl) {
        RestClient restClient = buildRestClient(integration, decryptedToken);
        String cloneUrl = resolveCloneUrl(integration);
        return new GiteaPlatform(resolveApiUrl(integration), cloneUrl, httpCredentials, sshCredentials,
                new GiteaApiClient(restClient), integration.getSshKnownHosts(), userTtl,
                integration.isFullClone());
    }
}

