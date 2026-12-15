package org.remus.giteabot.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The AI clients leave retrying to {@link RetryAiClient}: HttpClient must not repeat a request on
 * its own, which it does by default for HTTP 429 and 503.
 */
class AiRestClientBuildersTest {

    @RegisterExtension
    final StubHttpServer server = new StubHttpServer();

    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> transferEncoding = new AtomicReference<>();

    @BeforeEach
    void startServer() {
        server.createContext("/unavailable", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", server.baseUrl() + "/target");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/echo", exchange -> {
            transferEncoding.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
            StubHttpServer.drain(exchange);
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    @Test
    void sendsAnUnavailableRequestOnlyOnce() {
        RestClient client = aiBuilders(ClientHttpRequestFactoryBuilder.httpComponents()).builder().build();

        assertThatThrownBy(() -> client.post().uri(server.baseUrl() + "/unavailable").retrieve().toBodilessEntity())
                .isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);
        assertThat(requests).hasValue(1);
    }

    /** Guards the test above: without the AI builders, HttpClient does repeat the request. */
    @Test
    void theApplicationsHttpClientRepeatsAnUnavailableRequest() {
        RestClient client = RestClient.builder()
                .requestFactory(ClientHttpRequestFactoryBuilder.httpComponents().build(HttpClientSettings.defaults()))
                .build();

        assertThatThrownBy(() -> client.post().uri(server.baseUrl() + "/unavailable").retrieve().toBodilessEntity())
                .isInstanceOf(HttpServerErrorException.ServiceUnavailable.class);
        assertThat(requests).hasValue(2);
    }

    @Test
    void keepsTheApplicationsHttpClientCustomizations() {
        AtomicBoolean customized = new AtomicBoolean();

        aiBuilders(ClientHttpRequestFactoryBuilder.httpComponents()
                .withHttpClientCustomizer(builder -> customized.set(true))).builder();

        assertThat(customized).isTrue();
    }

    @Test
    void leavesOtherHttpClientsUnchanged() {
        var jdk = ClientHttpRequestFactoryBuilder.jdk();

        assertThat(AiRestClientBuilders.withoutAutomaticRetries(jdk)).isSameAs(jdk);
    }

    @Test
    void appliesTheRequestedRedirectHandling() {
        var builders = new AiRestClientBuilders(RestClient.builder(), ClientHttpRequestFactoryBuilder.httpComponents(),
                HttpClientSettings.defaults().withRedirects(HttpRedirects.FOLLOW));

        builders.builder().build().get().uri(server.baseUrl() + "/redirect").retrieve().toBodilessEntity();
        assertThat(requests).as("follows redirects as configured").hasValue(1);

        var status = builders.builder(HttpRedirects.DONT_FOLLOW).build()
                .get().uri(server.baseUrl() + "/redirect").retrieve().toBodilessEntity().getStatusCode();
        assertThat(status.value()).isEqualTo(307);
        assertThat(requests).as("does not follow the redirect").hasValue(1);
    }

    /** The model time of an attempt is measured on every AI client the builders make. */
    @Test
    void timesTheExchangesOfAnAttempt() {
        RestClient client = aiBuilders(ClientHttpRequestFactoryBuilder.httpComponents()).builder().build();
        AuditRun run = TestAuditRuns.openUnstored("test", null);
        try {
            run.beginAttempt();
            client.post().uri(server.baseUrl() + "/echo").body(Map.of("prompt", "hi")).retrieve().body(String.class);

            assertThat(run.getAttemptExchangeNanos()).isPositive();
        } finally {
            AiAuditContext.clear();
        }
    }

    /**
     * Request bodies are streamed, not held in memory first: agent prompts can be large. A body
     * buffered before sending would go out with a Content-Length instead of chunked.
     */
    @Test
    void streamsRequestBodies() {
        RestClient client = aiBuilders(ClientHttpRequestFactoryBuilder.httpComponents()).builder().build();

        client.post().uri(server.baseUrl() + "/echo").body(Map.of("prompt", "x".repeat(100_000)))
                .retrieve().body(String.class);

        assertThat(transferEncoding).hasValue("chunked");
    }

    private static AiRestClientBuilders aiBuilders(ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder) {
        return new AiRestClientBuilders(RestClient.builder(), requestFactoryBuilder, HttpClientSettings.defaults());
    }
}
