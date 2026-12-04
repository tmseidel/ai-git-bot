package org.remus.giteabot.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.remus.giteabot.ai.StubHttpServer;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The auto-configured {@link RestClient}s, which every AI and Git provider client is built from,
 * can hold more than HttpClient's default of 5 connections to one host at the same time.
 */
class HttpClientPoolConfigTest {

    /** More parallel requests than HttpClient's default of 5 connections per host. */
    private static final int PARALLEL_REQUESTS = 8;

    @RegisterExtension
    final StubHttpServer server = new StubHttpServer();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(HttpClientAutoConfiguration.class,
                    ImperativeHttpClientAutoConfiguration.class, RestClientAutoConfiguration.class))
            .withUserConfiguration(HttpClientPoolConfig.class)
            .withPropertyValues("http.client.max-connections=" + PARALLEL_REQUESTS);

    private final CountDownLatch arrived = new CountDownLatch(PARALLEL_REQUESTS);
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void holdEveryRequestUntilReleased() {
        // Every request needs its connection until the test releases them all.
        server.createContext("/", exchange -> {
            arrived.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void releaseRequests() {
        release.countDown();
    }

    @Test
    void requestsToOneHostAreNotLimitedToFiveConnections() {
        contextRunner.run(context -> {
            RestClient client = context.getBean(RestClient.Builder.class).baseUrl(server.baseUrl()).build();

            try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int i = 0; i < PARALLEL_REQUESTS; i++) {
                    callers.submit(() -> client.get().uri("/").retrieve().toBodilessEntity());
                }
                assertThat(arrived.await(5, TimeUnit.SECONDS))
                        .as("%d of %d requests in flight at once",
                                PARALLEL_REQUESTS - arrived.getCount(), PARALLEL_REQUESTS)
                        .isTrue();
                release.countDown();
            }
        });
    }
}
