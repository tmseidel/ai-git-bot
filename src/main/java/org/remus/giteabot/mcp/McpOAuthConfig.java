package org.remus.giteabot.mcp;

import org.remus.giteabot.secret.SecretTemplate;

/**
 * OAuth 2.0 client-credentials settings of one MCP server. The client id and secret stay templates,
 * so a {@code ${env:NAME}} reference is resolved only while the token request is built.
 *
 * @param tokenUrl     token endpoint
 * @param clientId     client id
 * @param clientSecret client secret
 * @param scope        optional, space-separated scopes
 * @param audience     optional audience, sent as the {@code audience} form parameter
 * @param authMethod   how the client authenticates at the token endpoint
 */
public record McpOAuthConfig(
        String tokenUrl,
        SecretTemplate clientId,
        SecretTemplate clientSecret,
        String scope,
        String audience,
        AuthMethod authMethod
) {

    public enum AuthMethod {
        /** HTTP Basic authentication ({@code client_secret_basic}), the default. */
        BASIC,
        /** Credentials in the form body ({@code client_secret_post}). */
        POST
    }
}
