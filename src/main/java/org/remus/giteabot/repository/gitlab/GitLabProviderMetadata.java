package org.remus.giteabot.repository.gitlab;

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
 * Metadata and factory for GitLab repository integration.
 * Handles URL transformations and creates properly configured GitLab API clients.
 * <p>
 * GitLab uses the {@code PRIVATE-TOKEN} header for authentication and
 * URL-encoded project paths ({@code owner%2Frepo}) in its REST API v4.
 */
@Component
public class GitLabProviderMetadata extends AbstractRepositoryProviderMetadata {

    private static final String DEFAULT_WEB_URL = "https://gitlab.com";

    public GitLabProviderMetadata(ObjectProvider<RestClient.Builder> restClientBuilder) {
        super(restClientBuilder);
    }

    @Override
    public RepositoryType getProviderType() {
        return RepositoryType.GITLAB;
    }

    @Override
    public String resolveApiUrl(GitIntegration integration) {
        // GitLab's API is at the same base URL; the client adds /api/v4 paths
        return integration.getUrl();
    }

    public String resolveCloneUrl(GitIntegration integration) {
        String url = integration.getUrl();
        if (url == null || url.isBlank()) {
            return DEFAULT_WEB_URL;
        }

        // Remove /api/v4 suffix if present
        if (url.contains("/api/v4")) {
            return url.replaceAll("/api/v4/?$", "");
        }

        return url;
    }

    @Override
    public String buildAuthorizationHeader(String token) {
        // GitLab uses "PRIVATE-TOKEN: <token>" header format
        return token;
    }

    @Override
    protected String authorizationHeaderName() {
        return "PRIVATE-TOKEN";
    }

    @Override
    public RepositoryPlatform createPlatform(GitIntegration integration, String decryptedToken,
                                             HttpCredentials httpCredentials,
                                             @Nullable Supplier<SshCredentials> sshCredentials,
                                             Duration userTtl) {
        RestClient restClient = buildRestClient(integration, decryptedToken);
        String cloneUrl = resolveCloneUrl(integration);
        return new GitLabPlatform(resolveApiUrl(integration), cloneUrl, httpCredentials, sshCredentials,
                new GitLabApiClient(restClient), userTtl, integration.isFullClone());
    }
}
