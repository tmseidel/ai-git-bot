package org.remus.giteabot.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.ProtocolVersions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.EncryptionService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.ApplicationVersion;
import org.remus.giteabot.secret.KeyResolveException;
import org.remus.giteabot.secret.SecretTemplate;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.util.JsonMappers;
import org.remus.giteabot.util.Throwables;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

@Slf4j
@Service
@RequiredArgsConstructor
public class McpOrchestrationService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final int MAX_TOOL_OUTPUT_CHARS = 10_000;
    /**
     * Protocol versions advertised during {@code initialize}. Order matters twice in the MCP SDK:
     * the initialize request carries the <em>last</em> entry, and the version a server answers with
     * must be contained in this list, otherwise the client aborts with "Unsupported protocol
     * version from the server" ({@code LifecycleInitializer}). So the newest version goes last: a
     * server that supports it answers with it, a spec-compliant server that only knows an older
     * version answers with that one (still in the list), and servers that hard-reject an unknown
     * requested version are covered by {@link #STREAMABLE_HTTP_PROTOCOL_FALLBACKS}.
     */
    private static final List<String> STREAMABLE_HTTP_PROTOCOL_VERSIONS = List.of(
            ProtocolVersions.MCP_2024_11_05,
            ProtocolVersions.MCP_2025_03_26,
            ProtocolVersions.MCP_2025_06_18,
            ProtocolVersions.MCP_2025_11_25);
    private static final List<List<String>> STREAMABLE_HTTP_PROTOCOL_FALLBACKS = List.of(
            STREAMABLE_HTTP_PROTOCOL_VERSIONS,
            List.of(ProtocolVersions.MCP_2024_11_05, ProtocolVersions.MCP_2025_03_26),
            List.of(ProtocolVersions.MCP_2024_11_05));

    private static final String CLIENT_NAME = "ai-git-bot";
    /**
     * The top-level keywords kept in a tool's input schema: those the 1.x SDK's {@code McpSchema.JsonSchema}
     * record kept. See {@link #inputSchema(McpSchema.Tool)}.
     */
    private static final Set<String> SCHEMA_KEYWORDS =
            Set.of("type", "properties", "required", "additionalProperties", "$defs", "definitions");

    private final ObjectMapper objectMapper = JsonMappers.lenient();
    private final Map<CacheKey, McpToolCatalog> toolCache = new ConcurrentHashMap<>();
    private final McpServerDiscovery serverDiscovery;
    private final EncryptionService encryptionService;
    /** Reported to MCP servers as {@code clientInfo.version}. */
    private final ApplicationVersion applicationVersion;
    private final McpOAuthTokenProvider oauthTokenProvider;
    /** Timeout of MCP requests and of the initialize handshake; not final so a test can shorten it. */
    Duration requestTimeout = REQUEST_TIMEOUT;

    /** The MCP configuration JSON is stored encrypted - decrypt before parsing. */
    private String decryptedJson(McpConfiguration configuration) {
        String json = configuration.getJsonContent();
        return (json == null || json.isBlank()) ? json : encryptionService.decrypt(json);
    }

    public McpToolCatalog discoverTools(McpConfiguration configuration) {
        if (configuration == null) {
            return McpToolCatalog.empty();
        }
        CacheKey cacheKey = CacheKey.from(configuration);
        return toolCache.computeIfAbsent(cacheKey, ignored -> fetchToolCatalog(configuration));
    }

    public boolean isMcpTool(McpToolCatalog catalog, String toolName) {
        return catalog != null && catalog.isMcpTool(toolName);
    }

    public ToolResult executeTool(McpConfiguration configuration, McpToolCatalog catalog,
                                  String qualifiedToolName, List<String> args) {
        if (configuration == null) {
            return new ToolResult(false, -1, "", "No active MCP configuration assigned to this bot");
        }
        McpToolCatalog effectiveCatalog = catalog != null ? catalog : discoverTools(configuration);
        McpToolDefinition toolDefinition = effectiveCatalog.find(qualifiedToolName).orElse(null);
        if (toolDefinition == null) {
            return new ToolResult(false, -1, "", "MCP tool '" + qualifiedToolName + "' is not available");
        }
        McpServerDefinition server = discoverServers(configuration).stream()
                .filter(definition -> sanitizeName(definition.name()).equals(toolDefinition.serverName()))
                .findFirst()
                .orElse(null);
        if (server == null) {
            return new ToolResult(false, -1, "", "MCP server '" + toolDefinition.serverName() + "' is not configured");
        }
        return withTokenRetry(retryOnRejection ->
                callTool(server, toolDefinition, args, qualifiedToolName, retryOnRejection));
    }

    private ToolResult callTool(McpServerDefinition server, McpToolDefinition toolDefinition, List<String> args,
                                String qualifiedToolName, boolean retryOnRejection) {
        Exception lastException = null;
        String diagnostic = null;
        for (McpConnectionAttempt attempt : connectionAttempts(server)) {
            AttemptProgress progress = new AttemptProgress();
            try (McpSyncClient client = createClient(server, attempt, progress)) {
                client.initialize();
                progress.initialized = true;
                Map<String, Object> arguments = parseArguments(args);
                McpSchema.CallToolResult result = client.callTool(
                        McpSchema.CallToolRequest.builder(toolDefinition.name())
                                .arguments(arguments)
                                .build());
                boolean isError = Boolean.TRUE.equals(result.isError());
                String output = formatToolResult(result);
                return new ToolResult(!isError, isError ? 1 : 0, truncateOutput(output), isError ? output : "");
            } catch (Exception e) {
                McpOAuthException oauthFailure = Throwables.findCause(e, McpOAuthException.class);
                if (oauthFailure != null) {
                    log.warn("MCP tool '{}' failed on server '{}': {}", qualifiedToolName, server.name(),
                            oauthFailure.getMessage());
                    return new ToolResult(false, -1, "", "MCP tool failed: " + oauthFailure.getMessage());
                }
                rethrowIfTokenRejected(server, e, retryOnRejection, progress);
                lastException = e;
                if (diagnostic == null && isBadRequestTransportFailure(e)) {
                    diagnostic = diagnoseInitializeFailure(server, attempt);
                    if (isAuthorizationFormattingDiagnostic(diagnostic)) {
                        log.warn("MCP tool '{}' failed on server '{}': {}", qualifiedToolName, server.name(), diagnostic);
                        return new ToolResult(false, -1, "", "MCP tool failed: " + diagnostic);
                    }
                }
                log.debug("MCP tool '{}' attempt failed on server '{}': {} ({})", qualifiedToolName, server.name(),
                        attempt.describe(), e.getMessage(), e);
            }
        }
        String message = lastException != null ? lastException.getMessage() : "No MCP connection attempts were available";
        if (diagnostic != null) {
            message += "; " + diagnostic;
        }
        log.warn("MCP tool '{}' failed on server '{}' after all connection attempts: {}",
                qualifiedToolName, server.name(), message, lastException);
        return new ToolResult(false, -1, "", "MCP tool failed: " + message);
    }

    private McpToolCatalog fetchToolCatalog(McpConfiguration configuration) {
        List<McpToolDefinition> tools = discoverServers(configuration).stream()
                .flatMap(server -> fetchServerTools(server).stream())
                .toList();
        log.info("Discovered {} MCP tools for configuration '{}'", tools.size(), configuration.getName());
        return new McpToolCatalog(tools);
    }

    List<McpServerDefinition> discoverServers(McpConfiguration configuration) {
        return configuration == null ? List.of() : serverDiscovery.discover(decryptedJson(configuration));
    }

    private List<McpToolDefinition> fetchServerTools(McpServerDefinition server) {
        return withTokenRetry(retryOnRejection -> fetchServerTools(server, retryOnRejection));
    }

    private List<McpToolDefinition> fetchServerTools(McpServerDefinition server, boolean retryOnRejection) {
        List<String> failures = new ArrayList<>();
        String diagnostic = null;
        for (McpConnectionAttempt attempt : connectionAttempts(server)) {
            AttemptProgress progress = new AttemptProgress();
            try (McpSyncClient client = createClient(server, attempt, progress)) {
                client.initialize();
                progress.initialized = true;
                McpSchema.ListToolsResult result = client.listTools();
                if (result == null || result.tools() == null) {
                    return List.of();
                }
                String serverName = sanitizeName(server.name());
                return result.tools().stream()
                        .filter(tool -> tool != null && tool.name() != null && !tool.name().isBlank())
                        .map(tool -> toDefinition(serverName, tool))
                        .toList();
            } catch (Exception e) {
                McpOAuthException oauthFailure = Throwables.findCause(e, McpOAuthException.class);
                if (oauthFailure != null) {
                    log.warn("MCP server discovery failed for '{}': {}", server.name(), oauthFailure.getMessage());
                    return List.of();
                }
                rethrowIfTokenRejected(server, e, retryOnRejection, progress);
                String failure = attempt.describe() + " -> " + e.getClass().getSimpleName() + ": " + e.getMessage();
                if (diagnostic == null && isBadRequestTransportFailure(e)) {
                    diagnostic = diagnoseInitializeFailure(server, attempt);
                    failure += "; " + diagnostic;
                    if (isAuthorizationFormattingDiagnostic(diagnostic)) {
                        failures.add(failure);
                        log.warn("MCP server discovery failed for '{}' because the Authorization header was rejected: {}",
                                server.name(), diagnostic);
                        return List.of();
                    }
                }
                failures.add(failure);
                log.debug("MCP server discovery attempt failed for '{}': {}", server.name(), failure, e);
            }
        }
        log.warn("MCP server discovery failed for '{}' after {} attempts: {}", server.name(), failures.size(), failures);
        return List.of();
    }

    private McpToolDefinition toDefinition(String serverName, McpSchema.Tool tool) {
        return new McpToolDefinition(
                serverName,
                tool.name(),
                tool.title(),
                tool.description(),
                inputSchema(tool),
                "mcp:" + serverName + ":" + tool.name());
    }

    /**
     * The tool's input schema reduced to the top-level keywords in {@link #SCHEMA_KEYWORDS}. The schema
     * is passed unchanged to the AI provider, where Gemini's {@code parameters} rejects any keyword
     * outside its OpenAPI subset, and servers commonly declare others such as {@code $schema} (zod) or
     * {@code oneOf}. The 1.x SDK parsed the schema into a record holding exactly these keywords and
     * dropped the rest; the 2.x SDK hands over the raw map, so the allowlist keeps the 1.x behaviour.
     * Nested schemas inside {@code properties} are passed on unchanged, as they were in 1.x.
     */
    private static Map<String, Object> inputSchema(McpSchema.Tool tool) {
        if (tool.inputSchema() == null) {
            return Map.of();
        }
        Map<String, Object> schema = new LinkedHashMap<>(tool.inputSchema());
        schema.keySet().retainAll(SCHEMA_KEYWORDS);
        return schema;
    }

    private McpSyncClient createClient(McpServerDefinition server, McpConnectionAttempt attempt,
                                       AttemptProgress progress) {
        McpClientTransport transport = createTransport(server, attempt, progress);
        return McpClient.sync(transport)
                .requestTimeout(requestTimeout)
                .loggingConsumer(notification -> log.debug(notification.data()))
                .initializationTimeout(requestTimeout)
                .clientInfo(McpSchema.Implementation.builder(CLIENT_NAME, applicationVersion.get()).build())
                .build();
    }

    private McpClientTransport createTransport(McpServerDefinition server, McpConnectionAttempt attempt,
                                               AttemptProgress progress) {
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT);
        if (attempt.httpVersion() != null) {
            clientBuilder.version(attempt.httpVersion());
        }
        TransportEndpoint endpoint = attempt.endpoint();
        log.debug("Creating MCP {} transport for server '{}' at {}{}", endpoint.sse() ? "SSE" : "streamable HTTP",
                server.name(), endpoint.baseUri(), endpoint.endpoint());
        if (endpoint.sse()) {
            return HttpClientSseClientTransport.builder(endpoint.baseUri())
                    .sseEndpoint(endpoint.endpoint())
                    .clientBuilder(clientBuilder)
                    .addHttpRequestCustomizer((request, method, uri, body, context) ->
                            applyHeaders(request, server, progress))
                    .build();
        }
        return HttpClientStreamableHttpTransport.builder(endpoint.baseUri())
                .endpoint(endpoint.endpoint())
                .clientBuilder(clientBuilder)
                .supportedProtocolVersions(attempt.protocolVersions())
                .addHttpRequestCustomizer((request, method, uri, body, context) ->
                        applyHeaders(request, server, progress))
                .build();
    }

    /**
     * Runs one pass over the connection attempts. If an OAuth server rejects the cached token, the pass
     * throws {@link TokenRejectedException} after dropping it, and a second pass - which must not retry
     * again - runs with a fresh token.
     */
    private <T> T withTokenRetry(Function<Boolean, T> pass) {
        try {
            return pass.apply(true);
        } catch (TokenRejectedException e) {
            return pass.apply(false);
        }
    }

    /**
     * @throws TokenRejectedException if the server rejected the OAuth token, which was dropped, and the pass
     *                                should run again
     */
    private void rethrowIfTokenRejected(McpServerDefinition server, Exception e, boolean retryOnRejection,
                                        AttemptProgress progress) {
        if (retryOnRejection && invalidateRejectedToken(server, e, progress)) {
            throw new TokenRejectedException();
        }
    }

    /**
     * When an OAuth-authenticated server rejects the request, drops the token the attempt used (unless another
     * thread has replaced it already) so the next pass requests a new one. The streamable-HTTP transport
     * reports a 401/403 as a dedicated exception. The SSE transport of the MCP SDK reports it as a
     * generic transport error, so for an SSE server a failure of the {@code initialize}
     * handshake counts as a possible rejection. A later failure does not: the tool call may have run
     * already, and a retry would run it again.
     *
     * @return whether the token was dropped and the pass should run again
     */
    boolean invalidateRejectedToken(McpServerDefinition server, Exception e, AttemptProgress progress) {
        // set only when an OAuth token was put on a request, which excludes a server without oauth and one
        // that configures its own Authorization header
        String usedToken = progress.oauthToken;
        if (usedToken == null) {
            return false;
        }
        boolean rejected = Throwables.hasCause(e, McpHttpClientTransportAuthorizationException.class::isInstance)
                || (resolveTransportEndpoint(server).sse() && !progress.initialized);
        if (!rejected) {
            return false;
        }
        log.info("MCP server '{}' rejected the OAuth access token; requesting a new one", server.name());
        oauthTokenProvider.invalidate(server.oauth(), usedToken);
        return true;
    }

    private boolean isBadRequestTransportFailure(Exception e) {
        return Throwables.hasCause(e, cause -> cause.getMessage() != null
                && cause.getMessage().contains("Bad Request. Status code:400"));
    }

    private String diagnoseInitializeFailure(McpServerDefinition server, McpConnectionAttempt attempt) {
        if (attempt.endpoint().sse()) {
            return "diagnostic skipped for SSE transport";
        }
        try {
            HttpClient.Builder clientBuilder = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT);
            if (attempt.httpVersion() != null) {
                clientBuilder.version(attempt.httpVersion());
            }
            String protocolVersion = attempt.protocolVersions().getLast();
            String body = objectMapper.writeValueAsString(Map.of(
                    "jsonrpc", "2.0",
                    "id", 1,
                    "method", McpSchema.METHOD_INITIALIZE,
                    "params", Map.of(
                            "protocolVersion", protocolVersion,
                            "capabilities", Map.of(),
                            "clientInfo", Map.of("name", CLIENT_NAME, "version", applicationVersion.get()))));
            URI uri = URI.create(attempt.endpoint().baseUri()).resolve(attempt.endpoint().endpoint());
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", protocolVersion)
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            // a probe: whether it carries a rejected token is of no interest, so its progress is discarded
            applyHeaders(request, server, new AttemptProgress());
            HttpResponse<String> response = clientBuilder.build().send(request.build(), HttpResponse.BodyHandlers.ofString());
            String wwwAuthenticate = response.headers().firstValue("www-authenticate").orElse("");
            String responseBody = response.body() == null ? "" : response.body().strip();
            return "diagnostic initialize POST " + uri + " returned HTTP " + response.statusCode()
                    + formatDiagnosticPart("www-authenticate", wwwAuthenticate)
                    + formatDiagnosticPart("body", responseBody);
        } catch (Exception diagnosticException) {
            return "diagnostic initialize POST failed: " + diagnosticException.getMessage();
        }
    }

    private String formatDiagnosticPart(String label, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return ", " + label + "='" + truncateDiagnostic(value) + "'";
    }

    private String truncateDiagnostic(String value) {
        if (value.length() <= 500) {
            return value;
        }
        return value.substring(0, 500) + "...";
    }

    private boolean isAuthorizationFormattingDiagnostic(String diagnostic) {
        if (diagnostic == null) {
            return false;
        }
        String lower = diagnostic.toLowerCase();
        return lower.contains("authorization header is badly formatted")
                || lower.contains("invalid_token")
                || lower.contains("missing required authorization header");
    }

    List<McpConnectionAttempt> connectionAttempts(McpServerDefinition server) {
        TransportEndpoint primary = resolveTransportEndpoint(server);
        if (primary.sse()) {
            return List.of(
                    new McpConnectionAttempt(primary, STREAMABLE_HTTP_PROTOCOL_VERSIONS, null),
                    new McpConnectionAttempt(primary, STREAMABLE_HTTP_PROTOCOL_VERSIONS, HttpClient.Version.HTTP_1_1));
        }

        List<McpConnectionAttempt> attempts = new ArrayList<>();
        for (TransportEndpoint endpoint : streamableHttpEndpointCandidates(server)) {
            for (List<String> protocolVersions : STREAMABLE_HTTP_PROTOCOL_FALLBACKS) {
                attempts.add(new McpConnectionAttempt(endpoint, protocolVersions, null));
                attempts.add(new McpConnectionAttempt(endpoint, protocolVersions, HttpClient.Version.HTTP_1_1));
            }
        }
        return attempts;
    }

    private List<TransportEndpoint> streamableHttpEndpointCandidates(McpServerDefinition server) {
        URI uri = URI.create(server.url().strip());
        String baseUri = uri.getScheme() + "://" + uri.getRawAuthority();
        String query = uri.getRawQuery();
        Set<String> endpoints = new LinkedHashSet<>();
        String rawPath = uri.getRawPath();
        if (rawPath != null && !rawPath.isBlank() && !"/".equals(rawPath)) {
            endpoints.add(withQuery(rawPath, query));
        }
        endpoints.add(resolveTransportEndpoint(server).endpoint());
        if (endpoints.stream().noneMatch(endpoint -> endpoint.startsWith("/mcp"))) {
            endpoints.add(withQuery("/mcp", query));
        }
        return endpoints.stream()
                .map(endpoint -> new TransportEndpoint(false, baseUri, endpoint))
                .toList();
    }

    TransportEndpoint resolveTransportEndpoint(McpServerDefinition server) {
        URI uri = URI.create(server.url().strip());
        String type = server.type() != null ? server.type().toLowerCase() : "";
        boolean sse = type.contains("sse");
        String baseUri = uri.getScheme() + "://" + uri.getRawAuthority();
        String path = uri.getRawPath();
        String endpoint;
        if (sse) {
            endpoint = normalizeSseEndpoint(path);
        } else {
            endpoint = normalizeStreamableHttpEndpoint(path);
        }
        if (uri.getRawQuery() != null && !uri.getRawQuery().isBlank()) {
            endpoint = withQuery(endpoint, uri.getRawQuery());
        }
        return new TransportEndpoint(sse, baseUri, endpoint);
    }

    private String withQuery(String endpoint, String query) {
        if (query == null || query.isBlank() || endpoint.contains("?")) {
            return endpoint;
        }
        return endpoint + "?" + query;
    }

    private String normalizeSseEndpoint(String path) {
        if (path == null || path.isBlank() || "/".equals(path)) {
            return "/sse";
        }
        String normalized = trimTrailingSlash(path);
        if (normalized.endsWith("/sse")) {
            return normalized;
        }
        return normalized + "/sse";
    }

    private String normalizeStreamableHttpEndpoint(String path) {
        if (path == null || path.isBlank() || "/".equals(path)) {
            return "/mcp";
        }
        return trimTrailingSlash(path);
    }

    private String trimTrailingSlash(String path) {
        String normalized = path;
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /** Records the OAuth token the request carries in {@code progress}, so a rejection drops exactly that token. */
    void applyHeaders(HttpRequest.Builder request, McpServerDefinition server,
                              AttemptProgress progress) {
        if (server.headers() != null) {
            server.headers().forEach((name, value) -> setHeader(request, name, expose(value)));
        }
        if (!hasConfiguredHeader(server, "user-agent")) {
            request.header("User-Agent", CLIENT_NAME + "/" + applicationVersion.get());
        }
        String authorization = hasConfiguredHeader(server, "authorization") ? null : authorizationValue(server, progress);
        if (authorization != null) {
            setHeader(request, "Authorization", authorization);
        }
    }

    /** The OAuth access token, else the static authorization token, formatted as a header value; null if none. */
    private String authorizationValue(McpServerDefinition server, AttemptProgress progress) {
        if (server.oauth() != null) {
            String token = oauthTokenProvider.accessToken(server.oauth());
            progress.oauthToken = token;
            return "Bearer " + token;
        }
        String authorizationToken = expose(server.authorizationToken());
        return authorizationToken == null || authorizationToken.isBlank()
                ? null : formatAuthorizationHeader(authorizationToken);
    }

    /**
     * Prevents a header value from reaching the log or a tool result: the {@code IllegalArgumentException}
     * that jdk.internal.net.http.HttpRequestBuilderImpl#checkNameAndValue(java.lang.String, java.lang.String)
     * raises for a rejected value quotes that value in its message.
     */
    private void setHeader(HttpRequest.Builder request, String name, String value) {
        try {
            request.header(name, value);
        } catch (IllegalArgumentException e) {
            throw new KeyResolveException(("""
                    Header '%s' cannot be sent: the configured name, or the value a \
                    secret reference resolved to, is not valid in an HTTP header. Check it for line breaks \
                    or control characters.""").formatted(name));
        }
    }

    /**
     * Resolves the {@code ${type:key}} references of a configured credential. This happens here,
     * as late as possible, so the plain secret only exists while the request is being built.
     * <p>
     * A resolved value arrives already stripped from {@link SecretTemplate}, so a secret that
     * carries a trailing newline - as one read from a file commonly does - does not reach the
     * JDK, which would refuse it as a header value.
     *
     * @throws KeyResolveException if a reference names an invalid key
     */
    private String expose(SecretTemplate template) {
        return template == null ? null : template.expose();
    }

    private boolean hasConfiguredHeader(McpServerDefinition server, String headerName) {
        return server.headers() != null && server.headers().keySet().stream()
                .anyMatch(headerName::equalsIgnoreCase);
    }

    private String formatAuthorizationHeader(String token) {
        String trimmed = token.strip();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())
                || trimmed.regionMatches(true, 0, "Basic ", 0, "Basic ".length())) {
            return trimmed;
        }
        return "Bearer " + trimmed;
    }

    private Map<String, Object> parseArguments(List<String> args) {
        if (args == null || args.isEmpty()) {
            return Map.of();
        }
        if (args.size() == 1) {
            String raw = args.getFirst();
            if (raw != null && !raw.isBlank()) {
                try {
                    return objectMapper.readValue(raw, new TypeReference<>() {});
                } catch (Exception ignored) {
                    return Map.of("value", raw);
                }
            }
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (int i = 0; i < args.size(); i++) {
            arguments.put("arg" + i, args.get(i));
        }
        return arguments;
    }

    private String formatToolResult(McpSchema.CallToolResult result) {
        StringBuilder sb = new StringBuilder();
        if (result.structuredContent() != null) {
            appendJson(sb, result.structuredContent());
        }
        if (result.content() != null) {
            for (McpSchema.Content content : result.content()) {
                if (content instanceof McpSchema.TextContent textContent) {
                    sb.append(textContent.text()).append("\n");
                } else {
                    appendJson(sb, content);
                }
            }
        }
        if (sb.isEmpty()) {
            return "(no output)";
        }
        return sb.toString().strip();
    }

    private void appendJson(StringBuilder sb, Object value) {
        try {
            sb.append(objectMapper.writeValueAsString(value)).append("\n");
        } catch (Exception e) {
            sb.append(value).append("\n");
        }
    }

    private String truncateOutput(String output) {
        if (output == null) {
            return "";
        }
        if (output.length() <= MAX_TOOL_OUTPUT_CHARS) {
            return output;
        }
        return output.substring(0, MAX_TOOL_OUTPUT_CHARS) + "\n... (output truncated)";
    }

    private String sanitizeName(String name) {
        String value = name == null || name.isBlank() ? "mcp" : name.strip();
        String sanitized = value.replaceAll("[^A-Za-z0-9_.-]", "-");
        return sanitized.isBlank() ? "mcp" : sanitized;
    }

    private record CacheKey(Long id, Instant updatedAt, int jsonHash) {
        static CacheKey from(McpConfiguration configuration) {
            return new CacheKey(configuration.getId(), configuration.getUpdatedAt(),
                    Objects.hashCode(configuration.getJsonContent()));
        }
    }

    /** What one connection attempt did, as far as a token rejection is concerned. */
    static final class AttemptProgress {
        /** The OAuth access token the attempt's requests carried; null until the first one was built. */
        volatile String oauthToken;
        /** Whether the {@code initialize} handshake has completed. */
        volatile boolean initialized;
    }

    /** Control flow of {@link #withTokenRetry}: carries no stack trace. */
    private static final class TokenRejectedException extends RuntimeException {
        TokenRejectedException() {
            super(null, null, false, false);
        }
    }

    record TransportEndpoint(boolean sse, String baseUri, String endpoint) {
    }

    record McpConnectionAttempt(TransportEndpoint endpoint, List<String> protocolVersions,
                                HttpClient.Version httpVersion) {

        String describe() {
            return (endpoint.sse() ? "sse" : "streamable-http")
                    + " " + endpoint.baseUri() + endpoint.endpoint()
                    + ", protocols=" + protocolVersions
                    + ", httpVersion=" + (httpVersion == null ? "default" : httpVersion);
        }
    }
}
