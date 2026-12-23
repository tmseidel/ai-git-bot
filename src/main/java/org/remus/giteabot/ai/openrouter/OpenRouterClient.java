package org.remus.giteabot.ai.openrouter;

import org.remus.giteabot.ai.AbstractAiClient;
import org.remus.giteabot.ai.ProviderErrorResponse;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** OpenRouter adapter using the shared chat, audit and agent-history infrastructure. */
public final class OpenRouterClient extends AbstractAiClient {
    // App attribution (https://openrouter.ai/docs/app-attribution): the referer is the app's primary identifier in
    // OpenRouter's request logs, rankings and the /apps directory, so only inference requests carry these fixed values.
    static final String APP_ATTRIBUTION_REFERER = "https://gitbot.eu/";
    static final String APP_ATTRIBUTION_CATEGORIES = "programming-app";
    /** Sanitized category of a 402 that only more credit fixes (see {@link #isCreditExhaustedError}). */
    static final String INSUFFICIENT_CREDITS = "insufficient credits";
    private final RestClient restClient;
    private final boolean nativeToolsEnabled;
    private final OpenRouterRequest.ProviderPreferences providerPreferences;
    /** Reported as {@code X-OpenRouter-Title}: the application name resolved from the pom {@code <name>}. */
    private final String applicationName;

    /** Creates an adapter for an authenticated, official-host OpenRouter transport. */
    public OpenRouterClient(RestClient restClient, String model, int maxTokens, boolean nativeToolsEnabled,
                            String applicationName) {
        this(restClient, model, maxTokens, nativeToolsEnabled,
                new OpenRouterRequest.ProviderPreferences(true, false, "deny", false), applicationName);
    }

    OpenRouterClient(RestClient restClient, String model, int maxTokens, boolean nativeToolsEnabled,
                     OpenRouterRequest.ProviderPreferences providerPreferences, String applicationName) {
        super(model, maxTokens);
        this.restClient = restClient;
        this.nativeToolsEnabled = nativeToolsEnabled;
        this.providerPreferences = providerPreferences;
        this.applicationName = applicationName;
    }

    @Override public boolean supportsNativeTools() { return nativeToolsEnabled; }

    /**
     * True for the sanitized 402 whose category says the balance, the key limit or a budget is used
     * up. The original body is gone by then, so {@link #sanitizeError} classifies while it still has
     * the error metadata.
     */
    @Override
    public boolean isCreditExhaustedError(Throwable error) {
        RestClientResponseException http = ProviderErrorResponse.httpError(error);
        return http != null && http.getStatusCode().value() == 402
                && INSUFFICIENT_CREDITS.equals(http.getResponseBodyAsString());
    }

    @Override
    public ChatTurn chat(List<AiMessage> history, String userMessage, List<ToolDescriptor> tools,
                         String systemPrompt, Integer maxTokensOverride) {
        boolean nativeTools = nativeToolsEnabled && tools != null && !tools.isEmpty();
        List<AiMessage> messages = new ArrayList<>(history);
        if (!nativeTools || userMessage != null && !userMessage.isBlank()) {
            messages.add(AiMessage.builder().role("user").content(userMessage == null ? "" : userMessage).build());
        }
        return execute(OpenRouterRequest.create(
                getModel(), resolveMaxTokens(maxTokensOverride),
                resolvePrompt(systemPrompt), messages, nativeTools ? tools : List.of(), providerPreferences));
    }

