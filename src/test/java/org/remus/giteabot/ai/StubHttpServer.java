package org.remus.giteabot.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * JUnit extension running a JDK {@link HttpServer} stub on a free port for each test, for driving
 * the real streaming AI clients over a socket. Register it with {@code @RegisterExtension}, add the
 * handlers with {@link #createContext}, {@link #start()} it and connect through {@link #restClient}.
 */
public final class StubHttpServer implements BeforeEachCallback, AfterEachCallback {

    private HttpServer server;

    @Override
    public void beforeEach(ExtensionContext context) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
    }

    @Override
    public void afterEach(ExtensionContext context) {
        if (server != null) {
            server.stop(0);
        }
    }

    public void createContext(String path, HttpHandler handler) {
        server.createContext(path, handler);
    }

    public void start() {
        server.start();
    }

    /** The stub's base URL, for clients that are built elsewhere. */
    public String baseUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /**
     * Returns a client for the stub over Apache HttpComponents, the way production applies
     * {@code spring.http.clients.read-timeout}: the read timeout bounds each socket read.
     */
    public RestClient restClient(long readTimeoutMillis) {
        RequestConfig cfg = RequestConfig.custom()
                .setConnectTimeout(2, TimeUnit.SECONDS)
                .setConnectionRequestTimeout(2, TimeUnit.SECONDS)
                .setResponseTimeout(readTimeoutMillis, TimeUnit.MILLISECONDS)
                .build();
        CloseableHttpClient hc = HttpClients.custom().setDefaultRequestConfig(cfg).build();
        return RestClient.builder()
                .baseUrl(baseUrl())
                .requestFactory(new HttpComponentsClientHttpRequestFactory(hc))
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    /** Consumes the request body so the client is not blocked writing it. */
    public static void drain(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            in.readAllBytes();
        }
    }
}
