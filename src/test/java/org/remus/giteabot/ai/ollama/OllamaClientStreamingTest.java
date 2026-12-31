package org.remus.giteabot.ai.ollama;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.agent.loop.AgentRunContext;
import org.remus.giteabot.agent.loop.StepDecision;
import org.remus.giteabot.agent.tools.AgentToolRouter;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.ai.AiAuditRecorder;
import org.remus.giteabot.ai.StubHttpServer;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.prworkflow.agentreview.ReviewAgentStrategy;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.ai.StubHttpServer.drain;

/**
 * Streaming merge behaviour of {@link OllamaClient}: it now sends
 * {@code stream:true} to {@code /api/chat} and reassembles the NDJSON chunks
 * into a single {@link OllamaResponse}. These tests drive the real client
 * against a JDK HTTP server stub ({@link StubHttpServer}) that emits the same chunk sequences a
 * live Ollama server produces.
 */
class OllamaClientStreamingTest {

    @RegisterExtension
    final StubHttpServer server = new StubHttpServer();

    // -----------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------

    private OllamaClient client() {
        OllamaClient client = new OllamaClient(server.restClient(5000),
                "test-model", 128, true);
        client.setUsageProperties(new AiUsageProperties());
        return client;
    }

    /** Captures the last (input, output) token pair passed to reportUsage. */
    private static final class CapturingRecorder implements AiAuditRecorder {
        long input = -1;
        long output = -1;
        long invocations = 0;
        String lastRawResponse;

        @Override
        public void recordUsage(long inputTokens, long outputTokens,
                                long cacheCreation, long cacheRead,
                                String rawRequest, String rawResponse) {
            this.input = inputTokens;
            this.output = outputTokens;
            this.lastRawResponse = rawResponse;
            this.invocations++;
        }

    }

    private void attachRecorder(OllamaClient client, CapturingRecorder recorder) {
        client.setAuditRecorder(recorder);
    }

    /** Emits the given NDJSON lines (one OllamaResponse per line) then closes. */
    private void emitNdjson(String... lines) {
        server.createContext("/api/chat", exchange -> {
            try (exchange) {
                drain(exchange);
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                exchange.sendResponseHeaders(200, 0); // chunked
                OutputStream os = exchange.getResponseBody();
                for (String line : lines) {
                    os.write(line.getBytes(StandardCharsets.UTF_8));
                    os.write('\n');
                    os.flush();
                }
            } catch (IOException e) {
                // best effort
            }
        });
        server.start();
    }

    // -----------------------------------------------------------------
    // AC 1: NDJSON merge — concatenated text + counters from the final chunk
    // -----------------------------------------------------------------

    @Test
    void ndjsonMerge_concatenatesContentAndTakesCountersFromFinalChunk() {
        // The reference chunk stream from the incident report, with the final
        // chunk carrying the usage counters (prompt_eval_count / eval_count).
        emitNdjson(
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"Orange\"},\"done\":false}",
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\" wavelengths\"},\"done\":false}",
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\" dominate.\"},\"done\":false}",
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"done\":true,"
                        + "\"done_reason\":\"stop\",\"prompt_eval_count\":16,\"eval_count\":491}"
        );

        CapturingRecorder recorder = new CapturingRecorder();
        OllamaClient client = client();
        attachRecorder(client, recorder);

        String review = client.chat(List.of(), "review this PR", List.of(), "You are a code reviewer.", null).assistantText();

        assertEquals("Orange wavelengths dominate.", review);
        // Counters come from the single done:true chunk (not summed from others).
        assertEquals(16L, recorder.input, "prompt tokens from final chunk");
        assertEquals(491L, recorder.output, "eval tokens from final chunk");
        assertEquals(1, recorder.invocations, "usage reported exactly once");
    }

    // -----------------------------------------------------------------
    // AC 6: tool calls can arrive before or in the final chunk
    // -----------------------------------------------------------------

    @Test
    void toolCalls_streamedFromFinalChunk_andSynthesizeIds() {
        emitNdjson(
                "{\"model\":\"m\",\"created_at\":\"t\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"done\":false}",
                "{\"model\":\"m\",\"created_at\":\"t\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"\","
                        + "\"tool_calls\":[{\"function\":{\"name\":\"search\","
                        + "\"arguments\":{\"query\":\"npe\"}}}]},"
                        + "\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":10,\"eval_count\":5}"
        );

        OllamaClient client = client();
        CapturingRecorder recorder = new CapturingRecorder();
        attachRecorder(client, recorder);

        ChatTurn turn = client.chat(
                List.of(), "please search",
                List.of(new ToolDescriptor("search", "search the code base", null)),
                "You are an agent.", null);

        assertTrue(turn.hasToolCalls(), "turn should carry the streamed tool call");
        assertEquals(1, turn.toolCalls().size());
        ToolCall call = turn.toolCalls().get(0);
        assertEquals("search", call.name(), "sanitised name is desanitised back on read");
        // Ollama supplies no call id; the client synthesises "<name>:<index>".
        assertEquals("search:0", call.id());
        assertEquals(StopReason.TOOL_USE, turn.stopReason());
        assertEquals(10L, turn.inputTokens());
        assertEquals(5L, turn.outputTokens());
    }

