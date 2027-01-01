package org.remus.giteabot.agent.loop;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.ai.model.ChatTurn;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link TokenUsageTracker}, focusing on the corrected threshold
 * logic that uses the most recent call's input tokens instead of the
 * cumulative total.
 */
@ExtendWith(OutputCaptureExtension.class)
class TokenUsageTrackerTest {

    private AgentSession session;

    @BeforeEach
    void setUp() {
        session = new AgentSession();
        session.setId(1L);
        session.setRepoOwner("test");
        session.setRepoName("repo");
        session.setIssueNumber(1L);
    }

    private static TokenUsageTracker tracker(int contextWindowTokens) {
        TokenUsageTracker tracker = new TokenUsageTracker(0.7);
        tracker.useContextWindow(contextWindowTokens);
        return tracker;
    }

    @Test
    void record_withExplicitTokens_usesProvidedValues() {
        TokenUsageTracker tracker = tracker(200_000);
        ChatTurn turn = new ChatTurn("response", null, null, 1000L, 500L);

        tracker.record(session, turn, 10_000);

        assertEquals(1000L, session.getTotalInputTokens());
        assertEquals(500L, session.getTotalOutputTokens());
    }

    @Test
    void record_withoutExplicitTokens_estimatesFromChars() {
        TokenUsageTracker tracker = tracker(200_000);
        ChatTurn turn = ChatTurn.text("response"); // 8 chars -> 2 tokens

        tracker.record(session, turn, 4000); // 4000 chars -> 1000 tokens

        assertEquals(1000L, session.getTotalInputTokens());
        assertEquals(2L, session.getTotalOutputTokens());
    }

    @Test
    void record_accumulatesTokensAcrossCalls() {
        TokenUsageTracker tracker = tracker(200_000);

        ChatTurn turn1 = new ChatTurn("r1", null, null, 1000L, 100L);
        ChatTurn turn2 = new ChatTurn("r2", null, null, 2000L, 200L);

        tracker.record(session, turn1, 10_000);
        tracker.record(session, turn2, 20_000);

        assertEquals(3000L, session.getTotalInputTokens());
        assertEquals(300L, session.getTotalOutputTokens());
    }

    @Test
    void shouldCompactProactively_belowThreshold_returnsFalse() {
        TokenUsageTracker tracker = tracker(200_000);

        // Record a call with 100k input tokens (50% of 200k context)
        ChatTurn turn = new ChatTurn("r", null, null, 100_000L, 1000L);
        tracker.record(session, turn, 400_000);

        assertFalse(tracker.shouldCompactProactively(session));
    }

    @Test
    void shouldCompactProactively_aboveThreshold_returnsTrue() {
        TokenUsageTracker tracker = tracker(200_000);

        // Record a call with 150k input tokens (75% of 200k context)
        ChatTurn turn = new ChatTurn("r", null, null, 150_000L, 1000L);
        tracker.record(session, turn, 600_000);

        assertTrue(tracker.shouldCompactProactively(session));
    }

    @Test
    void shouldCompactProactively_usesLastCallNotCumulative() {
        TokenUsageTracker tracker = tracker(200_000);

        // First call: 50k tokens
        ChatTurn turn1 = new ChatTurn("r1", null, null, 50_000L, 1000L);
        tracker.record(session, turn1, 200_000);
        assertFalse(tracker.shouldCompactProactively(session));

        // Second call: 30k tokens (cumulative now 80k, but last call is 30k = 15% of 200k)
        ChatTurn turn2 = new ChatTurn("r2", null, null, 30_000L, 500L);
        tracker.record(session, turn2, 120_000);

        // Should NOT trigger because last call was only 30k (15%), even though
        // cumulative is 80k (40%)
        assertFalse(tracker.shouldCompactProactively(session));
        assertEquals(80_000L, session.getTotalInputTokens()); // cumulative for audit
    }

