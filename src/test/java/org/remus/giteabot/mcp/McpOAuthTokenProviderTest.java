package org.remus.giteabot.mcp;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.secret.FakeSecretSource;
import org.remus.giteabot.secret.SecretSourceRegistry;
import org.remus.giteabot.secret.SecretTemplateParser;
import org.remus.giteabot.util.MutableClock;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class McpOAuthTokenProviderTest {

    private final SecretTemplateParser secrets = new SecretTemplateParser(new SecretSourceRegistry(List.of(
            FakeSecretSource.of("env", Map.of("CLIENT_ID", "my client", "CLIENT_SECRET", "p@ss:word")))));

    private HttpServer server;
    private final List<RecordedRequest> requests = new ArrayList<>();
    private final AtomicInteger tokenCounter = new AtomicInteger();
    private volatile int status = 200;
    private volatile String responseBody;
    /** When set, the token endpoint answers only after the latch is released. */
    private volatile CountDownLatch gate;
    private MutableClock clock;
    private McpOAuthTokenProvider provider;

    record RecordedRequest(String authorization, String contentType, String body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        // the stub server speaks plain HTTP; the application itself never accepts that
        provider = new McpOAuthTokenProvider(clock, true);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            synchronized (requests) {
                requests.add(new RecordedRequest(exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("Content-Type"), body));
            }
            CountDownLatch holdResponse = gate;
            if (holdResponse != null) {
                try {
                    holdResponse.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            String response = responseBody != null ? responseBody
                    : "{\"access_token\":\"token-" + tokenCounter.incrementAndGet()
                    + "\",\"token_type\":\"Bearer\",\"expires_in\":3600}";
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.getBytes(StandardCharsets.UTF_8).length);
            exchange.getResponseBody().write(response.getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private McpOAuthConfig config(McpOAuthConfig.AuthMethod method, String scope, String audience) {
        return new McpOAuthConfig("http://127.0.0.1:" + server.getAddress().getPort() + "/token",
                secrets.parse("${env:CLIENT_ID}"), secrets.parse("${env:CLIENT_SECRET}"), scope, audience, method);
    }

    @Test
    void accessToken_sendsClientCredentialsGrantWithBasicAuthentication() {
        String token = provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, "mcp.read mcp.write", "https://api"));

        assertEquals("token-1", token);
        RecordedRequest request = requests.getFirst();
        // RFC 6749 section 2.3.1 and appendix B: id and secret are percent-encoded (a space is %20, not '+')
        // before the base64 encoding
        String expected = "Basic " + Base64.getEncoder().encodeToString("my%20client:p%40ss%3Aword".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, request.authorization());
        assertEquals("application/x-www-form-urlencoded", request.contentType());
        assertEquals("grant_type=client_credentials&scope=mcp.read+mcp.write&audience=https%3A%2F%2Fapi", request.body());
    }

    @Test
    void accessToken_sendsCredentialsInTheBodyForPostAuthentication() {
        provider.accessToken(config(McpOAuthConfig.AuthMethod.POST, null, null));

        RecordedRequest request = requests.getFirst();
        assertNull(request.authorization());
        assertEquals("grant_type=client_credentials&client_id=my+client&client_secret=p%40ss%3Aword", request.body());
    }

    @Test
    void accessToken_reusesTheCachedTokenUntilShortlyBeforeItExpires() {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);

        assertEquals("token-1", provider.accessToken(config));
        clock.advance(Duration.ofSeconds(3500));
        assertEquals("token-1", provider.accessToken(config));
        assertEquals(1, requests.size());

        // expires_in is 3600 s and the token is refreshed 60 s early
        clock.advance(Duration.ofSeconds(50));
        assertEquals("token-2", provider.accessToken(config));
        assertEquals(2, requests.size());
    }

    @Test
    void invalidate_forcesANewTokenRequestWhenTheCachedTokenIsTheRejectedOne() {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);
        String rejected = provider.accessToken(config);

        provider.invalidate(config, rejected);

        assertEquals("token-2", provider.accessToken(config));
    }

    @Test
    void invalidate_keepsAFresherTokenThatAlreadyReplacedTheRejectedOne() {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);
        String rejected = provider.accessToken(config);
        provider.invalidate(config, rejected);
        assertEquals("token-2", provider.accessToken(config));

        // a second request that carried the old token is rejected as well
        provider.invalidate(config, rejected);

        assertEquals("token-2", provider.accessToken(config));
        assertEquals(2, requests.size());
    }

    @Test
    void accessToken_issuesOneTokenRequestForConcurrentCallers() throws Exception {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);
        gate = new CountDownLatch(1);
        int callers = 8;
        CyclicBarrier start = new CyclicBarrier(callers);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return provider.accessToken(config);
                }));
            }
            // the one token request is in flight, held by the gate, while the other callers wait for it
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (requestCount() == 0 && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            gate.countDown();
            for (Future<String> result : results) {
                assertEquals("token-1", result.get(10, TimeUnit.SECONDS));
            }
            assertEquals(1, requestCount());
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void accessToken_sharesAFailedTokenRequestWithConcurrentCallers() throws Exception {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);
        status = 503;
        responseBody = "{\"error\":\"temporarily_unavailable\"}";
        gate = new CountDownLatch(1);
        int callers = 8;
        CyclicBarrier start = new CyclicBarrier(callers);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return provider.accessToken(config);
                }));
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (requestCount() == 0 && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            // let the other callers reach the in-flight request before it fails; a caller arriving after
            // the failure would legitimately send a request of its own
            Thread.sleep(300);
            gate.countDown();
            for (Future<String> result : results) {
                assertThatThrownBy(() -> result.get(10, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(McpOAuthException.class)
                        .hasMessageContaining("temporarily_unavailable");
            }
            assertEquals(1, requestCount());
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void accessToken_doesNotRememberAFailedTokenRequest() {
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);
        status = 503;
        responseBody = "{\"error\":\"temporarily_unavailable\"}";
        assertThatThrownBy(() -> provider.accessToken(config)).isInstanceOf(McpOAuthException.class);

        status = 200;
        responseBody = null;

        assertEquals("token-1", provider.accessToken(config));
        assertEquals(2, requestCount());
    }

    private int requestCount() {
        synchronized (requests) {
            return requests.size();
        }
    }

    @Test
    void accessToken_refusesAPlainHttpTokenUrlWithoutSendingTheSecret() {
        McpOAuthTokenProvider strict = new McpOAuthTokenProvider(clock, false);
        McpOAuthConfig remoteHttp = new McpOAuthConfig("http://idp.example.com/token",
                secrets.parse("${env:CLIENT_ID}"), secrets.parse("${env:CLIENT_SECRET}"), null, null,
                McpOAuthConfig.AuthMethod.BASIC);

        assertThatThrownBy(() -> strict.accessToken(remoteHttp))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("must use HTTPS")
                .hasMessageNotContaining("p@ss:word");
        // not even a local server is exempt: the stub is reachable, but the request is never sent
        assertThatThrownBy(() -> strict.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("must use HTTPS");
        assertEquals(0, requests.size());
    }

    @Test
    void accessToken_refusesATokenUrlWithoutAScheme() {
        McpOAuthConfig noScheme = new McpOAuthConfig("idp.example.com/token",
                secrets.parse("${env:CLIENT_ID}"), secrets.parse("${env:CLIENT_SECRET}"), null, null,
                McpOAuthConfig.AuthMethod.BASIC);

        assertThatThrownBy(() -> provider.accessToken(noScheme))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("must use HTTPS");
    }

    @Test
    void accessToken_refusesAnHttpsTokenUrlWithoutAHostBeforeSendingAnything() {
        McpOAuthConfig noHost = new McpOAuthConfig("https:/token",
                secrets.parse("${env:CLIENT_ID}"), secrets.parse("${env:CLIENT_SECRET}"), null, null,
                McpOAuthConfig.AuthMethod.BASIC);

        // an McpOAuthException, not the IllegalArgumentException of the HTTP request builder, so the
        // caller reports it at once instead of treating it as a connection failure
        assertThatThrownBy(() -> provider.accessToken(noHost))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("has no host");
        assertEquals(0, requests.size());
    }

    @Test
    void accessToken_reportsAnEmptyErrorBodyAsAnOAuthFailure() {
        status = 502;
        responseBody = "";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("HTTP 502");
    }

    @Test
    void accessToken_reportsAnEmptySuccessBodyAsAMissingToken() {
        responseBody = "";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("no access_token");
    }

    @Test
    void accessToken_removesControlCharactersFromTheProvidersErrorText() {
        status = 400;
        responseBody = "{\"error\":\"invalid_request\",\"error_description\":\"bad\\n2026-01-01 WARN forged\\tline\"}";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("bad?2026-01-01 WARN forged?line")
                .satisfies(e -> assertFalse(e.getMessage().contains("\n") || e.getMessage().contains("\t")));
    }

    @Test
    void accessToken_usesFiveMinutesWhenTheResponseHasNoExpiry() {
        responseBody = "{\"access_token\":\"short\"}";
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);

        provider.accessToken(config);
        // a 300 s token is refreshed 30 s (a tenth of its lifetime) early
        clock.advance(Duration.ofSeconds(260));
        provider.accessToken(config);
        assertEquals(1, requests.size());

        clock.advance(Duration.ofSeconds(20));
        provider.accessToken(config);
        assertEquals(2, requests.size());
    }

    @Test
    void accessToken_keepsAShortLivedTokenUsableInsteadOfRequestingOnePerCall() {
        responseBody = "{\"access_token\":\"short\",\"expires_in\":30}";
        McpOAuthConfig config = config(McpOAuthConfig.AuthMethod.BASIC, null, null);

        // a flat 60 s margin would make a 30 s token unusable the moment it is issued
        provider.accessToken(config);
        provider.accessToken(config);
        assertEquals(1, requests.size());

        // the margin of a 30 s token is 3 s
        clock.advance(Duration.ofSeconds(28));
        provider.accessToken(config);
        assertEquals(2, requests.size());
    }

    @Test
    void accessToken_reportsTheOAuthErrorWithoutLeakingCredentials() {
        status = 401;
        responseBody = "{\"error\":\"invalid_client\",\"error_description\":\"Client authentication failed\"}";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("HTTP 401")
                .hasMessageContaining("invalid_client")
                .hasMessageContaining("Client authentication failed")
                .hasMessageNotContaining("p@ss:word")
                .hasMessageNotContaining("p%40ss");
    }

    @Test
    void accessToken_doesNotEchoAnUnstructuredErrorBody() {
        status = 500;
        responseBody = "<html>internal details</html>";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("HTTP 500")
                .hasMessageNotContaining("internal details");
    }

    @Test
    void accessToken_failsWhenTheResponseHasNoAccessToken() {
        responseBody = "{\"token_type\":\"Bearer\"}";

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("no access_token");
    }

    @Test
    void accessToken_failsForAnUnreachableTokenEndpoint() {
        server.stop(0);

        assertThatThrownBy(() -> provider.accessToken(config(McpOAuthConfig.AuthMethod.BASIC, null, null)))
                .isInstanceOf(McpOAuthException.class)
                .hasMessageContaining("OAuth token request");
    }

    @Test
    void accessToken_keepsTokensOfDifferentClientsApart() {
        McpOAuthConfig first = config(McpOAuthConfig.AuthMethod.BASIC, "a", null);
        McpOAuthConfig second = config(McpOAuthConfig.AuthMethod.BASIC, "b", null);

        assertEquals("token-1", provider.accessToken(first));
        assertEquals("token-2", provider.accessToken(second));
        assertEquals("token-1", provider.accessToken(first));
        assertEquals(2, requests.size());
    }

}
