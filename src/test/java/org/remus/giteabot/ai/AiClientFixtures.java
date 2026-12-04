package org.remus.giteabot.ai;

import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ToolCall;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Shared inputs for the provider {@link AiClient} tests: replayed conversation histories and the
 * provider error responses the clients classify.
 */
public final class AiClientFixtures {

    private AiClientFixtures() {
    }

    /** A replayed native round: an assistant turn whose only content is the tool call. */
    public static List<AiMessage> toolOnlyHistory() {
        return List.of(
                AiMessage.builder()
                        .role("assistant")
                        .toolCalls(List.of(new ToolCall("call-1", "cat",
                                new ObjectMapper().createObjectNode())))
                        .build(),
                AiMessage.builder()
                        .role("tool")
                        .toolCallId("call-1")
                        .toolResult("result 1")
                        .build());
    }

    /** A provider's 400 response carrying the given body, or none when {@code body} is null. */
    public static HttpClientErrorException badRequest(String body) {
        return HttpClientErrorException.BadRequest.create(
                HttpStatusCode.valueOf(400),
                "Bad Request",
                HttpHeaders.EMPTY,
                body == null ? null : body.getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
    }
}
