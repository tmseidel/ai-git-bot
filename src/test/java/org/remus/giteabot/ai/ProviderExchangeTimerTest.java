package org.remus.giteabot.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The model time of an attempt is the time spent in HTTP exchanges with the provider: the bot's
 * own work before and after the request is left out.
 */
class ProviderExchangeTimerTest {

    private static final long PROVIDER_DELAY_MS = 300;
    private static final long BOOKKEEPING_MS = 250;

    @RegisterExtension
    final StubHttpServer server = new StubHttpServer();

    private RestClient client;
    private AuditRun run;

    @BeforeEach
    void setUp() {
        server.createContext("/slow", exchange -> {
            StubHttpServer.drain(exchange);
            sleep(PROVIDER_DELAY_MS);
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        // Headers and the first chunk right away, the rest later: like a streamed response.
        server.createContext("/streamed", exchange -> {
            StubHttpServer.drain(exchange);
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("{\"a\":1}\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                sleep(PROVIDER_DELAY_MS);
                out.write("{\"b\":2}\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/failing", exchange -> {
            StubHttpServer.drain(exchange);
            sleep(PROVIDER_DELAY_MS);
            exchange.sendResponseHeaders(500, -1); // not 503: HttpClient would repeat that one on its own
            exchange.close();
        });
        server.start();
        client = RestClient.builder()
                .baseUrl(server.baseUrl())
                .requestFactory(new ProviderExchangeTimer(new HttpComponentsClientHttpRequestFactory()))
                .build();
        run = TestAuditRuns.openUnstored("test", null);
    }

    @AfterEach
    void tearDown() {
        AiAuditContext.clear();
    }

    @Test
    void modelTimeIsTheExchangeWithoutTheBookkeepingAroundIt() {
        run.beginAttempt();
        sleep(BOOKKEEPING_MS);
        client.post().uri("/slow").body("{}").retrieve().body(String.class);
        sleep(BOOKKEEPING_MS);

        assertThat(run.attemptElapsedMs()).isGreaterThanOrEqualTo(PROVIDER_DELAY_MS + 2 * BOOKKEEPING_MS);
        assertThat(run.attemptModelTimeMs())
                .isGreaterThanOrEqualTo(PROVIDER_DELAY_MS)
                .isLessThan(PROVIDER_DELAY_MS + BOOKKEEPING_MS);
    }

    @Test
    void aStreamedExchangeEndsWithItsLastChunk() {
        run.beginAttempt();
        StreamingLineReader.streamLines(client, "/streamed", "{}", line -> { });

        assertThat(run.attemptModelTimeMs()).isGreaterThanOrEqualTo(PROVIDER_DELAY_MS);
    }

    @Test
    void aFailedExchangeIsTimedToo() {
        run.beginAttempt();
        sleep(BOOKKEEPING_MS);
        assertThatThrownBy(() -> client.post().uri("/failing").body("{}").retrieve().body(String.class))
                .isInstanceOf(HttpServerErrorException.class);

        assertThat(run.attemptModelTimeMs())
                .isGreaterThanOrEqualTo(PROVIDER_DELAY_MS)
                .isLessThan(PROVIDER_DELAY_MS + BOOKKEEPING_MS);
    }

    @Test
    void withoutAnExchangeTheWholeAttemptCounts() {
        run.beginAttempt();
        sleep(BOOKKEEPING_MS);

        assertThat(run.attemptModelTimeMs()).isGreaterThanOrEqualTo(BOOKKEEPING_MS);
    }

    /** Requests outside an attempt (connection tests, model lists) are not attributed to one. */
    @Test
    void requestsOutsideAnAttemptAreNotTimed() {
        run.beginAttempt();
        run.endAttempt();
        client.post().uri("/slow").body("{}").retrieve().body(String.class);

        assertThat(run.getAttemptExchangeNanos()).isZero();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
