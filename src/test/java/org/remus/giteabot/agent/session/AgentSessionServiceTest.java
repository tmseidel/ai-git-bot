package org.remus.giteabot.agent.session;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.session.model.PendingMessage;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.session.entity.ConversationMessage;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link AgentSessionService} against a mocked repository: the batch
 * flush of a round, the plan columns, and the replay of a persisted conversation.
 */
@ExtendWith(MockitoExtension.class)
class AgentSessionServiceTest {

    @Mock private AgentSessionRepository repository;

    private AgentSessionService service() {
        return new AgentSessionService(repository);
    }

    /** A session with the given id that the repository hands out as the managed entity. */
    private AgentSession managedSession(long id) {
        AgentSession managed = new AgentSession("o", "r", 1L, "title");
        managed.setId(id);
        when(repository.getReferenceById(id)).thenReturn(managed);
        return managed;
    }

    private static AgentSession detachedSession(long id) {
        AgentSession session = new AgentSession("o", "r", 1L, "title");
        session.setId(id);
        return session;
    }

    /**
     * The Phase 2 batch-flush contract of {@link AgentSessionService#flushMessages}:
     * all of a round's messages and the cumulative token counts are written to the
     * managed entity, and the messages carry strictly-increasing, call-ordered
     * timestamps so the unordered {@code messages} Set replays in the order they
     * were produced.
     */
    /**
     * The gate a re-assignment walks through (#764): only a FAILED session of the assigning agent
     * is restarted, and restarting means an empty history and no branch, PR or plan — the row
     * itself stays, because {@code agent_sessions} is unique per issue.
     */
    @Nested
    class RestartFailedSession {

        @Test
        void restartFailedSession_resetsAFailedSessionOfTheSameAgent() {
            AgentSession managed = new AgentSession("owner", "repo", 1L, "title");
            managed.setId(3L);
            managed.setStatus(AgentSession.AgentSessionStatus.FAILED);
            managed.setBranchName("ai-agent/issue-1");
            managed.setPrNumber(17L);
            managed.setLastPlanSummary("plan");
            managed.setLastPlanJson("{}");
            managed.setLastPlanAt(Instant.now());
            managed.setTotalInputTokens(8_200_000L);
            managed.addMessage("user", "kickoff");
            when(repository.findByRepoOwnerAndRepoNameAndIssueNumberForUpdate("owner", "repo", 1L))
                    .thenReturn(Optional.of(managed));

            Optional<AgentSession> restarted = service().restartFailedSession(
                    "owner", "repo", 1L, AgentSession.AgentSessionType.CODING);

            assertThat(restarted).isPresent();
            assertThat(restarted.get()).isSameAs(managed);
            assertThat(managed.getStatus()).isEqualTo(AgentSession.AgentSessionStatus.IN_PROGRESS);
            assertThat(managed.getMessages()).isEmpty();
            assertThat(managed.getBranchName()).isNull();
            assertThat(managed.getPrNumber()).isNull();
            assertThat(managed.getLastPlanSummary()).isNull();
            assertThat(managed.getLastPlanJson()).isNull();
            assertThat(managed.getLastPlanAt()).isNull();
            // What the failed run already consumed stays on the session's cost record.
            assertThat(managed.getTotalInputTokens()).isEqualTo(8_200_000L);
        }

        @Test
        void restartFailedSession_leavesARunningSessionAlone() {
            AgentSession managed = new AgentSession("owner", "repo", 1L, "title");
            managed.setStatus(AgentSession.AgentSessionStatus.IN_PROGRESS);
            managed.setBranchName("ai-agent/issue-1");
            managed.addMessage("user", "kickoff");
            when(repository.findByRepoOwnerAndRepoNameAndIssueNumberForUpdate("owner", "repo", 1L))
                    .thenReturn(Optional.of(managed));

            assertThat(service().restartFailedSession("owner", "repo", 1L,
                    AgentSession.AgentSessionType.CODING)).isEmpty();

            assertThat(managed.getStatus()).isEqualTo(AgentSession.AgentSessionStatus.IN_PROGRESS);
            assertThat(managed.getBranchName()).isEqualTo("ai-agent/issue-1");
            assertThat(managed.getMessages()).hasSize(1);
        }

