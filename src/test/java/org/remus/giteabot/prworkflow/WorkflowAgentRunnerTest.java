package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.workflowrun.WorkflowRunCancelledException;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowAgentRunnerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final ToolDescriptor WRITE = new ToolDescriptor("doc-write", "Writes a document", json("""
            {"type":"object",
             "properties":{"path":{"type":"string"},"content":{"type":"string"},"retries":{"type":"integer"}},
             "required":["path","content"]}"""));

    private static final int MAX_HISTORY_CHARS = 120_000;

    private final AiClient ai = mock(AiClient.class);
    private final List<String> dispatched = new ArrayList<>();
    private final List<Map<String, Object>> dispatchedArgs = new ArrayList<>();

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    private WorkflowAgentRunner runner(int maxRounds) {
        return new WorkflowAgentRunner(ai, (name, args) -> {
            dispatched.add(name);
            dispatchedArgs.add(args);
            return "OK: " + name;
        }, null, List.of(WRITE), "system", maxRounds, 1000,
                MAX_HISTORY_CHARS, "test");
    }

    private static ChatTurn toolTurn(String id, String args) {
        return new ChatTurn("", List.of(new ToolCall(id, "doc-write", json(args))), StopReason.TOOL_USE, 0, 0);
    }

    @Test
    void nativeMode_dispatchesEachToolCallUntilATextOnlyTurn() {
        when(ai.supportsNativeTools()).thenReturn(true);
        when(ai.chat(anyList(), any(), anyList(), any(), any()))
                .thenReturn(toolTurn("c1", "{\"path\":\"README.md\",\"content\":\"x\",\"retries\":2}"))
                .thenReturn(ChatTurn.text("done"));

        WorkflowAgentRunner.Result result = runner(5).run("go");

        assertThat(dispatched).containsExactly("doc-write");
        assertThat(dispatchedArgs.getFirst())
                .containsEntry("path", "README.md").containsEntry("content", "x").containsEntry("retries", 2L);
        assertThat(result.lastAssistantText()).isEqualTo("done");
        assertThat(result.rounds()).isEqualTo(2);
        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.successCount(Set.of("doc-write"))).isEqualTo(1);
        assertThat(result.successCount(Set.of("doc-delete"))).isZero();
    }

    /** Stop agent (#764): the round in progress dispatches its tools, then no further AI round starts. */
    @Test
    void aCancellationRequestedDuringARoundStopsTheRunAtTheNextRoundBoundary() {
        AtomicBoolean cancelRequested = new AtomicBoolean();
        when(ai.supportsNativeTools()).thenReturn(true);
        when(ai.chat(anyList(), any(), anyList(), any(), any())).thenAnswer(invocation -> {
            cancelRequested.set(true);
            return toolTurn("c1", "{\"path\":\"README.md\",\"content\":\"x\"}");
        });

        try (var run = TestAuditRuns.openCancellable(cancelRequested::get)) {
            assertThatThrownBy(() -> runner(5).run("go")).isInstanceOf(WorkflowRunCancelledException.class);
            assertThat(run.isCancelled()).isTrue();
        }

        verify(ai, times(1)).chat(anyList(), any(), anyList(), any(), any());
        assertThat(dispatched).containsExactly("doc-write");
    }

    @Test
    void legacyMode_mapsPositionalArgsBySchemaAndFeedsTheResultsBackWithTheCallId() {
        String envelope = """
                {"summary":"write","runTools":[
                  {"id":"t1","tool":"doc-write","args":["README.md","hello","3"]}]}""";
        when(ai.chat(anyList(), any(), eq(List.of()), any(), any())).thenReturn(ChatTurn.text(envelope)).thenReturn(ChatTurn.text("DONE"));

        WorkflowAgentRunner.Result result = runner(5).run("go");

        assertThat(dispatchedArgs.getFirst())
                .containsEntry("path", "README.md").containsEntry("content", "hello").containsEntry("retries", 3L);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(ai, times(2)).chat(anyList(), message.capture(), eq(List.of()), any(), any());
        assertThat(message.getAllValues().get(1))
                .startsWith("## Tool Execution Results")
                .contains("### `t1` (doc-write)\nOK: doc-write");
        assertThat(result.lastAssistantText()).isEqualTo("DONE");
        assertThat(result.budgetExhausted()).isFalse();
    }

    @Test
    void onlyLegacyTurnsAreMarkedAsJsonReplies() {
        List<Boolean> jsonExpected = new ArrayList<>();
        when(ai.chat(anyList(), any(), anyList(), any(), any())).thenAnswer(invocation -> {
            jsonExpected.add(JsonReplyScope.isActive());
            return ChatTurn.text("DONE");
        });

        when(ai.supportsNativeTools()).thenReturn(false);
        runner(5).run("go");
        when(ai.supportsNativeTools()).thenReturn(true);
        runner(5).run("go");

        assertThat(jsonExpected).containsExactly(true, false);
    }

    @Test
    void promptTooLong_isRetriedOnceAfterCompactingTheHistory() {
        HttpClientErrorException tooLong = HttpClientErrorException.create(
                HttpStatus.BAD_REQUEST, "Bad Request", null, "prompt is too long".getBytes(), null);
        when(ai.isPromptTooLongError(any())).thenReturn(true);
        when(ai.chat(anyList(), anyString(), eq(List.of()), any(), any())).thenThrow(tooLong).thenReturn(ChatTurn.text("DONE"));

        WorkflowAgentRunner.Result result = runner(5).run("go");

        assertThat(result.lastAssistantText()).isEqualTo("DONE");
        assertThat(result.budgetExhausted()).isFalse();
        verify(ai, times(2)).chat(anyList(), eq("go"), eq(List.of()), any(), any());
    }

    /**
     * A failed AI call (after the provider retries) ends the run with the error, so the workflow
     * fails instead of taking the agent for one that had nothing to do (#633).
     */
    @Test
    void aiFailure_isPassedOn() {
        when(ai.chat(anyList(), any(), eq(List.of()), any(), any())).thenThrow(new IllegalStateException("down"));

        assertThatThrownBy(() -> runner(5).run("go")).hasMessage("down");
        assertThat(dispatched).isEmpty();
    }

    @Test
    void history_isCompactedBeforeACallOnceItExceedsTheLimit() {
        List<Integer> historyChars = new ArrayList<>();
        when(ai.supportsNativeTools()).thenReturn(true);
        when(ai.chat(anyList(), any(), anyList(), any(), any())).thenAnswer(inv -> {
            List<AiMessage> history = inv.getArgument(0);
            historyChars.add(history.stream().mapToInt(m -> length(m.getContent()) + length(m.getToolResult())).sum());
            return toolTurn("c" + historyChars.size(), "{\"path\":\"a\",\"content\":\"b\"}");
        });
        String longResult = "OK: " + "x".repeat(1_000);
        WorkflowAgentRunner runner = new WorkflowAgentRunner(ai, (name, args) -> longResult, null, List.of(WRITE),
                "system", 12, 1000, 2_000, "test");

        runner.run("go");

        // Without compaction the history grows by one tool result per round; with it, it stays at
        // the last few tool exchanges.
        assertThat(historyChars).hasSize(12);
        assertThat(historyChars.get(3)).isGreaterThan(2_000);
        assertThat(historyChars.getLast()).isLessThan(5 * longResult.length());
    }

    private static int length(String text) {
        return text == null ? 0 : text.length();
    }

    @Test
    void roundLimit_endsTheRunAsExhausted() {
        when(ai.supportsNativeTools()).thenReturn(true);
        when(ai.chat(anyList(), any(), anyList(), any(), any()))
                .thenReturn(toolTurn("c1", "{\"path\":\"a\",\"content\":\"b\"}"));

        WorkflowAgentRunner.Result result = runner(3).run("go");

        assertThat(result.budgetExhausted()).isTrue();
        assertThat(result.rounds()).isEqualTo(3);
        assertThat(result.toolInvocations()).hasSize(3);
    }

    @Test
    void narratedCalls_areExecutedOnlyForTheGivenToolsAndCountedWhenNothingSucceeded() {
        WorkflowAgentRunner runner = runner(1);
        String narrated = """
                <function_calls>
                <invoke name="DOC-WRITE"><parameter name="path">README.md</parameter></invoke>
                <invoke name="attach-artifact"><parameter name="path">x.png</parameter></invoke>
                </function_calls>""";
        WorkflowAgentRunner.Result result = new WorkflowAgentRunner.Result(narrated, List.of(), 1, false);

        assertThat(runner.successesWithNarratedRecovery(result, Set.of("doc-write"))).isEqualTo(1);

        assertThat(dispatched).containsExactly("doc-write");
        assertThat(dispatchedArgs.getFirst()).containsEntry("path", "README.md");
    }

    @Test
    void narratedCalls_areNotReplayedWhenTheRunAlreadySucceeded() {
        WorkflowAgentRunner runner = runner(1);
        WorkflowAgentRunner.Result result = new WorkflowAgentRunner.Result(
                "<invoke name=\"doc-write\"><parameter name=\"path\">a</parameter></invoke>",
                List.of(new WorkflowAgentRunner.ToolInvocation("doc-write", Map.of(), "OK: written")), 1, false);

        assertThat(runner.successesWithNarratedRecovery(result, Set.of("doc-write"))).isEqualTo(1);
        assertThat(dispatched).isEmpty();
    }

    @Test
    void executeNarratedToolCalls_returnsFailedCallsToo() {
        WorkflowAgentRunner runner = new WorkflowAgentRunner(ai, (name, args) -> "ERROR: boom", null, List.of(WRITE),
                "system", 1, 1000, MAX_HISTORY_CHARS, "test");

        List<WorkflowAgentRunner.ToolInvocation> executed = runner.executeNarratedToolCalls(
                "<invoke name=\"doc-write\"><parameter name=\"path\">a</parameter></invoke>", Set.of("doc-write"));

        assertThat(executed).singleElement().satisfies(i -> assertThat(i.succeeded()).isFalse());
        assertThat(runner.executeNarratedToolCalls("plain text", Set.of("doc-write"))).isEmpty();
    }

    @Test
    void positionalToNamedArgs_dropsSurplusArgsAndLeavesMissingOnesOut() {
        WorkflowAgentRunner runner = runner(1);

        assertThat(runner.positionalToNamedArgs("doc-write", List.of("a", "b", "1", "surplus")))
                .containsExactly(Map.entry("path", "a"), Map.entry("content", "b"), Map.entry("retries", 1L));
        assertThat(runner.positionalToNamedArgs("doc-write", List.of("a"))).containsExactly(Map.entry("path", "a"));
        assertThat(runner.positionalToNamedArgs("unknown", List.of("a"))).isEmpty();
        assertThat(runner.positionalToNamedArgs("doc-write", null)).isEmpty();
    }
}
