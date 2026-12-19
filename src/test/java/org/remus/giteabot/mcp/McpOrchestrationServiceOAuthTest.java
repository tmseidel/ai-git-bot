package org.remus.giteabot.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.EncryptionService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.ApplicationVersion;
import org.remus.giteabot.secret.FakeSecretSource;
import org.remus.giteabot.secret.SecretSourceRegistry;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs the OAuth flow against a local identity provider and a minimal streamable-HTTP MCP server. */
class McpOrchestrationServiceOAuthTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final EncryptionService encryptionService = new EncryptionService("test-key");
    private final McpOAuthTokenProvider oauthTokenProvider = new McpOAuthTokenProvider(Clock.systemUTC(), true);
    private final McpOrchestrationService service = new McpOrchestrationService(
            new McpServerDiscovery(new McpConfigurationParser(new SecretTemplateParser(new SecretSourceRegistry(
                    List.of(FakeSecretSource.of("env", Map.of("CLIENT_ID", "bot", "CLIENT_SECRET", "hunter2"))))))),
            encryptionService,
            new ApplicationVersion(new StaticListableBeanFactory().getBeanProvider(BuildProperties.class)),
            oauthTokenProvider);

    private HttpServer idp;
    private HttpServer mcp;
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final List<String> mcpAuthorizations = new CopyOnWriteArrayList<>();
    private volatile int tokenStatus = 200;
    /** The token the MCP server accepts. */
    private volatile String acceptedToken = "token-1";
    /** The result the stub returns for {@code tools/call}; tests can swap in non-text content. */
    private volatile String toolCallResult = "{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}],\"isError\":false}";

    @BeforeEach
    void setUp() throws IOException {
        idp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        idp.createContext("/token", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int n = tokenRequests.incrementAndGet();
            String body = tokenStatus == 200
                    ? "{\"access_token\":\"token-" + n + "\",\"expires_in\":3600}"
                    : "{\"error\":\"invalid_client\"}";
            respond(exchange, tokenStatus, "application/json", body);
        });
        idp.start();

        mcp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcp.createContext("/mcp", this::handleMcp);
        mcp.start();
    }

    @AfterEach
    void tearDown() {
        idp.stop(0);
        mcp.stop(0);
    }

    private void handleMcp(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        mcpAuthorizations.add(String.valueOf(authorization));
        byte[] requestBody = exchange.getRequestBody().readAllBytes();
        if (!("Bearer " + acceptedToken).equals(authorization)) {
            exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer error=\"invalid_token\"");
            respond(exchange, 401, "text/plain", "unauthorized");
            return;
        }
        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "text/plain", "");
            return;
        }
        JsonNode request = MAPPER.readTree(new String(requestBody, StandardCharsets.UTF_8));
        String method = request.path("method").asString();
        String id = request.has("id") ? request.get("id").toString() : null;
        String result = switch (method) {
            case "initialize" -> "{\"protocolVersion\":" + request.path("params").path("protocolVersion")
                    + ",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"stub\",\"version\":\"1\"}}";
            case "tools/list" -> """
                    {"tools":[{"name":"ping","description":"Ping","inputSchema":{\
                    "$schema":"http://json-schema.org/draft-07/schema#","$id":"urn:ping","$comment":"stub",\
                    "type":"object","properties":{"query":{"type":"string"}},"required":["query"],\
                    "additionalProperties":false,"$defs":{"q":{"type":"string"}},\
                    "oneOf":[{"required":["query"]}],"patternProperties":{"^x-":{}}}}]}""";
            case "tools/call" -> toolCallResult;
            default -> null;
        };
        if (id == null || result == null) {
            respond(exchange, 202, "application/json", "");
            return;
        }
        respond(exchange, 200, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}");
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private McpConfiguration configuration(String extraServerFields) {
        return configuration("streamable-http", extraServerFields);
    }

    private McpConfiguration configuration(String type, String extraServerFields) {
        McpConfiguration configuration = new McpConfiguration();
        configuration.setName("oauth");
        configuration.setJsonContent(encryptionService.encrypt("""
                [{"name":"oauth","type":"%s","url":"http://127.0.0.1:%d/mcp",%s
                  "oauth":{"token_url":"http://127.0.0.1:%d/token","client_id":"${env:CLIENT_ID}",
                           "client_secret":"${env:CLIENT_SECRET}"}}]
                """.formatted(type, mcp.getAddress().getPort(), extraServerFields, idp.getAddress().getPort())));
        return configuration;
    }

    @Test
    void applyHeaders_sendsTheFetchedTokenAsBearer() {
        McpServerDefinition server = service.discoverServers(configuration("")).getFirst();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1/mcp")).GET();

        service.applyHeaders(request, server, new McpOrchestrationService.AttemptProgress());

        assertEquals("Bearer token-1", request.build().headers().firstValue("Authorization").orElseThrow());
        assertEquals(1, tokenRequests.get());
    }

    @Test
    void applyHeaders_prefersAnExplicitAuthorizationHeaderAndFetchesNoToken() {
        McpServerDefinition server = service.discoverServers(
                configuration("\"headers\":{\"Authorization\":\"Bearer explicit\"},")).getFirst();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1/mcp")).GET();

        service.applyHeaders(request, server, new McpOrchestrationService.AttemptProgress());

        assertEquals("Bearer explicit", request.build().headers().firstValue("Authorization").orElseThrow());
        assertEquals(0, tokenRequests.get());
    }

    @Test
    void applyHeaders_prefersOAuthOverAStaticAuthorizationToken() {
        McpServerDefinition server = service.discoverServers(
                configuration("\"authorization_token\":\"static\",")).getFirst();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1/mcp")).GET();

        service.applyHeaders(request, server, new McpOrchestrationService.AttemptProgress());

        assertEquals("Bearer token-1", request.build().headers().firstValue("Authorization").orElseThrow());
    }

    @Test
    void discoverAndExecute_useOneTokenForAllCalls() {
        McpConfiguration configuration = configuration("");

        McpToolCatalog catalog = service.discoverTools(configuration);
        ToolResult result = service.executeTool(configuration, catalog, "mcp:oauth:ping", List.of());

        assertTrue(result.success(), result.error());
        assertEquals("pong", result.output());
        assertEquals(1, tokenRequests.get());
        assertTrue(mcpAuthorizations.stream().allMatch("Bearer token-1"::equals), mcpAuthorizations.toString());
    }

    @Test
    void discoverTools_keepsOnlyTheTopLevelSchemaKeywordsThe1xSdkKept() {
        McpToolCatalog catalog = service.discoverTools(configuration(""));

        McpToolDefinition ping = catalog.find("mcp:oauth:ping").orElseThrow();
        assertEquals(Map.of(
                "type", "object",
                "properties", Map.of("query", Map.of("type", "string")),
                "required", List.of("query"),
                "additionalProperties", false,
                "$defs", Map.of("q", Map.of("type", "string"))), ping.inputSchema());
    }

    @Test
    void executeTool_serializesNonTextContentWithItsType() throws Exception {
        toolCallResult = """
                {"content":[{"type":"image","data":"AAAA","mimeType":"image/png"}],"isError":false}""";
        McpConfiguration configuration = configuration("");

        McpToolCatalog catalog = service.discoverTools(configuration);
        ToolResult result = service.executeTool(configuration, catalog, "mcp:oauth:ping", List.of());

        assertTrue(result.success(), result.error());
        JsonNode content = MAPPER.readTree(result.output());
        assertEquals("image", content.path("type").asString());
        assertEquals("AAAA", content.path("data").asString());
        assertEquals("image/png", content.path("mimeType").asString());
    }

    @Test
    void executeTool_requestsANewTokenAndRetriesOnceWhenTheServerRejectsTheCachedOne() {
        McpConfiguration configuration = configuration("");
        McpToolCatalog catalog = service.discoverTools(configuration);
        assertEquals(1, tokenRequests.get());

        // the server revokes the token the bot still caches
        acceptedToken = "token-2";
        ToolResult result = service.executeTool(configuration, catalog, "mcp:oauth:ping", List.of());

        assertTrue(result.success(), result.error());
        assertEquals("pong", result.output());
        assertEquals(2, tokenRequests.get());
        assertEquals("Bearer token-2", mcpAuthorizations.getLast());
    }

    @Test
    void executeTool_givesUpAfterOneRetryWhenTheFreshTokenIsRejectedToo() {
        McpConfiguration configuration = configuration("");
        McpToolCatalog catalog = service.discoverTools(configuration);

        acceptedToken = "never";
        ToolResult result = service.executeTool(configuration, catalog, "mcp:oauth:ping", List.of());

        assertFalse(result.success());
        assertEquals(2, tokenRequests.get());
    }

    @Test
    void discoverTools_retriesOnceWithAFreshTokenWhenTheFirstOneIsRejected() {
        // the first token the IdP hands out is token-1; the server only accepts token-2
        acceptedToken = "token-2";

        McpToolCatalog catalog = service.discoverTools(configuration(""));

        assertTrue(catalog.find("mcp:oauth:ping").isPresent());
        assertEquals(2, tokenRequests.get());
    }

    @Test
    void discoverTools_retriesOnceWithAFreshTokenWhenAnSseServerFails() {
        // the SDK's SSE transport reports a rejected token as a generic error, so any failure of an
        // SSE server triggers one retry. An SSE connect that fails is only noticed when the initialization
        // times out, so the timeout is shortened; the discovery fails after that one retry.
        mcp.stop(0);
        service.requestTimeout = Duration.ofSeconds(1);

        McpToolCatalog catalog = service.discoverTools(configuration("sse", ""));

        assertTrue(catalog.find("mcp:oauth:ping").isEmpty());
        assertEquals(2, tokenRequests.get());
    }

    /** The progress of an attempt whose requests carried the server's current OAuth token. */
    private McpOrchestrationService.AttemptProgress attemptWithToken(McpServerDefinition server, boolean initialized) {
        McpOrchestrationService.AttemptProgress progress = new McpOrchestrationService.AttemptProgress();
        progress.oauthToken = oauthTokenProvider.accessToken(server.oauth());
        progress.initialized = initialized;
        return progress;
    }

    @Test
    void invalidateRejectedToken_retriesAnSseServerWhenTheHandshakeFails() {
        McpServerDefinition sse = service.discoverServers(configuration("sse", "")).getFirst();
        McpOrchestrationService.AttemptProgress progress = attemptWithToken(sse, false);

        assertTrue(service.invalidateRejectedToken(sse, new RuntimeException("Client failed to initialize"), progress));

        assertEquals("token-2", oauthTokenProvider.accessToken(sse.oauth()));
    }

    @Test
    void invalidateRejectedToken_doesNotRetryAnSseServerOnceTheHandshakeSucceeded() {
        // the tool call may have run already, and a retry would run it again
        McpServerDefinition sse = service.discoverServers(configuration("sse", "")).getFirst();
        McpOrchestrationService.AttemptProgress progress = attemptWithToken(sse, true);

        assertFalse(service.invalidateRejectedToken(sse, new RuntimeException("stream dropped"), progress));

        assertEquals("token-1", oauthTokenProvider.accessToken(sse.oauth()));
        assertEquals(1, tokenRequests.get());
    }

    @Test
    void invalidateRejectedToken_retriesAStreamableServerOnlyForAnAuthorizationError() {
        McpServerDefinition streamable = service.discoverServers(configuration("")).getFirst();
        McpOrchestrationService.AttemptProgress progress = attemptWithToken(streamable, true);

        assertFalse(service.invalidateRejectedToken(streamable, new RuntimeException("timeout"), progress));
        assertEquals("token-1", oauthTokenProvider.accessToken(streamable.oauth()));

        assertTrue(service.invalidateRejectedToken(streamable,
                new RuntimeException(new McpHttpClientTransportAuthorizationException("401", null, null)), progress));
        assertEquals("token-2", oauthTokenProvider.accessToken(streamable.oauth()));
    }

    @Test
    void invalidateRejectedToken_keepsAFresherTokenThanTheOneTheAttemptUsed() {
        McpServerDefinition streamable = service.discoverServers(configuration("")).getFirst();
        McpOrchestrationService.AttemptProgress staleAttempt = attemptWithToken(streamable, true);
        // another thread already replaced the token this attempt used
        oauthTokenProvider.invalidate(streamable.oauth(), staleAttempt.oauthToken);
        assertEquals("token-2", oauthTokenProvider.accessToken(streamable.oauth()));

        service.invalidateRejectedToken(streamable,
                new RuntimeException(new McpHttpClientTransportAuthorizationException("401", null, null)), staleAttempt);

        assertEquals("token-2", oauthTokenProvider.accessToken(streamable.oauth()));
        assertEquals(2, tokenRequests.get());
    }

    @Test
    void invalidateRejectedToken_ignoresAnAttemptThatNeverBuiltARequest() {
        McpServerDefinition sse = service.discoverServers(configuration("sse", "")).getFirst();

        assertFalse(service.invalidateRejectedToken(sse, new RuntimeException("x"),
                new McpOrchestrationService.AttemptProgress()));
    }

    @Test
    void executeTool_reportsAFailedTokenRequestWithoutTryingEveryConnectionAttempt() {
        McpConfiguration configuration = configuration("");
        McpToolCatalog catalog = service.discoverTools(configuration);
        McpOAuthConfig oauth = service.discoverServers(configuration).getFirst().oauth();
        oauthTokenProvider.invalidate(oauth, oauthTokenProvider.accessToken(oauth));
        tokenStatus = 401;

        ToolResult result = service.executeTool(configuration, catalog, "mcp:oauth:ping", List.of());

        assertFalse(result.success());
        assertTrue(result.error().contains("invalid_client"), result.error());
        assertFalse(result.error().contains("hunter2"));
        // one request for discovery, one failed one for the call; no further attempts
        assertEquals(2, tokenRequests.get());
    }
}