    @Test
    void shouldCompactProactively_largeLastCall_triggers() {
        TokenUsageTracker tracker = tracker(200_000);

        // Multiple small calls
        for (int i = 0; i < 10; i++) {
            ChatTurn small = new ChatTurn("r", null, null, 5_000L, 100L);
            tracker.record(session, small, 20_000);
        }
        assertFalse(tracker.shouldCompactProactively(session)); // cumulative 50k, last 5k

        // One large call
        ChatTurn large = new ChatTurn("r", null, null, 150_000L, 1000L);
        tracker.record(session, large, 600_000);

        assertTrue(tracker.shouldCompactProactively(session)); // last call 150k > 70%
    }

    @Test
    void shouldCompactProactively_nullSession_returnsFalse() {
        TokenUsageTracker tracker = tracker(200_000);

        assertFalse(tracker.shouldCompactProactively(null));
    }

    @Test
    void shouldCompactProactively_zeroContextWindow_returnsFalse() {
        TokenUsageTracker tracker = tracker(0);

        ChatTurn turn = new ChatTurn("r", null, null, 150_000L, 1000L);
        tracker.record(session, turn, 600_000);

        assertFalse(tracker.shouldCompactProactively(session));
    }

    @Test
    void usageFraction_belowThreshold_returnsCorrectFraction() {
        TokenUsageTracker tracker = tracker(200_000);

        ChatTurn turn = new ChatTurn("r", null, null, 100_000L, 1000L);
        tracker.record(session, turn, 400_000);

        assertEquals(0.5, tracker.usageFraction(session), 0.001);
    }

    @Test
    void usageFraction_zeroContextWindow_returnsZero() {
        TokenUsageTracker tracker = tracker(0);

        ChatTurn turn = new ChatTurn("r", null, null, 100_000L, 1000L);
        tracker.record(session, turn, 400_000);

        assertEquals(0.0, tracker.usageFraction(session));
    }

    @Test
    void usageFraction_reflectsLastCallOnly() {
        TokenUsageTracker tracker = tracker(200_000);

        // Large call
        ChatTurn large = new ChatTurn("r", null, null, 150_000L, 1000L);
        tracker.record(session, large, 600_000);
        assertEquals(0.75, tracker.usageFraction(session), 0.001);

        // Small call
        ChatTurn small = new ChatTurn("r", null, null, 20_000L, 100L);
        tracker.record(session, small, 80_000);

        // Should reflect the small call, not cumulative
        assertEquals(0.1, tracker.usageFraction(session), 0.001);
    }

    @Test
    void record_nullSession_noOp() {
        TokenUsageTracker tracker = tracker(200_000);
        ChatTurn turn = new ChatTurn("r", null, null, 1000L, 100L);

        // Should not throw and should leave the (null) session untouched
        assertDoesNotThrow(() -> tracker.record(null, turn, 4000));
    }

    @Test
    void threshold_atExactBoundary_triggers() {
        TokenUsageTracker tracker = tracker(200_000);

        // Exactly at 70%
        ChatTurn turn = new ChatTurn("r", null, null, 140_000L, 1000L);
        tracker.record(session, turn, 560_000);

        assertTrue(tracker.shouldCompactProactively(session));
    }

    @Test
    void threshold_justBelowBoundary_doesNotTrigger() {
        TokenUsageTracker tracker = tracker(200_000);

        // Just below 70%
        ChatTurn turn = new ChatTurn("r", null, null, 139_999L, 1000L);
        tracker.record(session, turn, 559_996);

        assertFalse(tracker.shouldCompactProactively(session));
    }

    /** Of 30,000 tokens a compacted prompt may fill 58,800 characters. */
    @Test
    void warnIfLittleRoomForHistory_whenTheFixedPartIsLargerThanTheRoomForTheHistory(CapturedOutput output) {
        TokenUsageTracker tracker = tracker(30_000);

        tracker.warnIfLittleRoomForHistory("run", 29_000);
        tracker(0).warnIfLittleRoomForHistory("run", 1_000_000);
        assertFalse(output.getAll().contains("take up about"));

        tracker.warnIfLittleRoomForHistory("run", 30_000);
        assertTrue(output.getAll().contains("take up about 7500 of the 30000 tokens"));
    }
}
