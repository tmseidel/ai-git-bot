package org.remus.giteabot.ai.openrouter;

import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.util.TextSupport;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The parts of an OpenRouter error ({@code error.metadata}) that explain a failure without echoing
 * prompt text or provider payloads: the error category, the failing provider and its code, and for
 * budget refusals the limit that was hit with OpenRouter's hint on how to lift it.
 *
 * <p>{@code error.message}, {@code metadata.raw}, {@code flagged_input} and {@code patterns} are
 * never read: they can carry the provider's verbatim reply or parts of the prompt. Every kept value
 * is checked against a strict character set, so an unexpected value is dropped rather than logged.</p>
 */
record OpenRouterErrorDetails(String errorType, String providerName, String providerCode,
                              String limitSource, String remedyHint) {

    static final OpenRouterErrorDetails NONE = new OpenRouterErrorDetails(null, null, null, null, null);

    /** Machine identifiers such as {@code provider_unavailable} or {@code openrouter_key_limit}. */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    /** Provider display names such as {@code Google AI Studio} or {@code Fireworks (FP8)}. */
    private static final Pattern PROVIDER_NAME = Pattern.compile("[A-Za-z0-9 _.()/-]{1,64}");
    /** Control characters and whitespace runs, folded into one space in a remedy hint. */
    private static final Pattern CONTROL_OR_WHITESPACE = Pattern.compile("[\\p{Cntrl}\\s]+");
    private static final int MAX_REMEDY_HINT_LENGTH = 200;

    static OpenRouterErrorDetails from(OpenRouterResponse.Error error) {
        JsonNode metadata = error == null ? null : error.metadata();
        if (metadata == null || !metadata.isObject()) {
            return NONE;
        }
        return new OpenRouterErrorDetails(
                matching(metadata.get("error_type"), IDENTIFIER),
                matching(metadata.get("provider_name"), PROVIDER_NAME),
                matching(metadata.get("provider_code"), IDENTIFIER),
                matching(metadata.get("limit_source"), IDENTIFIER),
                hint(metadata.get("remedy_hint")));
    }

    /** Reads the details from a failed call's HTTP error body; any other failure yields {@link #NONE}. */
    static OpenRouterErrorDetails of(Throwable failure) {
        return failure instanceof RestClientResponseException http ? fromBody(http.getResponseBodyAsString()) : NONE;
    }

    private static OpenRouterErrorDetails fromBody(String body) {
        if (body == null || body.isBlank()) {
            return NONE;
        }
        try {
            OpenRouterResponse response = AgentJackson.mapper().readValue(body, OpenRouterResponse.class);
            return response == null ? NONE : from(response.error());
        } catch (RuntimeException e) {
            return NONE;
        }
    }

    /**
     * OpenRouter's own verdict that the provider is out of capacity or down. Only trusted together with a 5xx
     * status, like every other overload marker: a 4xx describes the request or the account, which a retry
     * cannot fix.
     */
    boolean isProviderCapacityError(HttpStatusCode status) {
        return status.is5xxServerError()
                && ("provider_unavailable".equals(errorType) || "provider_overloaded".equals(errorType));
    }

    /**
     * HTTP 402: the account balance ({@code limit_source} {@code openrouter_credits}), the key's credit
     * limit ({@code openrouter_key_limit}) or a workspace or guardrail budget cannot cover the request
     * (https://openrouter.ai/docs/api-reference/errors). These hold until someone tops up or the
     * budget resets. The one exception is the in-flight spending budget
     * ({@code openrouter_in_flight_budget}), which frees up once running requests finish and comes
     * with {@code Retry-After}: that one is a wait, not an empty balance.
     */
    boolean isCreditExhausted(HttpStatusCode status, boolean hasRetryAfter) {
        return status.value() == 402 && !hasRetryAfter && !"openrouter_in_flight_budget".equals(limitSource);
    }

    /** OpenRouter's own verdict that the prompt does not fit the model's context window. */
    boolean isContextLengthExceeded() {
        return "context_length_exceeded".equals(errorType);
    }

    /** Renders the kept values as {@code key=value, key=value}; "" when nothing was kept. */
    String describe() {
        List<String> parts = new ArrayList<>();
        add(parts, "error_type", errorType);
        add(parts, "provider", providerName);
        add(parts, "provider_code", providerCode);
        add(parts, "limit_source", limitSource);
        add(parts, "remedy_hint", remedyHint);
        return String.join(", ", parts);
    }

    private static void add(List<String> parts, String key, String value) {
        if (value != null) {
            parts.add(key + "=" + value);
        }
    }

    private static String matching(JsonNode node, Pattern pattern) {
        if (node == null || !(node.isString() || node.isNumber())) {
            return null;
        }
        String value = node.asString().strip();
        return pattern.matcher(value).matches() ? value : null;
    }

    private static String hint(JsonNode node) {
        if (node == null || !node.isString()) {
            return null;
        }
        String value = CONTROL_OR_WHITESPACE.matcher(node.asString()).replaceAll(" ").strip();
        return value.isEmpty() ? null : TextSupport.fitWithin(value, MAX_REMEDY_HINT_LENGTH, TextSupport.ELLIPSIS);
    }
}
