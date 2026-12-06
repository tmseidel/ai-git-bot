package org.remus.giteabot.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

    private static AiRestClientBuilders aiBuilders(ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder) {
        return new AiRestClientBuilders(RestClient.builder(), requestFactoryBuilder, HttpClientSettings.defaults());
    }
}