    @Test
    void toolCallBeforeFinalChunkKeepsReviewInExploration() {
        emitNdjson(
                "{\"message\":{\"content\":\"CHECKING\"},\"done\":false}",
                """
                {"message":{"tool_calls":[{"id":"call-1","function":{"index":0,"name":"cat","arguments":{"path":"Example.java"}}}]},"done":false}
                """.strip(),
                "{\"done\":true,\"done_reason\":\"stop\",\"prompt_eval_count\":301,\"eval_count\":74}");
        OllamaClient client = client();
        CapturingRecorder recorder = new CapturingRecorder();
        attachRecorder(client, recorder);
        ChatTurn turn = client.chat(List.of(), "Read Example.java",
                List.of(new ToolDescriptor("cat", "Read a file", null)), "sys", null);
        AgentToolRouter router = mock(AgentToolRouter.class);
        when(router.execute(eq(AgentToolRouter.Mode.REVIEW), any()))
                .thenReturn(new ToolResult(true, 0, "class Example {}", ""));
        ReviewAgentStrategy strategy = new ReviewAgentStrategy("sys", router, new ToolCatalog(new AgentConfigProperties()),
                null, Set.of("cat"), null, null, null, 1, 1, 1, null, null, null, null);
        AgentRunContext context = AgentRunContext.forIssue(null, "owner", "repo", 1L, null, "main");

        StepDecision decision = strategy.step(context, turn, 1);

        assertInstanceOf(StepDecision.ContinueWithToolResults.class, decision);
        assertEquals(StopReason.TOOL_USE, turn.stopReason());
        assertEquals("CHECKING", turn.assistantText());
        assertEquals(1, turn.toolCalls().size());
        assertEquals("cat", turn.toolCalls().getFirst().name());
        assertEquals("Example.java", turn.toolCalls().getFirst().args().get("path").asString());
        assertEquals(301L, turn.inputTokens());
        assertEquals(74L, turn.outputTokens());
        assertEquals(1, recorder.invocations);
        verify(router).execute(eq(AgentToolRouter.Mode.REVIEW), any());
    }

    @Test
    void toolCallsFromEveryChunkKeepTheirOrderAndDistinctIds() {
        emitNdjson(
                """
                {"message":{"tool_calls":[{"function":{"name":"cat","arguments":{"path":"a.java"}}}]},"done":false}
                """.strip(),
                """
                {"message":{"tool_calls":[{"function":{"name":"cat","arguments":{"path":"a.java"}}}]},"done":false}
                """.strip(),
                """
                {"message":{"tool_calls":[{"function":{"name":"cat","arguments":{"path":"b.java"}}}]},"done":true,"done_reason":"stop","prompt_eval_count":10,"eval_count":5}
                """.strip());

        ChatTurn turn = client().chat(List.of(), "Read the files",
                List.of(new ToolDescriptor("cat", "Read a file", null)), "sys", null);

        assertEquals(StopReason.TOOL_USE, turn.stopReason());
        assertEquals(List.of("cat:0", "cat:1", "cat:2"), turn.toolCalls().stream().map(ToolCall::id).toList());
        assertEquals(List.of("a.java", "a.java", "b.java"), turn.toolCalls().stream()
                .map(call -> call.args().get("path").asString()).toList());
        assertEquals(10L, turn.inputTokens());
        assertEquals(5L, turn.outputTokens());
    }

    @ParameterizedTest
    @CsvSource({"length, MAX_TOKENS", "unknown, OTHER"})
    void failedCompletionRetainsEarlierToolCallsWithoutExecutingThem(String reason, StopReason expected) {
        emitNdjson(
                """
                {"message":{"content":"CHECKING","tool_calls":[{"function":{"name":"cat","arguments":{"path":"a.java"}}}]},"done":false}
                """.strip(),
                "{\"done\":true,\"done_reason\":\"" + reason + "\",\"prompt_eval_count\":10,\"eval_count\":8}");

        ChatTurn turn = client().chat(List.of(), "Read the file",
                List.of(new ToolDescriptor("cat", "Read a file", null)), "sys", null);

        assertEquals(expected, turn.stopReason());
        assertEquals(1, turn.toolCalls().size());
        assertReviewRejected(turn);
    }

    @Test
    void nativeStreamWithoutDoneChunkIsNotACompletedToolTurn() {
        emitNdjson("""
                {"message":{"content":"partial","tool_calls":[{"function":{"name":"search","arguments":{}}}]},"done":false,"done_reason":"stop"}
                """.strip(), "{\"message\":{\"content\":\" tail\"},\"done\":false}");

        ChatTurn turn = client().chat(List.of(), "please search",
                List.of(new ToolDescriptor("search", "Search the code base", null)), "sys", null);

        assertEquals(StopReason.OTHER, turn.stopReason());
        assertEquals("partial tail", turn.assistantText());
        assertEquals(1, turn.toolCalls().size());
        assertReviewRejected(turn);
    }

