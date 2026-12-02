package org.remus.giteabot.ai;

import org.junit.jupiter.params.provider.Arguments;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.config.AiUsageProperties;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Fixture for the usage-evidence tests of the OpenAI-compatible chat-completions clients: a client
 * answering one {@code /v1/chat/completions} call with a canned body, recording what it reports to
 * its {@link AiAuditRecorder}. The static helpers build the canned bodies and check the parsed turn.
 */
public final class UsageEvidenceFixture<C extends AbstractAiClient> {

    /** The API key; neither audit payloads nor errors may contain it. */
    public static final String SECRET = "test-secret-sentinel";

    public final MockRestServiceServer server;
    public final CapturingRecorder recorder = new CapturingRecorder();
    public final C client;

    /**
     * @param baseUrl              the provider base URL; the call goes to {@code /v1/chat/completions} below it
     * @param response             the body the provider answers with
     * @param providerExpectations the provider-specific request expectations
     * @param clientFactory        creates the client under test on the bound {@link RestClient}
     */
    public UsageEvidenceFixture(String baseUrl, String response, UnaryOperator<ResponseActions> providerExpectations,
                                Function<RestClient, C> clientFactory) {
        var http = RestClient.builder().baseUrl(baseUrl).defaultHeader("Authorization", "Bearer " + SECRET);
        server = MockRestServiceServer.bindTo(http).build();
        providerExpectations.apply(server.expect(requestTo(baseUrl + "/v1/chat/completions"))
                        .andExpect(header("Authorization", "Bearer " + SECRET)))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        client = clientFactory.apply(http.build());
        client.setAuditRecorder(recorder);
    }

    /** Opts the client in to recording the raw request and response payloads. */
    public void enableRawPayloads() {
        var properties = new AiUsageProperties();
        properties.setRawPayloadsEnabled(true);
        client.setUsageProperties(properties);
    }

    /**
     * Asserts that an answer whose {@code usage} is malformed still reaches the caller of the given
     * operation ({@code chat} or the {@code typed} tool turn), and that no usage is recorded for it.
     */
    public void assertMalformedUsageKeepsTheAnswer(String operation) {
        if (operation.equals("chat")) {
            assertThat(client.chat(List.of(), "Question", List.of(), "sys", null).assistantText()).isEqualTo("Answer");
        } else {
            assertTurn(client.chat(List.of(), "Question", List.of(), "sys", null), null, null);
        }
        assertThat(recorder.usage()).isEmpty();
        assertThat(recorder.rawRequest()).isNull();
        assertThat(recorder.rawResponse()).isNull();
        server.verify();
    }

    /**
     * Every {@code usage} / {@code prompt_tokens_details} value a provider may send, with whether it
     * is the one well-formed object.
     */
    public static Stream<Arguments> containers() {
        return Stream.of("usage", "prompt_tokens_details").flatMap(field ->
                Stream.of(null, "null", "{}", "0", "12", "0.5", "true", "false", "\"\"",
                                "\"secret-sentinel\"", "[]", "[{\"prompt_tokens\":12,\"cached_tokens\":7}]")
                        .map(json -> Arguments.of(field, json, "{}".equals(json))));
    }

    /** A JSON member to append to an object, or nothing when {@code json} is null (member absent). */
    public static String member(String field, String json) {
        return json == null ? "" : ",\"" + field + "\":" + json;
    }

    /** A completed text answer "Answer" with the given {@code usage}, or none when it is null. */
    public static String answer(String usage) {
        return """
                {%s"choices":[{"finish_reason":"stop","message":{"content":"Answer"}}]}
                """.formatted(usage == null ? "" : "\"usage\":" + usage + ",");
    }

    /** Asserts the turn answered "Answer" and reported exactly the given counters, null meaning unreported. */
    public static void assertTurn(ChatTurn turn, Long input, Long output) {
        assertThat(turn.assistantText()).isEqualTo("Answer");
        assertThat(turn.inputTokens()).isEqualTo(orZero(input));
        assertThat(turn.outputTokens()).isEqualTo(orZero(output));
        assertThat(turn.inputTokensReported()).isEqualTo(input != null);
        assertThat(turn.outputTokensReported()).isEqualTo(output != null);
        assertThat(turn.hasReportedUsage()).isEqualTo(input != null && output != null);
    }

    private static long orZero(Long value) {
        return value == null ? 0 : value;
    }

    public record RecordedUsage(long input, long output, long cacheWrite, long cacheRead) {
    }

    /** Records every usage report and the raw payloads of the last one. */
    public static final class CapturingRecorder implements AiAuditRecorder {
        private final List<RecordedUsage> usage = new ArrayList<>();
        private String rawRequest;
        private String rawResponse;

        @Override
        public void recordUsage(long input, long output, long cacheWrite, long cacheRead,
                                String rawRequest, String rawResponse) {
            usage.add(new RecordedUsage(input, output, cacheWrite, cacheRead));
            this.rawRequest = rawRequest;
            this.rawResponse = rawResponse;
        }

        public List<RecordedUsage> usage() {
            return usage;
        }

        public String rawRequest() {
            return rawRequest;
        }

        public String rawResponse() {
            return rawResponse;
        }
    }
}
