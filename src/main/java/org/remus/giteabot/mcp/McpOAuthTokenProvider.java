package org.remus.giteabot.mcp;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.util.JsonMappers;
import org.remus.giteabot.util.TextSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Fetches and caches OAuth 2.0 client-credentials access tokens for MCP servers.
 * <p>
 * A token is kept in memory until shortly before it expires. Concurrent callers for the same
 * client share one token request, and share its failure too. Nothing here logs or reports a secret
 * or a token.
 */
@Slf4j
@Component
public class McpOAuthTokenProvider {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    /** A token is refreshed at most this long before it expires, so it does not lapse while a call is in flight. */
    private static final Duration EXPIRY_MARGIN = Duration.ofSeconds(60);
    /** Used when the token response omits {@code expires_in}. */
    private static final long DEFAULT_LIFETIME_SECONDS = 300;
    private static final int MAX_ERROR_CHARS = 200;
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}");

    private static final ObjectMapper OBJECT_MAPPER = JsonMappers.lenient();

    private final Clock clock;
    /** Only tests, which talk to a local stub server, turn this on; the application always requires HTTPS. */
    private final boolean allowPlainHttp;
    private final HttpClient httpClient;
    private final Map<String, CachedToken> tokens = new ConcurrentHashMap<>();
    /** The token request currently on its way, per cache key; waiting callers share its outcome. */
    private final Map<String, CompletableFuture<CachedToken>> inFlight = new ConcurrentHashMap<>();

    @Autowired
    public McpOAuthTokenProvider() {
        this(Clock.systemUTC(), false);
    }

    McpOAuthTokenProvider(Clock clock, boolean allowPlainHttp) {
        this.clock = clock;
        this.allowPlainHttp = allowPlainHttp;
        this.httpClient = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    }

    /**
     * The cached access token for this client, or a freshly requested one if there is none or it is about to expire.
     *
     * @throws McpOAuthException if the token request fails
     */
    public String accessToken(McpOAuthConfig config) {
        String key = cacheKey(config);
        // lock-free fast path while the cached token is valid
        CachedToken cached = tokens.get(key);
        if (cached != null && isUsable(cached)) {
            return cached.value();
        }
        CompletableFuture<CachedToken> mine = new CompletableFuture<>();
        CompletableFuture<CachedToken> inFlightRequest = inFlight.putIfAbsent(key, mine);
        if (inFlightRequest != null) {
            return awaitSharedRequest(inFlightRequest, config);
        }
        // This caller sends the request; the others wait for its outcome, a failure as well as a token, so an
        // unreachable identity provider costs one timeout, not one per waiting caller
        try {
            CachedToken token = tokens.get(key);
            if (token == null || !isUsable(token)) {
                token = requestToken(config);
                tokens.put(key, token);
            }
            mine.complete(token);
            return token.value();
        } catch (RuntimeException | Error e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    private String awaitSharedRequest(CompletableFuture<CachedToken> request, McpOAuthConfig config) {
        try {
            return request.get().value();
        } catch (InterruptedException e) {
            throw interrupted(config, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof McpOAuthException failure) {
                throw failure;
            }
            throw failed(config, e.getCause());
        }
    }

    private McpOAuthException interrupted(McpOAuthConfig config, InterruptedException e) {
        Thread.currentThread().interrupt();
        return new McpOAuthException("OAuth token request to " + config.tokenUrl() + " was interrupted", e);
    }

    /** The message of an IOException names the host, never a header or the body; the class name is enough. */
    private McpOAuthException failed(McpOAuthConfig config, Throwable cause) {
        return new McpOAuthException("OAuth token request to " + config.tokenUrl() + " failed: "
                + cause.getClass().getSimpleName(), cause);
    }

    /**
     * Drops the cached token, so the next {@link #accessToken} requests a new one, but only if it is still the
     * rejected one. A token another thread has already fetched to replace it stays, so a burst of rejections
     * costs one new token, not one per call.
     */
    public void invalidate(McpOAuthConfig config, String rejectedToken) {
        tokens.computeIfPresent(cacheKey(config), (key, cached) -> cached.value().equals(rejectedToken) ? null : cached);
    }

    private boolean isUsable(CachedToken token) {
        return clock.instant().isBefore(token.refreshAt());
    }

    private String cacheKey(McpOAuthConfig config) {
        return String.join("\n", config.tokenUrl(), config.clientId().expose(),
                String.valueOf(config.scope()), String.valueOf(config.audience()));
    }

    private CachedToken requestToken(McpOAuthConfig config) {
        try {
            HttpResponse<String> response = httpClient.send(tokenRequest(config), HttpResponse.BodyHandlers.ofString());
           return parseToken(config, response);
        } catch (InterruptedException e) {
            throw interrupted(config, e);
        } catch (IOException e) {
            throw failed(config, e);
        }
    }

    private HttpRequest tokenRequest(McpOAuthConfig config) {
        HttpRequest.Builder request = HttpRequest.newBuilder(secureTokenUri(config.tokenUrl()));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "client_credentials");
        if (config.scope() != null) {
            form.put("scope", config.scope());
        }
        if (config.audience() != null) {
            form.put("audience", config.audience());
        }
        if (config.authMethod() == McpOAuthConfig.AuthMethod.POST) {
            form.put("client_id", config.clientId().expose());
            form.put("client_secret", config.clientSecret().expose());
        } else {
            // RFC 6749 section 2.3.1: the id and secret are form-urlencoded before they are base64-encoded
            String credentials = encodeCredential(config.clientId().expose()) + ":"
                    + encodeCredential(config.clientSecret().expose());
            request.header("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        String body = form.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return request.timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    /** The client secret travels to this URL, so it must use HTTPS. */
    private URI secureTokenUri(String tokenUrl) {
        URI uri;
        try {
            uri = URI.create(tokenUrl);
        } catch (IllegalArgumentException e) {
            throw new McpOAuthException("OAuth token URL '" + tokenUrl + "' is not a valid URI");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        boolean plainHttpAllowed = allowPlainHttp && scheme.equals("http");
        if (!scheme.equals("https") && !plainHttpAllowed) {
            throw new McpOAuthException("OAuth token URL '" + tokenUrl
                    + "' must use HTTPS: the client secret is sent to it");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new McpOAuthException("OAuth token URL '" + tokenUrl + "' has no host");
        }
        return uri;
    }

    private CachedToken parseToken(McpOAuthConfig config, HttpResponse<String> response) {
        JsonNode json = parseJson(response.body());
        if (response.statusCode() / 100 != 2) {
            throw new McpOAuthException("OAuth token request to " + config.tokenUrl() + " returned HTTP "
                    + response.statusCode() + describeError(json));
        }
        String accessToken = json.path("access_token").asString("").strip();
        if (accessToken.isEmpty()) {
            throw new McpOAuthException("OAuth token response from " + config.tokenUrl()
                    + " contains no access_token");
        }
        long expiresIn = json.path("expires_in").asLong(0);
        long lifetime = expiresIn > 0 ? expiresIn : DEFAULT_LIFETIME_SECONDS;
        log.debug("Obtained an OAuth access token from {}, valid for {} s", config.tokenUrl(), lifetime);
        // A token that lives less than ten minutes gets a proportionally smaller margin; with a flat one,
        // a 60 s token would never be reusable and every HTTP request would ask the provider for a new one
        long margin = Math.min(EXPIRY_MARGIN.toSeconds(), lifetime / 10);
        return new CachedToken(accessToken, clock.instant().plusSeconds(lifetime - margin));
    }

    /** The response body as JSON; a missing node, on which {@code path} finds nothing, if it is blank or not JSON. */
    private JsonNode parseJson(String body) {
        try {
            return OBJECT_MAPPER.readTree(body);
        } catch (JacksonException e) {
            return MissingNode.getInstance();
        }
    }

    /** Only the standard RFC 6749 error fields are reported, never the raw body. */
    private String describeError(JsonNode json) {
        String fields = Stream.of("error", "error_description")
                .filter(field -> json.path(field).isString())
                .map(field -> field + "='" + truncate(json.get(field).asString()) + "'")
                .collect(Collectors.joining(", "));
        return fields.isEmpty() ? "" : ": " + fields;
    }

    /** Remote text ends up in the log and the tool result, so control characters (line breaks) are replaced. */
    private String truncate(String value) {
        return TextSupport.truncate(CONTROL_CHARACTERS.matcher(value).replaceAll("?"), MAX_ERROR_CHARS, "...");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** RFC 6749 appendix B: in the Basic credentials a space is %20; '+' is only right inside a form body. */
    private static String encodeCredential(String value) {
        return encode(value).replace("+", "%20");
    }

    /** @param refreshAt from this instant on the token is replaced, shortly before it actually expires */
    private record CachedToken(String value, Instant refreshAt) {
    }
}
