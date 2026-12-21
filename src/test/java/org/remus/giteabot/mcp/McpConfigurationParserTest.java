package org.remus.giteabot.mcp;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.secret.FakeSecretSource;
import org.remus.giteabot.secret.SecretSourceRegistry;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class McpConfigurationParserTest {

    private final McpConfigurationParser parser = new McpConfigurationParser(
            new SecretTemplateParser(new SecretSourceRegistry(List.of(FakeSecretSource.of("env", Map.of("MCP_TOKEN", "s3cret", "MCP_HEADER", "header-value"))))));

    @Test
    void parse_supportsUiArrayFormatWithAuthorizationToken() {
        List<McpServerDefinition> servers = parser.parse("""
                [
                  {
                    "name": "github",
                    "type": "url",
                    "url": "https://api.githubcopilot.com/mcp/",
                    "authorization_token": "token"
                  }
                ]
                """);

        assertEquals(1, servers.size());
        assertEquals("github", servers.getFirst().name());
        assertEquals("url", servers.getFirst().type());
        assertEquals("https://api.githubcopilot.com/mcp/", servers.getFirst().url());
        assertEquals("token", servers.getFirst().authorizationToken().expose());
        assertNull(servers.getFirst().oauth());
    }

    @Test
    void parse_readsTheOAuthBlockAndKeepsCredentialsAsTemplates() {
        McpOAuthConfig oauth = parser.parse("""
                [{"name":"api","url":"https://example.test/mcp",
                  "oauth":{"token_url":"https://idp.test/token","client_id":"${env:MCP_HEADER}",
                           "client_secret":"${env:MCP_TOKEN}","scope":"mcp.read","audience":"https://api",
                           "auth_method":"post"}}]
                """).getFirst().oauth();

        assertEquals("https://idp.test/token", oauth.tokenUrl());
        assertEquals("header-value", oauth.clientId().expose());
        assertEquals("s3cret", oauth.clientSecret().expose());
        assertEquals("${env:MCP_TOKEN}", oauth.clientSecret().raw());
        assertEquals("mcp.read", oauth.scope());
        assertEquals("https://api", oauth.audience());
        assertEquals(McpOAuthConfig.AuthMethod.POST, oauth.authMethod());
    }

    @Test
    void parse_defaultsTheOAuthClientAuthenticationToBasic() {
        McpOAuthConfig oauth = parser.parse("""
                [{"name":"api","url":"https://example.test/mcp",
                  "oauth":{"token_url":"https://idp.test/token","client_id":"id","client_secret":"secret"}}]
                """).getFirst().oauth();

        assertEquals(McpOAuthConfig.AuthMethod.BASIC, oauth.authMethod());
        assertNull(oauth.scope());
        assertNull(oauth.audience());
    }

    @Test
    void parse_ignoresAnOAuthValueThatIsNotAnObject() {
        McpServerDefinition shorthand = parser.parse("""
                [{"name":"api","url":"https://example.test/mcp","authorization_token":"static",
                  "oauth":"https://idp.test/token"}]
                """).getFirst();
        McpServerDefinition explicitNull = parser.parse("""
                [{"name":"api","url":"https://example.test/mcp","oauth":null}]
                """).getFirst();

        assertNull(shorthand.oauth());
        assertEquals("static", shorthand.authorizationToken().expose());
        assertNull(explicitNull.oauth());
    }

    @Test
    void parse_ignoresAnIncompleteOAuthBlock() {
        McpServerDefinition server = parser.parse("""
                [{"name":"api","url":"https://example.test/mcp","authorization_token":"static",
                  "oauth":{"token_url":"https://idp.test/token","client_id":"id"}}]
                """).getFirst();

        assertNull(server.oauth());
        assertEquals("static", server.authorizationToken().expose());
    }

    @Test
    void parse_supportsMcpServersObjectFormatAndHeaders() {
        List<McpServerDefinition> servers = parser.parse("""
                {
                  "mcpServers": {
                    "docs": {
                      "transport": "sse",
                      "endpoint": "https://example.test/sse",
                      "headers": {"X-Test": "true"}
                    }
                  }
                }
                """);

        assertEquals(1, servers.size());
        assertEquals("docs", servers.getFirst().name());
        assertEquals("sse", servers.getFirst().type());
        assertEquals("https://example.test/sse", servers.getFirst().url());
        assertEquals("true", servers.getFirst().headers().get("X-Test").expose());
    }

    @Test
    void parse_keepsSecretReferencesUnresolvedUntilTheyAreExposed() {
        List<McpServerDefinition> servers = parser.parse("""
                [
                  {
                    "name": "github",
                    "type": "url",
                    "url": "https://example.test/mcp",
                    "authorization_token": "${env:MCP_TOKEN}",
                    "headers": {"X-Api-Key": "prefix-${env:MCP_HEADER}"}
                  }
                ]
                """);

        McpServerDefinition server = servers.getFirst();
        assertEquals("${env:MCP_TOKEN}", server.authorizationToken().raw());
        assertEquals("s3cret", server.authorizationToken().expose());
        assertEquals("prefix-${env:MCP_HEADER}", server.headers().get("X-Api-Key").raw());
        assertEquals("prefix-header-value", server.headers().get("X-Api-Key").expose());
    }

    @Test
    void parse_keepsLiteralValueOfEscapedSecretReference() {
        List<McpServerDefinition> servers = parser.parse("""
                [
                  {
                    "name": "github",
                    "type": "url",
                    "url": "https://example.test/mcp",
                    "authorization_token": "$${env:MCP_TOKEN}"
                  }
                ]
                """);

        assertEquals("${env:MCP_TOKEN}", servers.getFirst().authorizationToken().expose());
    }

    @Test
    void replaceCredentials_rewritesOnlyTheFieldsParseReadsAsSecrets() {
        String replaced = parser.replaceCredentials("""
                {"mcpServers": {
                  "github": {"url": "https://mcp.example.test/${env:A}", "name": "${env:B}",
                             "authorization_token": "t1", "authorizationToken": "t2", "token": "t3",
                             "headers": {"X-One": "h1", "X-Two": 2},
                             "oauth": {"token_url": "https://idp.test/${env:C}", "client_id": "c1",
                                       "clientId": "c2", "client_secret": "c3", "clientSecret": "c4",
                                       "scope": "${env:D}"}}
                }}
                """, "jsonContent", (path, value) -> "[" + path + "=" + value + "]");

        McpServerDefinition server = parser.parse(replaced).getFirst();
        assertEquals("https://mcp.example.test/${env:A}", server.url(), "the URL is never a credential");
        assertEquals("${env:B}", server.name());
        assertEquals("[jsonContent.mcpServers.github.authorization_token=t1]",
                server.authorizationToken().raw());
        assertEquals("[jsonContent.mcpServers.github.headers.X-One=h1]",
                server.headers().get("X-One").raw());
        assertNull(server.headers().get("X-Two"), "a non-string header stays untouched");
        assertEquals("https://idp.test/${env:C}", server.oauth().tokenUrl());
        assertEquals("[jsonContent.mcpServers.github.oauth.client_id=c1]", server.oauth().clientId().raw());
        assertEquals("[jsonContent.mcpServers.github.oauth.client_secret=c3]",
                server.oauth().clientSecret().raw());
        assertEquals("${env:D}", server.oauth().scope());
        assertTrue(replaced.contains("[jsonContent.mcpServers.github.token=t3]"), replaced);
        assertTrue(replaced.contains("[jsonContent.mcpServers.github.authorizationToken=t2]"), replaced);
        assertTrue(replaced.contains("[jsonContent.mcpServers.github.oauth.clientId=c2]"), replaced);
        assertTrue(replaced.contains("[jsonContent.mcpServers.github.oauth.clientSecret=c4]"), replaced);
    }

    @Test
    void replaceCredentials_walksTheArrayAndServersLayouts() {
        String array = parser.replaceCredentials("""
                [{"name": "a", "url": "https://a.test/mcp", "token": "t"}]
                """, "json", (path, value) -> path);
        String servers = parser.replaceCredentials("""
                {"servers": [{"name": "b", "url": "https://b.test/mcp", "token": "t"}]}
                """, "json", (path, value) -> path);

        assertEquals("json[0].token", parser.parse(array).getFirst().authorizationToken().raw());
        assertEquals("json.servers[0].token", parser.parse(servers).getFirst().authorizationToken().raw());
    }

    @Test
    void serverDiscovery_filtersDefinitionsWithoutRemoteUrl() {
        McpConfiguration configuration = new McpConfiguration();
        configuration.setJsonContent("""
                [
                  {"name":"missing-url","type":"url"},
                  {"name":"remote","type":"url","url":"https://example.test/mcp"}
                ]
                """);
        McpServerDiscovery discovery = new McpServerDiscovery(parser);

        List<McpServerDefinition> servers = discovery.discover(configuration.getJsonContent());

        assertEquals(1, servers.size());
        assertEquals("remote", servers.getFirst().name());
    }
}
