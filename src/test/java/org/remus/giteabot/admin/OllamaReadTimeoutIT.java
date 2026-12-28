package org.remus.giteabot.admin;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.model.AiProviderType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.ai.ProviderRetryNotifier;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.config.AiFallbackProperties;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.config.AiUsageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves that {@code spring.http.clients.read-timeout} actually applies to the
 * Ollama AI client built through {@link AiClientFactory}: a server that delays
 * its response beyond the configured timeout must produce a read-timeout error
 * (not just hang).
 */
@SpringBootTest
@TestPropertySource(properties = "spring.http.clients.read-timeout=2s")
class OllamaReadTimeoutIT {

    @Autowired
    private AiClientFactory aiClientFactory;

    @Autowired
    private AiProviderRegistry providerRegistry;

    @Autowired
    private AiIntegrationService aiIntegrationService;

    @Autowired
    private AiUsageService aiUsageService;

    @Autowired
    private AiUsageProperties usageProperties;

    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/api/chat", exchange -> {
            try {
                // Delay well beyond the 2s read timeout before responding.
                Thread.sleep(10_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = ("{\"model\":\"test-model\",\"created_at\":\"2026-01-01T00:00:00Z\","
                    + "\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},\"done\":true,"
                    + "\"done_reason\":\"stop\",\"prompt_eval_count\":1,\"eval_count\":1}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void ollamaClientHonoursConfiguredReadTimeout() {
        AiIntegration integration = new AiIntegration();
        integration.setId(987654L);
        integration.setName("timeout-test");
        integration.setProviderType(AiProviderType.OLLAMA);
        integration.setApiUrl("http://localhost:" + server.getAddress().getPort());
        integration.setModel("test-model");
        integration.setMaxTokens(128);
        integration.setCreatedAt(Instant.now());
        integration.setUpdatedAt(Instant.now());

        AiClientFactory factory = new AiClientFactory(aiIntegrationService, providerRegistry,
                aiUsageService, usageProperties, new AiRetryProperties(), new ProviderRetryNotifier() {
                    @Override
                    public void retryScheduled(Event event) {
                    }

                    @Override
                    public void retriesExhausted(Event event) {
                    }
                }, new AiCreditCooldown(new AiFallbackProperties()));

        long start = System.nanoTime();
        ResourceAccessException ex = assertThrows(ResourceAccessException.class,
                () -> factory.getClient(integration).chat(List.of(), "user", List.of(), "system", null));
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(elapsedMillis < 9_000,
                "request should have timed out around 2s, took " + elapsedMillis + "ms");
        assertTrue(String.valueOf(ex.getMessage()).toLowerCase().contains("timed out")
                        || ex.getCause() instanceof SocketTimeoutException,
                "expected a read timeout, got: " + ex);
    }
}