    private static void assertReviewRejected(ChatTurn turn) {
        AgentToolRouter router = mock(AgentToolRouter.class);
        ReviewAgentStrategy strategy = new ReviewAgentStrategy("sys", router, new ToolCatalog(new AgentConfigProperties()),
                null, Set.of(), null, null, null, 1, 1, 1, null, null, null, null);
        AgentRunContext context = AgentRunContext.forIssue(null, "owner", "repo", 1L, null, "main");

        StepDecision.Finish decision = assertInstanceOf(StepDecision.Finish.class, strategy.step(context, turn, 1));

        assertFalse(decision.outcome().success());
        verifyNoInteractions(router);
    }

    // -----------------------------------------------------------------
    // AC 5: usage parity — recorded totals are the final chunk's counters,
    // not the sum of per-chunk counters.
    // -----------------------------------------------------------------

    @Test
    void usageParity_recordsFinalChunkCountersNotASum() {
        // Deliberately put (fake) per-chunk counters on the intermediate chunks.
        // The merge must use the final chunk's values, not sum the stream.
        emitNdjson(
                "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"a\"},\"done\":false,\"eval_count\":5}",
                "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"b\"},\"done\":false,\"eval_count\":10}",
                "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"\"},\"done\":true,"
                        + "\"done_reason\":\"stop\",\"prompt_eval_count\":16,\"eval_count\":491}"
        );

        OllamaClient client = client();
        CapturingRecorder recorder = new CapturingRecorder();
        attachRecorder(client, recorder);

        String out = client.chat(List.of(), "hi", List.of(), "review", null).assistantText();

        assertEquals("ab", out);
        assertEquals(16L, recorder.input, "input tokens = final chunk prompt_eval_count");
        assertEquals(491L, recorder.output, "output tokens = final chunk eval_count (not 5+10+491)");
    }

    // -----------------------------------------------------------------
    // edge case: empty stream (0 chunks) -> existing empty-response fallback
    // -----------------------------------------------------------------

    @Test
    void emptyStream_returnsExistingEmptyResponseFallback() {
        server.createContext("/api/chat", exchange -> {
            try {
                drain(exchange);
                exchange.sendResponseHeaders(200, 0); // empty 200, no body
            } catch (IOException e) {
                // best effort
            } finally {
                exchange.close();
            }
        });
        server.start();

        OllamaClient client = client();
        // The caller decides what an empty answer means (CodeReviewService posts a notice).
        String out = client.chat(List.of(), "hi", List.of(), "review", null).assistantText();
        assertTrue(out.isEmpty(), "expected an empty answer, got: " + out);
    }

    // -----------------------------------------------------------------
    // degraded stream: content arrives but the stream ends without a
    // done:true chunk (provider/proxy truncation). The last chunk is the
    // metadata fallback, so model metadata and any counters it carried
    // must be preserved, not silently dropped.
    // -----------------------------------------------------------------

    @Test
    void partialStreamWithoutDoneChunk_preservesModelMetadataFromLastChunk() {
        // No final chunk: the stream simply ends after the last content chunk.
        // The last chunk deliberately carries a model and (fake) counters.
        emitNdjson(
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"partial \"},\"done\":false}",
                "{\"model\":\"qwen3.8:latest\",\"created_at\":\"2026-01-01T00:00:00Z\","
                        + "\"message\":{\"role\":\"assistant\",\"content\":\"text\"},\"done\":false,"
                        + "\"prompt_eval_count\":7,\"eval_count\":3}"
        );

        AiUsageProperties props = new AiUsageProperties();
        props.setRawPayloadsEnabled(true);

        OllamaClient client = client();
        client.setUsageProperties(props);
        CapturingRecorder recorder = new CapturingRecorder();
        attachRecorder(client, recorder);

        String out = client.chat(List.of(), "hi", List.of(), "review", null).assistantText();

        assertEquals("partial text", out);
        // Counters from the last chunk (not summed, not dropped).
        assertEquals(7L, recorder.input, "prompt tokens from last chunk");
        assertEquals(3L, recorder.output, "eval tokens from last chunk");
        // Raw audit payload is serialized from the merged response, so the
        // model metadata from the last chunk must be present in it.
        assertNotNull(recorder.lastRawResponse, "raw payload should be captured");
        assertTrue(recorder.lastRawResponse.contains("\"model\":\"qwen3.8:latest\""),
                "model metadata must survive a stream without a done chunk, got: "
                        + recorder.lastRawResponse);
    }

    @Test
    void isPromptTooLongError_nullBody_doesNotThrowAndReturnsFalse() {
        // A 4xx response without a body produces a null response body;
        // classification must not turn that into an NPE during retry logic.
        OllamaClient client = client();
        HttpClientErrorException e = new HttpClientErrorException(
                HttpStatus.BAD_REQUEST, "Bad Request", null, null, null);
        assertFalse(client.isPromptTooLongError(e),
                "null body is not a prompt-too-long error");
    }
}
