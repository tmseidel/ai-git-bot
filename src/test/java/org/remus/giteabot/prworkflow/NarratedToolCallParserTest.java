package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class NarratedToolCallParserTest {

    @Test
    void parse_recoversXmlAndToolCallTaggedForms() {
        String text = """
                <function_calls><invoke name="doc-delete">
                <parameter name="path">OLD.md</parameter></invoke></function_calls>
                <tool_call>{"name":"doc-write","arguments":{"path":"B.md","content":"b"}}</tool_call>
                """;

        List<NarratedToolCallParser.Call> calls = NarratedToolCallParser.parse(text);

        assertThat(calls).extracting(NarratedToolCallParser.Call::name).containsExactly("doc-delete", "doc-write");
        assertThat(calls.getFirst().args()).isEqualTo(Map.of("path", "OLD.md"));
        assertThat(NarratedToolCallParser.parse(null)).isEmpty();
        assertThat(NarratedToolCallParser.parse("no calls here")).isEmpty();
    }

    @Test
    void parse_fallsBackToJsonFencesOnlyWithoutTaggedCalls() {
        String fence = """
                ```json
                {"name":"doc-write","parameters":{"path":"README.md","content":"a"}}
                ```
                """;

        assertThat(NarratedToolCallParser.parse(fence)).singleElement()
                .isEqualTo(new NarratedToolCallParser.Call("doc-write", Map.of("path", "README.md", "content", "a")));
        String tagged = "<tool_call>{\"name\":\"doc-delete\",\"arguments\":{}}</tool_call>";
        assertThat(NarratedToolCallParser.parse(fence + tagged))
                .extracting(NarratedToolCallParser.Call::name).containsExactly("doc-delete");
    }

    @Test
    void looksLikeNarratedCall_recognisesTheNarratedFormsOfTheGivenTools() {
        Set<String> tools = Set.of("pr-test-write");

        assertThat(NarratedToolCallParser.looksLikeNarratedCall(
                "```json\n{\"name\":\"pr-test-write\",\"parameters\":{...}}\n```", tools)).isTrue();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall(
                "<function_calls><invoke name=\"pr-test-write\">"
                        + "<parameter name=\"path\">x</parameter></invoke></function_calls>", tools)).isTrue();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall(
                "<tool_call>{\"name\":\"pr-test-write\"}</tool_call>", tools)).isTrue();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall(
                "<invoke name=\"other\"><parameter name=\"p\">x</parameter></invoke>", tools)).isFalse();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall(
                "Sorry, I cannot help with this request.", tools)).isFalse();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall(null, tools)).isFalse();
        assertThat(NarratedToolCallParser.looksLikeNarratedCall("", tools)).isFalse();
    }
}