        @Test
        void restartFailedSession_leavesAFailedSessionOfTheOtherAgentAlone() {
            AgentSession managed = new AgentSession("owner", "repo", 1L, "title");
            managed.setStatus(AgentSession.AgentSessionStatus.FAILED);
            managed.setSessionType(AgentSession.AgentSessionType.WRITER);
            when(repository.findByRepoOwnerAndRepoNameAndIssueNumberForUpdate("owner", "repo", 1L))
                    .thenReturn(Optional.of(managed));

            assertThat(service().restartFailedSession("owner", "repo", 1L,
                    AgentSession.AgentSessionType.CODING)).isEmpty();

            assertThat(managed.getStatus()).isEqualTo(AgentSession.AgentSessionStatus.FAILED);
        }

        @Test
        void restartFailedSession_withoutASession_returnsEmpty() {
            when(repository.findByRepoOwnerAndRepoNameAndIssueNumberForUpdate("owner", "repo", 1L))
                    .thenReturn(Optional.empty());

            assertThat(service().restartFailedSession("owner", "repo", 1L,
                    AgentSession.AgentSessionType.CODING)).isEmpty();
        }
    }

    @Nested
    class FlushMessages {

        @Test
        void flushMessages_appendsBatchWithCallOrderedTimestampsAndTokens() {
            AgentSession managed = managedSession(7L);
            AgentSessionService svc = service();

            List<PendingMessage> batch = List.of(
                    new PendingMessage("user", "kickoff"),
                    new PendingMessage("assistant", "first-ai"),
                    new PendingMessage("tool", "[call_1] result"),
                    new PendingMessage("user", "follow-up"));

            AgentSession result = svc.flushMessages(7L, batch, 1234L, 567L);

            // Returns the managed entity.
            assertThat(result).isSameAs(managed);

            // Token counts persisted on the managed entity.
            assertThat(managed.getTotalInputTokens()).isEqualTo(1234L);
            assertThat(managed.getTotalOutputTokens()).isEqualTo(567L);

            // All four messages were appended.
            assertThat(managed.getMessages()).hasSize(4);

            // Sorting by createdAt (how toAiMessages replays) yields call order, and
            // the timestamps are strictly increasing so the order is unambiguous.
            List<ConversationMessage> sorted = managed.getMessages().stream()
                    .sorted(Comparator.comparing(ConversationMessage::getCreatedAt))
                    .toList();
            assertThat(sorted).extracting(ConversationMessage::getContent)
                    .containsExactly("kickoff", "first-ai", "[call_1] result", "follow-up");
            for (int i = 1; i < sorted.size(); i++) {
                assertThat(sorted.get(i).getCreatedAt())
                        .isAfter(sorted.get(i - 1).getCreatedAt());
            }

            // The service's replay view drops the tool message and preserves order.
            assertThat(svc.toAiMessages(managed)).extracting(AiMessage::getContent)
                    .containsExactly("kickoff", "first-ai", "follow-up");
        }

        @Test
        void flushMessages_persistsTheNativeToolPayloadOfTheRound() {
            AgentSession managed = managedSession(7L);
            AgentSessionService svc = service();

            ToolCall call = new ToolCall("call_1", "cat",
                    AgentJackson.mapper().readTree("{\"path\":\"README.md\"}"), null);
            svc.flushMessages(7L, List.of(
                    new PendingMessage("assistant", "reading",
                            new PendingMessage.ToolPayload(List.of(call), null)),
                    new PendingMessage("tool", "[call_1] README body",
                            new PendingMessage.ToolPayload(null, "call_1"))), 10L, 20L);

            List<ConversationMessage> stored = managed.getMessages().stream()
                    .sorted(Comparator.comparing(ConversationMessage::getCreatedAt))
                    .toList();

            // The assistant turn carries the call (id, name and JSON args) ...
            assertThat(stored.get(0).getToolCalls())
                    .contains("\"id\":\"call_1\"")
                    .contains("\"name\":\"cat\"")
                    .contains("\"path\":\"README.md\"");
            assertThat(stored.get(0).getToolCallId()).isNull();
            // ... and the tool row names the call it answers.
            assertThat(stored.get(1).getToolCalls()).isNull();
            assertThat(stored.get(1).getToolCallId()).isEqualTo("call_1");

            // The pair is therefore replayable.
            assertThat(svc.toAiMessages(managed)).extracting(AiMessage::getRole)
                    .containsExactly("assistant", "tool");
        }
    }

