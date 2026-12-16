package org.remus.giteabot.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.EncryptionService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.ApplicationVersion;
import org.remus.giteabot.secret.SecretSourceRegistry;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the HTTP+SSE client transport end-to-end against a minimal SSE MCP server. */
class McpOrchestrationServiceSseTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String AUTHORIZATION = "Bearer test-token";

    private final EncryptionService encryptionService = new EncryptionService("test-key");
    private final McpOrchestrationService service = new McpOrchestrationService(
            new McpServerDiscovery(new McpConfigurationParser(new SecretTemplateParser(new SecretSourceRegistry(List.of())))),
            encryptionService,
            new ApplicationVersion(new StaticListableBeanFactory().getBeanProvider(BuildProperties.class)),
            new McpOAuthTokenProvider());
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final List<SseConnection> connections = new CopyOnWriteArrayList<>();
    private ExecutorService executor;
    private HttpServer server;
    private volatile SseConnection activeConnection;

    @BeforeEach
    void setUp() throws IOException {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/mcp/sse", this::handleSse);
        server.createContext("/messages", this::handleMessages);
        server.start();
    }

    @AfterEach
    void tearDown() {
        connections.forEach(SseConnection::close);
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    void discoversAndCallsToolsOverRealSseTransport() {
        McpConfiguration configuration = new McpConfiguration();
        configuration.setName("sse");
        configuration.setJsonContent(encryptionService.encrypt("""
                [{"name":"sse","type":"sse","url":"http://127.0.0.1:%d/mcp","authorization_token":"test-token"}]
                """.formatted(server.getAddress().getPort())));

        McpToolCatalog catalog = service.discoverTools(configuration);
        McpToolDefinition ping = catalog.find("mcp:sse:ping").orElseThrow();
        assertEquals(Map.of("type", "object"), ping.inputSchema());

        ToolResult result = service.executeTool(configuration, catalog, "mcp:sse:ping", List.of());

        assertTrue(result.success(), result.error());
        assertEquals("pong", result.output());
        assertTrue(authorizations.size() >= 4, authorizations.toString());
        assertTrue(authorizations.stream().allMatch(AUTHORIZATION::equals), authorizations.toString());
    }

    private void handleSse(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(String.valueOf(authorization));
        if (!"GET".equals(exchange.getRequestMethod()) || !AUTHORIZATION.equals(authorization)) {
            respond(exchange, 401, "text/plain", "");
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        SseConnection connection = new SseConnection(exchange.getResponseBody());
        connections.add(connection);
        activeConnection = connection;
        try {
            connection.send("endpoint", "/messages");
            connection.awaitClosed();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // the client closed the stream
        } finally {
            connections.remove(connection);
            if (activeConnection == connection) {
                activeConnection = null;
            }
            exchange.close();
        }
    }

    private void handleMessages(HttpExchange exchange) throws IOException {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(String.valueOf(authorization));
        if (!"POST".equals(exchange.getRequestMethod()) || !AUTHORIZATION.equals(authorization)) {
            respond(exchange, 401, "text/plain", "");
            return;
        }
        byte[] requestBody = exchange.getRequestBody().readAllBytes();
        JsonNode request = MAPPER.readTree(new String(requestBody, StandardCharsets.UTF_8));
        String method = request.path("method").asString();
        String id = request.has("id") ? request.get("id").toString() : null;
        String result = switch (method) {
            case "initialize" -> "{\"protocolVersion\":" + request.path("params").path("protocolVersion")
                    + ",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"sse-stub\",\"version\":\"1\"}}";
            case "tools/list" -> "{\"tools\":[{\"name\":\"ping\",\"description\":\"Ping\","
                    + "\"inputSchema\":{\"type\":\"object\"}}]}";
            case "tools/call" -> "{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}],\"isError\":false}";
            default -> null;
        };
        if (id == null || result == null) {
            respond(exchange, 202, "application/json", "");
            return;
        }
        SseConnection connection = activeConnection;
        if (connection == null) {
            respond(exchange, 503, "text/plain", "");
            return;
        }
        connection.send("message", "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}");
        respond(exchange, 202, "application/json", "");
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private static final class SseConnection {
        private final OutputStream output;
        private final CountDownLatch closed = new CountDownLatch(1);

        private SseConnection(OutputStream output) {
            this.output = output;
        }

        synchronized void send(String event, String data) throws IOException {
            output.write(("event: " + event + "\ndata: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
            output.flush();
        }

        void awaitClosed() throws InterruptedException {
            closed.await(30, TimeUnit.SECONDS);
        }

        void close() {
            closed.countDown();
        }
    }
}
