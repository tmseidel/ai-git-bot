package org.remus.giteabot.ai;

import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.util.Throwables;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

import java.util.Locale;

/**
 * Reads the parts of a failed provider call that classify it: the HTTP status and single fields
 * of the JSON error object ({@code {"error": {"type": …, "code": …, "message": …}}}).
 *
 * <p>Classifiers read named fields instead of searching the whole body, because a body can echo
 * request text — a prompt that quotes an error message must not look like that error.</p>
 */
public final class ProviderErrorResponse {

    private ProviderErrorResponse() {
    }

    /**
     * The HTTP error response behind {@code error}, also when a client wrapped it (Google wraps 4xx
     * responses in an {@link IllegalStateException}); {@code null} when the call got no response.
     */
    public static RestClientResponseException httpError(Throwable error) {
        return error == null ? null : Throwables.findCause(error, RestClientResponseException.class);
    }

    /** The body's {@code error} object; a missing node when the body is no JSON or has none. */
    public static JsonNode errorObject(RestClientResponseException http) {
        String body = http.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return MissingNode.getInstance();
        }
        try {
            JsonNode error = AgentJackson.mapper().readTree(body).path("error");
            return error.isObject() ? error : MissingNode.getInstance();
        } catch (RuntimeException e) {
            return MissingNode.getInstance();
        }
    }

    /** The lower-cased string value at {@code path} below {@code node}; "" when absent or not a string. */
    public static String text(JsonNode node, String... path) {
        JsonNode current = node;
        for (String field : path) {
            current = current.path(field);
        }
        return current.isString() ? current.asString().strip().toLowerCase(Locale.ROOT) : "";
    }
}
