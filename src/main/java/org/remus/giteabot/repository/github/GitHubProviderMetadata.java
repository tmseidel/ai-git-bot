package org.remus.giteabot.repository.github;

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

import java.net.URI;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * Metadata and factory for GitHub repository integration.
 * Handles URL transformations between github.com and api.github.com,
 * and creates properly configured GitHub API clients.
 */
@Component
public class GitHubProviderMetadata extends AbstractRepositoryProviderMetadata {

    private static final String DEFAULT_WEB_URL = "https://github.com";
    private static final String DEFAULT_API_URL = "https://api.github.com";

    public GitHubProviderMetadata(ObjectProvider<RestClient.Builder> restClientBuilder) {
        super(restClientBuilder);
    }

    @Override
    public RepositoryType getProviderType() {
        return RepositoryType.GITHUB;
    }

    @Override
    public String resolveApiUrl(GitIntegration integration) {
        String url = integration.getUrl();
        if (url == null || url.isBlank()) {
            return DEFAULT_API_URL;
        }

        // Already an API URL
        if (url.contains("api.github.com") || url.contains("/api/v3")) {
            return url;
        }

        // Public GitHub: github.com -> api.github.com
        if (url.contains("github.com")) {
            return url.replace("github.com", "api.github.com");
        }

        // GitHub Enterprise: add /api/v3 suffix
        String baseUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        return baseUrl + "/api/v3";
    }

    public String resolveCloneUrl(GitIntegration integration) {
        String url = integration.getUrl();
        if (url == null || url.isBlank()) {
            return DEFAULT_WEB_URL;
        }

        // Convert API URL back to web URL
        if (url.contains("api.github.com")) {
            return url.replace("api.github.com", "github.com");
        }

        // GitHub Enterprise: remove /api/v3 suffix
        if (url.contains("/api/v3")) {
            return url.replaceAll("/api/v3/?$", "");
        }

        return url;
    }

    @Override
    public String buildAuthorizationHeader(String token) {
        return "Bearer " + token;
    }

    @Override
    public RepositoryPlatform createPlatform(GitIntegration integration, String decryptedToken,
                                             HttpCredentials httpCredentials,
                                             @Nullable Supplier<SshCredentials> sshCredentials,
                                             Duration userTtl) {
        RestClient restClient = buildRestClient(integration, decryptedToken);
        String cloneUrl = resolveCloneUrl(integration);
        return new GitHubPlatform(resolveApiUrl(integration), cloneUrl, httpCredentials, sshCredentials,
                new GitHubApiClient(restClient, isGitHubCom(cloneUrl)), userTtl,
                integration.isFullClone());
    }

    /** Whether the web URL is github.com rather than a GitHub Enterprise instance. */
    static boolean isGitHubCom(String webUrl) {
        String host = URI.create(webUrl).getHost();
        return host != null && host.equalsIgnoreCase("github.com");
    }
}

