package org.remus.giteabot.ai.openai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.ai.UsageEvidenceFixture;
import org.remus.giteabot.ai.UsageEvidenceFixture.RecordedUsage;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.remus.giteabot.ai.UsageEvidenceFixture.answer;
import static org.remus.giteabot.ai.UsageEvidenceFixture.assertTurn;
import static org.remus.giteabot.ai.UsageEvidenceFixture.member;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;

class OpenAiUsageEvidenceTest {
    @ParameterizedTest
    @MethodSource("counters")
    void strictOptionalCounterPreservesTheParsedAnswerAndEveryCompanionCounter(
            String field, String json, Long expected) {
        String usage = switch (field) {
            case "prompt_tokens" -> "{\"completion_tokens\":3,\"total_tokens\":15," +
                    "\"prompt_tokens_details\":{\"cached_tokens\":7,\"cache_write_tokens\":5}" + member(field, json) + "}";
            case "completion_tokens" -> "{\"prompt_tokens\":12,\"total_tokens\":15," +
                    "\"prompt_tokens_details\":{\"cached_tokens\":7,\"cache_write_tokens\":5}" + member(field, json) + "}";
            case "total_tokens" -> "{\"prompt_tokens\":12,\"completion_tokens\":3," +
                    "\"prompt_tokens_details\":{\"cached_tokens\":7,\"cache_write_tokens\":5}" + member(field, json) + "}";
            case "cached_tokens" -> "{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15," +
                    "\"prompt_tokens_details\":{\"cache_write_tokens\":5" + member(field, json) + "}}";
            case "cache_write_tokens" -> "{\"prompt_tokens\":12,\"completion_tokens\":3,\"total_tokens\":15," +
                    "\"prompt_tokens_details\":{\"cached_tokens\":7" + member(field, json) + "}}";
            default -> throw new AssertionError(field);
        };
        var response = AgentJackson.mapper().readValue(answer(usage), OpenAiResponse.class);

        assertThat(response.getChoices().getFirst().getMessage().getContent()).isEqualTo("Answer");
        var parsed = response.getUsage();
        Integer expectedInt = expected == null ? null : expected.intValue();
        assertThat(parsed.getPromptTokens()).isEqualTo(field.equals("prompt_tokens") ? expectedInt : Integer.valueOf(12));
        assertThat(parsed.getCompletionTokens()).isEqualTo(field.equals("completion_tokens") ? expectedInt : Integer.valueOf(3));
        assertThat(parsed.getTotalTokens()).isEqualTo(field.equals("total_tokens") ? expectedInt : Integer.valueOf(15));
        assertThat(parsed.getPromptTokensDetails().getCacheWriteTokens())
                .isEqualTo(field.equals("cache_write_tokens") ? expected : Long.valueOf(5));
        assertThat(parsed.getPromptTokensDetails().getCachedTokens())
                .isEqualTo(field.equals("cached_tokens") ? expected : Long.valueOf(7));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 5, 2147483648L})
    void malformedCountersPreserveNativeCallsCompanionCountsAndOptInAudit(long cacheWrite) {
        var fixture = fixture(toolAnswer("""
                {"prompt_tokens":{"secret-sentinel":[1]},"completion_tokens":3,"total_tokens":[],
                 "prompt_tokens_details":{"cached_tokens":[],"cache_write_tokens":%d}}
                """.formatted(cacheWrite)));
        fixture.enableRawPayloads();

        var turn = fixture.client.chatWithTools(List.of(), "Question",
                List.of(new ToolDescriptor("lookup", "Read fixture", null)), "sys", null, null);

        assertTurn(turn, null, 3L);
        assertThat(turn.stopReason()).isEqualTo(StopReason.TOOL_USE);
        assertThat(turn.toolCalls()).hasSize(1);
        assertThat(turn.toolCalls().getFirst().name()).isEqualTo("lookup");
        assertThat(turn.toolCalls().getFirst().args().get("fixture").intValue()).isEqualTo(1);
        assertThat(fixture.recorder.usage()).containsExactly(new RecordedUsage(0, 3, cacheWrite, 0));
        var usage = AgentJackson.mapper().readTree(fixture.recorder.rawResponse()).get("usage");
        assertThat(usage.get("prompt_tokens").isNull()).isTrue();
        assertThat(usage.get("total_tokens").isNull()).isTrue();
        assertThat(usage.get("prompt_tokens_details").get("cached_tokens").isNull()).isTrue();
        assertThat(usage.get("prompt_tokens_details").get("cache_write_tokens").longValue()).isEqualTo(cacheWrite);
        assertThat(fixture.recorder.rawRequest()).doesNotContain("test-secret-sentinel");
        assertThat(fixture.recorder.rawResponse()).doesNotContain("secret-sentinel");
        fixture.server.verify();
    }

    @Test
    void usageToleranceDoesNotTurnAnErrorFinishIntoAnEndTurn() {
        var fixture = fixture("""
                {"usage":[],"choices":[{"finish_reason":"error","message":{"content":"Answer"}}]}
                """);

        var turn = fixture.client.chatWithTools(List.of(), "Question", List.of(), "sys", null, null);

        assertThat(turn.stopReason()).isEqualTo(StopReason.OTHER);
        assertThat(turn.hasReportedUsage()).isFalse();
        assertThat(turn.hasToolCalls()).isFalse();
        fixture.server.verify();
    }

    @ParameterizedTest
    @MethodSource("org.remus.giteabot.ai.UsageEvidenceFixture#containers")
    void optionalContainersPreserveParsedTextAndCompanionUsage(String field, String json, boolean object) {
        String usage = field.equals("usage") ? json :
                "{\"prompt_tokens\":0,\"completion_tokens\":3" + member(field, json) + "}";
        var response = AgentJackson.mapper().readValue(answer(usage), OpenAiResponse.class);

        assertThat(response.getChoices().getFirst().getMessage().getContent()).isEqualTo("Answer");
        if (field.equals("usage")) {
            assertThat(response.getUsage() != null).isEqualTo(object);
        } else {
            assertThat(response.getUsage().getPromptTokens()).isZero();
            assertThat(response.getUsage().getCompletionTokens()).isEqualTo(3);
            assertThat(response.getUsage().getPromptTokensDetails() != null).isEqualTo(object);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"typed", "chat"})
    void malformedUsageCannotDiscardClientAnswers(String operation) {
        fixture(answer("[]")).assertMalformedUsageKeepsTheAnswer(operation);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Answer\"}}],\"usage\":[{\"secret-sentinel\":]}",
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Answer\"}}],\"usage\":{\"prompt_tokens_details\":[",
            "{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"lookup\",\"arguments\":{\"secret-sentinel\":1}}}]}}],\"usage\":[]}"
    })
    void invalidJsonAndMalformedToolStructureStillFail(String response) {
        var fixture = fixture(response);

        assertThatThrownBy(() -> fixture.client.chatWithTools(List.of(), "Question", List.of(), "sys", null, null))
                .isInstanceOf(RestClientException.class);
        assertThat(fixture.recorder.usage()).isEmpty();
        fixture.server.verify();
    }

    private static String toolAnswer(String usage) {
        return """
                {%s"choices":[{"finish_reason":"tool_calls","message":{"content":"Answer",
                  "tool_calls":[{"id":"call-1","function":{"name":"lookup","arguments":"{\\"fixture\\":1}"}}]}}]}
                """.formatted(usage == null ? "" : "\"usage\":" + usage + ",");
    }

    private static Stream<Arguments> counters() {
        return Stream.of("prompt_tokens", "completion_tokens", "total_tokens", "cached_tokens", "cache_write_tokens")
                .flatMap(field -> counts(field.equals("cached_tokens") || field.equals("cache_write_tokens"))
                        .map(count -> Arguments.of(field, count.json(), count.expected())));
    }

    private static Stream<Count> counts(boolean longRange) {
        return Stream.of(new Count(null, null), new Count("null", null), new Count("0", 0L),
                new Count("12", 12L), new Count("2147483647", 2147483647L),
                new Count("2147483648", longRange ? 2147483648L : null),
                new Count("9223372036854775807", longRange ? 9223372036854775807L : null),
                new Count("-1", null), new Count("0.5", null), new Count("1.0", null),
                new Count("true", null), new Count("false", null), new Count("\"12\"", null),
                new Count("\"secret-sentinel\"", null), new Count("{}", null),
                new Count("{\"nested\":[1]}", null), new Count("[]", null), new Count("[12]", null),
                new Count("9223372036854775808", null));
    }

    private record Count(String json, Long expected) {}

    private static UsageEvidenceFixture<OpenAiClient> fixture(String response) {
        return new UsageEvidenceFixture<>("https://provider.example", response, request -> request
                .andExpect(jsonPath("$.max_completion_tokens").value(32))
                .andExpect(jsonPath("$.max_tokens").doesNotExist())
                .andExpect(jsonPath("$.provider").doesNotExist())
                .andExpect(jsonPath("$.plugins").doesNotExist()),
                http -> new OpenAiClient(http, "model", 32, true, OpenAiFlavor.STANDARD, null));
    }
}
