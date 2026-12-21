package org.remus.giteabot.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.secret.SecretTemplate;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.util.JsonMappers;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

@Slf4j
@Component
@RequiredArgsConstructor
public class McpConfigurationParser {

    /** Aliases of each credential field; the first one with a value wins. */
    private static final List<String> TOKEN_FIELDS = List.of("authorization_token", "authorizationToken", "token");
    private static final List<String> CLIENT_ID_FIELDS = List.of("client_id", "clientId");
    private static final List<String> CLIENT_SECRET_FIELDS = List.of("client_secret", "clientSecret");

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

    /**
     * Rewrites every credential value of an MCP JSON document through {@code replace} and
     * returns the document. The credentials are the fields {@link #parse} reads as secret
     * templates: the authorization token and its aliases, every string {@code headers} value,
     * and the {@code oauth} client id and secret. Every other field, the server URL in
     * particular, is kept as written.
     *
     * @param path    prefix of the location handed to {@code replace}, such as {@code jsonContent}
     * @param replace receives the location of a credential (e.g.
     *                {@code jsonContent.mcpServers.github.authorization_token}) and its value,
     *                and returns the value to store
     * @throws tools.jackson.core.JacksonException when {@code jsonContent} is not valid JSON
     */
    public String replaceCredentials(String jsonContent, String path,
                                     BiFunction<String, String, String> replace) {
        JsonNode root = objectMapper.readTree(jsonContent);
        replaceInServers(root, path, replace);
        return objectMapper.writeValueAsString(root);
    }

    /** Walks the same layouts as {@link #collectServers}. */
    private static void replaceInServers(JsonNode node, String path,
                                         BiFunction<String, String, String> replace) {
        if (node instanceof ArrayNode array) {
            for (int index = 0; index < array.size(); index++) {
                replaceInServers(array.get(index), path + "[" + index + "]", replace);
            }
            return;
        }
        if (!(node instanceof ObjectNode object)) {
            return;
        }
        if (object.get("mcpServers") instanceof ObjectNode servers) {
            for (Map.Entry<String, JsonNode> entry : servers.properties()) {
                if (entry.getValue() instanceof ObjectNode server) {
                    replaceInServer(server, path + ".mcpServers." + entry.getKey(), replace);
                }
            }
            return;
        }
        if (object.has("servers")) {
            replaceInServers(object.get("servers"), path + ".servers", replace);
            return;
        }
        replaceInServer(object, path, replace);
    }

    private static void replaceInServer(ObjectNode server, String path,
                                        BiFunction<String, String, String> replace) {
        replaceStrings(server, TOKEN_FIELDS, path, replace);
        if (server.get("headers") instanceof ObjectNode headers) {
            replaceStrings(headers, List.copyOf(headers.propertyNames()), path + ".headers", replace);
        }
        if (server.get("oauth") instanceof ObjectNode oauth) {
            replaceStrings(oauth, CLIENT_ID_FIELDS, path + ".oauth", replace);
            replaceStrings(oauth, CLIENT_SECRET_FIELDS, path + ".oauth", replace);
        }
    }

    private static void replaceStrings(ObjectNode object, Collection<String> fields, String path,
                                       BiFunction<String, String, String> replace) {
        for (String field : fields) {
            JsonNode value = object.get(field);
            if (value != null && value.isString()) {
                object.put(field, replace.apply(path + "." + field, value.asString()));
            }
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
        String token = firstText(node, TOKEN_FIELDS);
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
        String clientId = firstText(node, CLIENT_ID_FIELDS);
        String clientSecret = firstText(node, CLIENT_SECRET_FIELDS);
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

    private String firstText(JsonNode node, List<String> fields) {
        for (String field : fields) {
            String value = text(node, field, null);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private String text(JsonNode node, String field, String defaultValue) {
        JsonNode value = node.get(field);
        if (value != null && value.isString() && !value.asString().isBlank()) {
            return value.asString().strip();
        }
        return defaultValue;
    }
}