    /**
     * Step 7.1 — {@link AgentSessionService#recordPlan} writes the latest plan
     * summary, raw JSON and timestamp to the managed proxy (for DB persistence) and
     * returns that managed entity.
     *
     * <p>Phase 1 of the AgentSession state cleanup removed the dual-mutation
     * workaround: the caller's (possibly detached) object is no longer mutated,
     * so callers must rebind to the returned managed entity.</p>
     */
    @Nested
    class RecordPlan {

        @Test
        void recordPlanWritesAllThreeColumnsToManagedEntityAndReturnsIt() {
            AgentSession managed = managedSession(42L);
            AgentSession session = detachedSession(42L);

            Instant before = Instant.now();
            AgentSession result = service().recordPlan(session, "short summary", "{\"summary\":\"short summary\"}");

            // The managed entity is mutated and returned
            assertThat(result).isSameAs(managed);
            assertThat(result.getLastPlanSummary()).isEqualTo("short summary");
            assertThat(result.getLastPlanJson()).isEqualTo("{\"summary\":\"short summary\"}");
            assertThat(result.getLastPlanAt()).isAfterOrEqualTo(before);

            // The caller's detached object is no longer mutated
            assertThat(session.getLastPlanSummary()).isNull();
            assertThat(session.getLastPlanJson()).isNull();
            assertThat(session.getLastPlanAt()).isNull();
        }

        @Test
        void recordPlanOnAnUnsavedSessionTouchesNoRepository() {
            AgentSession transientSession = new AgentSession("o", "r", 7L, "PR");

            assertThat(service().recordPlan(transientSession, "summary", "{}")).isSameAs(transientSession);

            verifyNoInteractions(repository);
        }

        @Test
        void recordPlanOverwritesPreviousValuesOnRepeatedCalls() {
            AgentSession managed = managedSession(42L);
            AgentSessionService svc = service();
            AgentSession session = detachedSession(42L);

            svc.recordPlan(session, "first", "{\"v\":1}");
            svc.recordPlan(session, "second", "{\"v\":2}");

            // The managed proxy reflects the latest values
            assertThat(managed.getLastPlanSummary()).isEqualTo("second");
            assertThat(managed.getLastPlanJson()).isEqualTo("{\"v\":2}");
        }

        /**
         * The native prose paths pass the model's whole assistant turn as the summary.
         * A 2655-char answer used to reach {@code last_plan_summary VARCHAR(2048)} and fail
         * the commit, which discarded the round's work.
         */
        @Test
        void recordPlanCapsALongProseSummaryToFitTheColumn() {
            AgentSession managed = managedSession(42L);
            AgentSession session = detachedSession(42L);

            String prose = ("## Summary\n\nI changed the parser.\n\n").repeat(75);
            assertThat(prose.length()).isGreaterThan(2048);

            service().recordPlan(session, prose, prose);

            String stored = managed.getLastPlanSummary();
            assertThat(stored).hasSizeLessThanOrEqualTo(2001);
            assertThat(stored.length()).isLessThan(prose.length());
            assertThat(stored).doesNotContain("\n");
            assertThat(stored).startsWith("## Summary I changed the parser.").endsWith("…");
            // The raw column is TEXT and keeps the full turn.
            assertThat(managed.getLastPlanJson()).isEqualTo(prose);
        }
    }

    /**
     * Regression: when a follow-up comment arrives after a previously aborted /
     * tool-heavy run, the in-DB conversation history contains {@code role:"tool"}
     * messages and (for native function-calling providers) assistant turns whose
     * only payload was {@code tool_calls}. Replaying those naively to OpenAI /
     * Anthropic fails with
     * <em>"messages with role 'tool' must be a response to a preceeding message
     * with 'tool_calls'"</em> when the tool rows disagree with the payload the
     * preceding assistant turn announced. Rows that cannot be paired — persisted
     * before the payload columns existed, orphaned, or answered twice — are stripped
     * when rebuilding the AI history, while a complete persisted pair is replayed.
     *
     * <p>A pair is only replayed <em>complete</em>: an assistant turn whose announced
     * calls were never answered (the writer's give-up branch, or any strategy that
     * finishes on a tool-call turn) loses its payload, because OpenAI and Anthropic
     * reject an assistant {@code tool_calls} message without the matching tool results.
     * Replayed ids are rewritten to the alphabet every provider accepts, and the
     * {@code "[<id>] "} review marker the loop stores with a tool row is stripped.</p>
     */
    @Nested
    class ToAiMessages {

