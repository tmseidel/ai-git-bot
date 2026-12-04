package org.remus.giteabot.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.secret.SecretTemplate;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.util.JsonMappers;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class McpConfigurationParser {

    private final ObjectMapper objectMapper = JsonMappers.lenient();

    private final SecretTemplateParser secretTemplateParser;

    /** The configuration is parsed on every MCP call, so a configuration problem is reported once, not on each call. */
    private final Set<String> reportedProblems = ConcurrentHashMap.newKeySet();

    public List<McpServerDefinition> parse(String jsonContent) {
        if (jsonContent == null || jsonContent.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(jsonContent);
            List<McpServerDefinition> servers = new ArrayList<>();
            collectServers(root, servers);
            return servers;
        } catch (Exception e) {
            log.warn("Unable to parse MCP configuration: {}", e.getMessage());
            return List.of();
        }
    }

    private void collectServers(JsonNode node, List<McpServerDefinition> servers) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            node.forEach(child -> collectServers(child, servers));
            return;
        }
        if (!node.isObject()) {
            return;
        }
        if (node.has("mcpServers") && node.get("mcpServers").isObject()) {
            for (Map.Entry<String, JsonNode> entry : node.get("mcpServers").properties()) {
                servers.add(toServerDefinition(entry.getKey(), entry.getValue()));
            }
            return;
        }
        if (node.has("servers")) {
            collectServers(node.get("servers"), servers);
            return;
        }
        servers.add(toServerDefinition(null, node));
    }

    private McpServerDefinition toServerDefinition(String fallbackName, JsonNode node) {
        String name = text(node, "name", fallbackName != null ? fallbackName : "mcp");
        String type = text(node, "type", text(node, "transport", "url"));
        String url = text(node, "url", text(node, "endpoint", text(node, "serverUrl", null)));
        String token = text(node, "authorization_token", text(node, "authorizationToken", text(node, "token", null)));
        Map<String, SecretTemplate> headers = new LinkedHashMap<>();
        JsonNode headersNode = node.get("headers");
        if (headersNode != null && headersNode.isObject()) {
            headersNode.properties().forEach(field -> {
                if (field.getValue().isString()) {
                    headers.put(field.getKey(), secretTemplateParser.parse(field.getValue().asString()));
                }
            });
        }
        McpOAuthConfig oauth = oauth(name, node.get("oauth"));
        if (oauth != null && token != null) {
            warnOnce("MCP server '%s' sets both 'oauth' and an authorization token; the OAuth token is used"
                    .formatted(name));
        }
        return new McpServerDefinition(name, type, url, secretTemplate(token), headers, oauth);
    }

    /** Returns null, with a warning, when the block is absent or lacks a token URL, client id or client secret. */
    private McpOAuthConfig oauth(String serverName, JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            warnOnce("MCP server '%s' has an 'oauth' value that is not an object; ignoring it".formatted(serverName));
            return null;
        }
        String tokenUrl = text(node, "token_url", text(node, "tokenUrl", null));
        String clientId = text(node, "client_id", text(node, "clientId", null));
        String clientSecret = text(node, "client_secret", text(node, "clientSecret", null));
        if (tokenUrl == null || clientId == null || clientSecret == null) {
            warnOnce("MCP server '%s' has an 'oauth' block without token_url, client_id and client_secret; ignoring it"
                    .formatted(serverName));
            return null;
        }
        String method = text(node, "auth_method", text(node, "authMethod", "basic"));
        McpOAuthConfig.AuthMethod authMethod = switch (method.toLowerCase()) {
            case "post", "client_secret_post" -> McpOAuthConfig.AuthMethod.POST;
            case "basic", "client_secret_basic" -> McpOAuthConfig.AuthMethod.BASIC;
            default -> {
                warnOnce("MCP server '%s' has an unknown oauth auth_method '%s'; using basic"
                        .formatted(serverName, method));
                yield McpOAuthConfig.AuthMethod.BASIC;
            }
        };
        return new McpOAuthConfig(tokenUrl, secretTemplate(clientId), secretTemplate(clientSecret),
                text(node, "scope", null), text(node, "audience", null), authMethod);
    }

    private void warnOnce(String message) {
        if (reportedProblems.add(message)) {
            log.warn(message);
        }
    }

    /** Credentials stay as templates, so a {@code ${env:NAME}} reference is resolved at call time only. */
    private SecretTemplate secretTemplate(String value) {
        return value == null ? null : secretTemplateParser.parse(value);
    }

    private String text(JsonNode node, String field, String defaultValue) {
        JsonNode value = node.get(field);
        if (value != null && value.isString() && !value.asString().isBlank()) {
            return value.asString().strip();
        }
        return defaultValue;
    }
}

