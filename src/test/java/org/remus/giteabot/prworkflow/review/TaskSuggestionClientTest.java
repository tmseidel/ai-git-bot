package org.remus.giteabot.prworkflow.review;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.config.InsightAllProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TaskSuggestionClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpServer server;
    private final AtomicReference<CapturedRequest> captured = new AtomicReference<>();
    private volatile int responseStatus = 200;
    private volatile String responseBody = "{\"suggestions\":[]}";
    private volatile CountDownLatch responseGate;

    record CapturedRequest(String method, String path, Headers headers, String body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        captured.set(null);
        responseGate = null;
        responseStatus = 200;
        responseBody = "{\"suggestions\":[]}";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/integrations/gitea/task-suggestions/", exchange -> {
            try {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                captured.set(new CapturedRequest(exchange.getRequestMethod(),
                        exchange.getRequestURI().getPath(), exchange.getRequestHeaders(), body));
                CountDownLatch gate = responseGate;
                if (gate != null) {
                    gate.await(5, TimeUnit.SECONDS);
                }
                byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(responseStatus, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // The client may have timed out and closed the connection.
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        CountDownLatch gate = responseGate;
        if (gate != null) {
            gate.countDown();
        }
        server.stop(0);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private InsightAllProperties properties() {
        InsightAllProperties properties = new InsightAllProperties();
        properties.setApiUrl(baseUrl() + "/");
        properties.setIntegrationToken("integration-secret");
        return properties;
    }

    private TaskSuggestionClient client(InsightAllProperties properties) {
        return new TaskSuggestionClient(properties, TestRestClientBuilders.fresh());
    }

    @Test
    void fetch_postsOnlyRepoAndPrNumberWithBearerAndParsesSuggestions() {
        responseBody = """
                {"suggestions":[{"title":"Order coupon","project_name":"Orders",
                "evidence":"Changed checkout paths","confirm_url":
                "https://insightall.example.com/#/task-associations/confirm/tok"}]}
                """;

        List<TaskSuggestion> result = client(properties()).fetch("acme/web", 42L);

        assertThat(result).containsExactly(new TaskSuggestion("Order coupon", "Orders",
                "Changed checkout paths",
                "https://insightall.example.com/#/task-associations/confirm/tok"));
        CapturedRequest request = captured.get();
        assertThat(request).isNotNull();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/api/integrations/gitea/task-suggestions/");
        assertThat(request.headers().getFirst("Authorization")).isEqualTo("Bearer integration-secret");
        assertThat(request.headers().getFirst("Content-Type")).startsWith("application/json");
        JsonNode body = MAPPER.readTree(request.body());
        assertThat(body.size()).isEqualTo(2);
        assertThat(body.get("repo_full_name").asString()).isEqualTo("acme/web");
        assertThat(body.get("number").asLong()).isEqualTo(42L);
    }

    @Test
    void fetch_emptySuggestionListReturnsEmpty() {
        responseBody = "{\"suggestions\":[]}";

        assertThat(client(properties()).fetch("acme/web", 7L)).isEmpty();
    }

    @Test
    void fetch_non2xxReturnsEmpty() {
        responseStatus = 500;
        responseBody = "{\"error\":\"boom\"}";

        assertThat(client(properties()).fetch("acme/web", 7L)).isEmpty();
    }

    @Test
    void fetch_malformedJsonReturnsEmpty() {
        responseStatus = 200;
        responseBody = "not json";

        assertThat(client(properties()).fetch("acme/web", 7L)).isEmpty();
    }

    @Test
    void fetch_timeoutReturnsEmptyWithinBoundedTime() {
        responseGate = new CountDownLatch(1);
        InsightAllProperties properties = properties();
        TaskSuggestionClient client = new TaskSuggestionClient(properties, TestRestClientBuilders.fresh(),
                Duration.ofMillis(100), Duration.ofMillis(150));

        long started = System.nanoTime();
        List<TaskSuggestion> result = client.fetch("acme/web", 7L);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertThat(result).isEmpty();
        assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void fetch_withoutCompleteConfigurationReturnsEmptyWithoutCallingServer() {
        InsightAllProperties properties = properties();
        properties.setIntegrationToken(" ");

        assertThat(client(properties).fetch("acme/web", 7L)).isEmpty();
        assertThat(captured.get()).isNull();
    }
}