        @Test
        void toAiMessages_dropsToolRoleAndBlankAssistantMessages() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Implement feature X", 1);
            addMessageAt(session, "assistant", "", 2); // tool-call-only turn (tool_calls lost on persistence)
            addMessageAt(session, "tool", "[call_123] some result", 3); // orphaned tool result
            addMessageAt(session, "assistant", "Done with first round.", 4);
            addMessageAt(session, "user", "Please continue", 5);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "user");
            assertThat(messages).extracting(AiMessage::getContent)
                    .containsExactly("Implement feature X", "Done with first round.", "Please continue");
        }

        @Test
        void toAiMessages_keepsNormalConversation() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Hello", 1);
            addMessageAt(session, "assistant", "Hi", 2);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).hasSize(2);
            assertThat(messages.get(0).getRole()).isEqualTo("user");
            assertThat(messages.get(1).getRole()).isEqualTo("assistant");
        }

        @Test
        void toAiMessages_replaysAPersistedToolExchange() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Implement feature X", 1);
            addPayloadMessageAt(session, "assistant", "", toolCallsJson("call_123", "cat"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_123] file body", null, "call_123", 3);
            addMessageAt(session, "assistant", "Done with first round.", 4);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool", "assistant");
            assertThat(messages.get(1).getToolCalls()).extracting(ToolCall::id).containsExactly("call_123");
            assertThat(messages.get(2).getToolCallId()).isEqualTo("call_123");
            assertThat(messages.get(2).getToolResult()).isEqualTo("file body");
        }

        @Test
        void toAiMessages_dropsToolRowsThatAnswerNoAnnouncedCall() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Implement feature X", 1);
            addPayloadMessageAt(session, "assistant", "reading", toolCallsJson("call_1", "cat"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_1] first", null, "call_1", 3);
            addPayloadMessageAt(session, "tool", "[call_1] answered twice", null, "call_1", 4);
            addPayloadMessageAt(session, "tool", "[call_2] never announced", null, "call_2", 5);
            addPayloadMessageAt(session, "tool", "[call_1] id without a payload turn", null, null, 6);
            addMessageAt(session, "user", "Please continue", 7);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool", "user");
            assertThat(messages.get(2).getToolCallId()).isEqualTo("call_1");
            assertThat(messages.get(2).getToolResult()).isEqualTo("first");
        }

        @Test
        void toAiMessages_dropsAnAssistantTurnWhoseCallsWereNeverAnswered() {
            // The wrap-up-then-give-up path: the run finishes on a tool-call turn, so the
            // session holds a payload no tool row answers. Replaying it as-is makes the
            // follow-up run fail with "tool_use ids were found without tool_result blocks".
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Tighten this issue", 1);
            addPayloadMessageAt(session, "assistant", "", toolCallsJson("call_9", "rg"), null, 2);
            addMessageAt(session, "user", "Please continue", 3);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole).containsExactly("user", "user");
            assertThat(messages).allSatisfy(message -> assertThat(message.getToolCalls()).isNullOrEmpty());
        }

        @Test
        void toAiMessages_replaysAPartlyAnsweredTurnAsPlainContent() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Tighten this issue", 1);
            addPayloadMessageAt(session, "assistant", "reading the module",
                    toolCallsJsonForIds("call_1", "call_2"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_1] first", null, "call_1", 3);
            addMessageAt(session, "user", "Please continue", 4);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole).containsExactly("user", "assistant", "user");
            assertThat(messages.get(1).getContent()).isEqualTo("reading the module");
            assertThat(messages.get(1).getToolCalls()).isNullOrEmpty();
        }

        @Test
        void toAiMessages_replaysTheAnnouncedIdsInCallOrderOnceEach() {
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Tighten this issue", 1);
            addPayloadMessageAt(session, "assistant", "", toolCallsJsonForIds("call_a", "call_b"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_b] second", null, "call_b", 3);
            addPayloadMessageAt(session, "tool", "[call_a] first", null, "call_a", 4);
            addPayloadMessageAt(session, "tool", "[call_a] duplicate", null, "call_a", 5);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool", "tool");
            assertThat(messages.get(2).getToolCallId()).isEqualTo("call_a");
            assertThat(messages.get(2).getToolResult()).isEqualTo("first");
            assertThat(messages.get(3).getToolCallId()).isEqualTo("call_b");
            assertThat(messages.get(3).getToolResult()).isEqualTo("second");
        }

        @Test
        void toAiMessages_rewritesIdsToTheAlphabetEveryProviderAccepts() {
            // A local Ollama integration hands out ids like "cat:0"; Anthropic requires
            // ^[a-zA-Z0-9_-]+$ and rejects the request outright. The session can outlive the
            // integration that wrote it, so the pair is rewritten on both sides.
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Tighten this issue", 1);
            addPayloadMessageAt(session, "assistant", "", toolCallsJson("cat:0", "cat"), null, 2);
            addPayloadMessageAt(session, "tool", "[cat:0] file body", null, "cat:0", 3);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages.get(1).getToolCalls()).extracting(ToolCall::id).containsExactly("cat_0");
            assertThat(messages.get(2).getToolCallId()).isEqualTo("cat_0");
            assertThat(messages.get(2).getToolResult()).isEqualTo("file body");
        }

        @Test
        void toAiMessages_replaysACodingAgentFollowUpWithItsEarlierToolExchange() {
            // Replay is shared, so the coding agent gets its earlier tool output back too —
            // it used to be stripped for every agent. The shape is the one the provider
            // needs; the size is whatever the run persisted, already capped by
            // truncateToolMessages while the run was in flight.
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Implement feature X", 1);
            addPayloadMessageAt(session, "assistant", "inspecting the module",
                    toolCallsJsonForIds("call_1", "call_2"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_1] " + "x".repeat(500), null, "call_1", 3);
            addPayloadMessageAt(session, "tool", "[call_2] two matches", null, "call_2", 4);
            addMessageAt(session, "assistant", "Done with first round.", 5);
            addMessageAt(session, "user", "Please continue", 6);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool", "tool", "assistant", "user");
            assertThat(messages.get(1).getToolCalls()).extracting(ToolCall::id)
                    .containsExactly("call_1", "call_2");
            assertThat(messages.get(2).getToolResult()).isEqualTo("x".repeat(500));
            assertThat(messages.get(3).getToolResult()).isEqualTo("two matches");
        }

        @Test
        void toAiMessages_replaysThePairARunWroteWhenItFinishedOnAToolCallRound() {
            // The shape a run leaves behind when it executes tools and then stops: the loop
            // writes the assistant turn and its results in one batch, so the session *ends*
            // on the tool row. Replaying it must keep the pair — a turn replayed as prose is
            // an announcement without an outcome, and the follow-up run repeats the edit.
            AgentSession session = new AgentSession("o", "r", 1L, "title");
            addMessageAt(session, "user", "Add the row-filter checkbox", 1);
            addPayloadMessageAt(session, "assistant", "", toolCallsJson("call_7", "patch-file"), null, 2);
            addPayloadMessageAt(session, "tool", "[call_7] patched tests/e2e/features/Feature.feature (EXACT)",
                    null, "call_7", 3);

            List<AiMessage> messages = service().toAiMessages(session);

            assertThat(messages).extracting(AiMessage::getRole)
                    .containsExactly("user", "assistant", "tool");
            assertThat(messages.get(1).getToolCalls()).extracting(ToolCall::id).containsExactly("call_7");
            assertThat(messages.get(2).getToolCallId()).isEqualTo("call_7");
            assertThat(messages.get(2).getToolResult())
                    .isEqualTo("patched tests/e2e/features/Feature.feature (EXACT)");
        }
    }

    private static void addMessageAt(AgentSession session, String role, String content, long offsetSeconds) {
        addPayloadMessageAt(session, role, content, null, null, offsetSeconds);
    }

    private static void addPayloadMessageAt(AgentSession session, String role, String content,
                                           String toolCalls, String toolCallId, long offsetSeconds) {
        ConversationMessage msg = new ConversationMessage(role, content);
        msg.setCreatedAt(Instant.ofEpochSecond(1_700_000_000L + offsetSeconds));
        msg.setToolCalls(toolCalls);
        msg.setToolCallId(toolCallId);
        session.getMessages().add(msg);
    }

    /** Serialises a payload announcing one call per given id. */
    private static String toolCallsJsonForIds(String... callIds) {
        List<ToolCall> calls = new ArrayList<>();
        for (String id : callIds) {
            calls.add(new ToolCall(id, "cat", AgentJackson.mapper().readTree("{}"), null));
        }
        return AgentJackson.mapper().writeValueAsString(calls);
    }

    /** Serialises a one-call payload the way {@code AgentSessionService} stores it. */
    private static String toolCallsJson(String callId, String toolName) {
        return AgentJackson.mapper().writeValueAsString(
                List.of(new ToolCall(callId, toolName, AgentJackson.mapper().readTree("{}"), null)));
    }
}