    private ChatTurn execute(OpenRouterRequest request) {
        OpenRouterResponse response;
        try {
            response = restClient.post().uri("/v1/chat/completions")
                    .header("HTTP-Referer", APP_ATTRIBUTION_REFERER)
                    .header("X-OpenRouter-Title", applicationName)
                    .header("X-OpenRouter-Categories", APP_ATTRIBUTION_CATEGORIES)
                    .body(request)
                    .retrieve().body(OpenRouterResponse.class);
        } catch (RestClientException e) {
            throw sanitizeError(e, OpenRouterErrorDetails.of(e));
        }
        if (response == null) {
            throw new RestClientException("OpenRouter returned an empty response");
        }
        if (response.error() != null) throw completionError(response.error());
        if (response.choices() != null) {
            for (var choice : response.choices()) {
                if (choice != null && (choice.error() != null || "error".equals(choice.finishReason()))) {
                    throw completionError(choice.error());
                }
            }
        }
        ChatTurn turn = response.toTurn();
        if (response.usage() != null) {
            OpenRouterResponse.PromptTokensDetails details = response.usage().promptTokensDetails();
            reportUsage(turn.inputTokens(), turn.outputTokens(),
                    details != null ? details.cacheWriteTokens() : null,
                    details != null ? details.cachedTokens() : null, request, response);
        }
        return turn;
    }

    private RestClientException completionError(OpenRouterResponse.Error error) {
        OpenRouterErrorDetails details = OpenRouterErrorDetails.from(error);
        if (error != null && error.httpStatus() >= 400 && error.httpStatus() < 600) {
            return sanitizeError(httpError(HttpStatusCode.valueOf(error.httpStatus()), error.message(),
                    OpenRouterErrorDetails.NONE, HttpHeaders.EMPTY), details);
        }
        String described = details.describe();
        return new RestClientException("OpenRouter returned a completion error"
                + (described.isEmpty() ? "" : " (" + described + ")"));
    }

    private RestClientException sanitizeError(RestClientException error, OpenRouterErrorDetails details) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(error);
        if (error instanceof ResourceAccessException || cause instanceof SocketTimeoutException || cause instanceof SocketException) {
            return new ResourceAccessException("OpenRouter transport failure");
        }
        if (error instanceof RestClientResponseException http) {
            // Only fixed categories reach retries, logs and audit storage; original bodies/causes stay private.
            String category = "request failed";
            boolean hasRetryAfter = http.getResponseHeaders() != null
                    && http.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER) != null;
            if (details.isCreditExhausted(http.getStatusCode(), hasRetryAfter)) {
                category = INSUFFICIENT_CREDITS;
            } else if (error instanceof HttpClientErrorException clientError
                    && (details.isContextLengthExceeded() || isPromptTooLongError(clientError))) {
                category = "maximum context length";
            } else if (details.isProviderCapacityError(http.getStatusCode()) || isProviderUnavailableError(error)) {
                category = "provider overloaded";
            }
            return httpError(http.getStatusCode(), category, details, retryAfterOnly(http.getResponseHeaders()));
        }
        return new RestClientException("OpenRouter request failed");
    }

    /**
     * Builds the error that retries, logs and audit storage see. The body holds only {@code description} (a fixed
     * category once sanitized), so body-based classification stays unchanged; the message adds the filtered
     * {@link OpenRouterErrorDetails} so operators can tell which provider failed and why.
     */
    private RestClientResponseException httpError(HttpStatusCode status, String description,
                                                  OpenRouterErrorDetails details, HttpHeaders headers) {
        byte[] body = description == null ? new byte[0] : description.getBytes(StandardCharsets.UTF_8);
        String described = details.describe();
        String message = "OpenRouter request failed (HTTP " + status.value()
                + (described.isEmpty() ? "" : ", " + described) + ")";
        return status.is4xxClientError()
                ? HttpClientErrorException.create(message, status, "", headers, body, StandardCharsets.UTF_8)
                : HttpServerErrorException.create(message, status, "", headers, body, StandardCharsets.UTF_8);
    }

    /**
     * The one response header a sanitized error keeps: {@code Retry-After} tells
     * {@link org.remus.giteabot.ai.RetryAiClient} when to try again and carries no account data.
     */
    private static HttpHeaders retryAfterOnly(HttpHeaders headers) {
        String retryAfter = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (retryAfter == null) {
            return HttpHeaders.EMPTY;
        }
        HttpHeaders kept = new HttpHeaders();
        kept.set(HttpHeaders.RETRY_AFTER, retryAfter);
        return kept;
    }
}
