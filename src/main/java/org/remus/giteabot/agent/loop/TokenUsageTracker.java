package org.remus.giteabot.agent.loop;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.ChatTurn;

/**
 * Tracks token usage for a single agent session and triggers proactive
 * compaction when the most recent AI call's prompt size approaches the
 * context window limit.
 *
 * <p>Token usage is estimated from character counts when the provider does not
 * return explicit token counts. The rough heuristic is 1 token ≈ 4 characters.</p>
 *
 * <p>Proactive compaction is triggered when the <em>last call's</em> input
 * tokens exceed a configurable threshold (default: 70% of the context window).
 * Cumulative totals are tracked on {@link AgentSession} for cost/audit only —
 * they grow superlinearly across rounds (each call's input already includes
 * the full history) and are therefore useless for measuring context-window
 * pressure.</p>
 *
 * <p>This class is session-agnostic at construction time; the session is
 * supplied per call so the same tracker instance can be reused across
 * different run contexts.</p>
 */
@Slf4j
public final class TokenUsageTracker {

    /** Rough approximation: 1 token ≈ 4 characters for English text. */
    private static final int CHARS_PER_TOKEN = 4;

    /**
     * Share of the compaction threshold a compacted prompt may fill. The rest is room for the next
     * rounds, so that the history is not compacted again in every single one.
     */
    private static final double COMPACTED_PROMPT_SHARE = 0.7;

    /** The window of the model that currently serves the calls, 0 while it is unknown. */
    private int contextWindowTokens;
    private final double proactiveCompactionThreshold;

    /**
     * Input tokens from the most recent AI call. Represents the actual prompt
     * size (including full history) and is the correct measure for context-
     * window pressure. Reset on every {@link #record} call.
     */
    private long lastInputTokens;

    /** Characters of the most recent prompt, the counterpart of {@link #lastInputTokens}. */
    private int lastPromptChars;

    /**
     * @param proactiveCompactionThreshold fraction (0.0-1.0) at which proactive
     *                                   compaction triggers (e.g. 0.7 = 70%)
     */
    public TokenUsageTracker(double proactiveCompactionThreshold) {
        this.proactiveCompactionThreshold = proactiveCompactionThreshold;
    }

    /** Sets the context window of the model that currently serves the calls ({@link AiClient#contextWindowTokens}). */
    public void useContextWindow(int contextWindowTokens) {
        this.contextWindowTokens = contextWindowTokens;
    }

    /**
     * Records token usage from a {@link ChatTurn}. If the turn carries explicit
     * token counts, those are used. Otherwise, usage is estimated from character
     * counts.
     *
     * <p>Cumulative totals are accumulated in-memory on the session for
     * cost/audit; persistence is handled by the agent loop's per-round flush
     * ({@code AgentSessionService.flushMessages}). The {@link #lastInputTokens}
     * field is updated with this call's input tokens for the compaction
     * decision.</p>
     *
     * @param session     the agent session to accumulate tokens into
     * @param turn        the AI response turn
     * @param promptChars the character count of the prompt sent in this round
     */
    public void record(AgentSession session, ChatTurn turn, int promptChars) {
        if (session == null) {
            return;
        }
        record(turn, promptChars);
        long outputTokens;

        if (turn.outputTokensReported()) {
            outputTokens = turn.outputTokens();
        } else {
            outputTokens = estimateTokens(turn.assistantText() == null ? 0 : turn.assistantText().length());
        }

        session.accumulateTokens(lastInputTokens, outputTokens);

        log.debug("TokenUsageTracker: session={} round tokens: in={}, out={}, cumulative: in={}, out={}",
                session.getId(), lastInputTokens, outputTokens,
                session.getTotalInputTokens(), session.getTotalOutputTokens());
    }

    /**
     * Records the prompt size of an AI call for a run without an {@link AgentSession}: the reported
     * input tokens, or an estimate from {@code promptChars}.
     */
    public void record(ChatTurn turn, int promptChars) {
        this.lastInputTokens = turn.inputTokensReported() ? turn.inputTokens() : estimateTokens(promptChars);
        this.lastPromptChars = promptChars;
    }

    /**
     * Returns {@code true} if the most recent AI call's input tokens exceed
     * the threshold of the context window, signalling that tool messages
     * should be truncated from history.
     */
    public boolean shouldCompactProactively(AgentSession session) {
        if (session == null || contextWindowTokens <= 0) {
            return false;
        }
        double usage = (double) lastInputTokens / contextWindowTokens;
        if (usage >= proactiveCompactionThreshold) {
            log.info("TokenUsageTracker: session={} last call input {}% exceeds threshold {}%, "
                    + "proactive compaction recommended",
                    session.getId(),
                    String.format("%.1f", usage * 100),
                    String.format("%.1f", proactiveCompactionThreshold * 100));
            return true;
        }
        return false;
    }

    /**
     * Returns the most recent AI call's input token count as a fraction
     * (0.0-1.0) of the context window, or 0 if the context window is unknown.
     */
    public double usageFraction(AgentSession session) {
        if (contextWindowTokens <= 0) {
            return 0.0;
        }
        return (double) lastInputTokens / contextWindowTokens;
    }

    /** Whether a prompt of {@code promptChars} characters is over the compaction threshold. */
    public boolean exceedsThreshold(int promptChars) {
        return contextWindowTokens > 0 && promptChars > thresholdChars();
    }

    /**
     * The compaction threshold in characters of this conversation, measured on the most recent AI
     * call. Code and languages such as Chinese have far fewer characters per token than
     * {@link #CHARS_PER_TOKEN}.
     */
    int thresholdChars() {
        double charsPerToken = lastInputTokens > 0 && lastPromptChars > 0
                ? (double) lastPromptChars / lastInputTokens : CHARS_PER_TOKEN;
        return (int) Math.min(Integer.MAX_VALUE,
                contextWindowTokens * proactiveCompactionThreshold * charsPerToken);
    }

    /**
     * How many characters of history a compaction may keep.
     *
     * @param otherPromptChars characters of the prompt besides the history
     */
    public int historyBudgetChars(int otherPromptChars) {
        return (int) (thresholdChars() * COMPACTED_PROMPT_SHARE) - otherPromptChars;
    }

    /**
     * Warns at the start of a run when the part of the prompt that no compaction can shrink leaves
     * less room for the history than it takes up itself. Such a run is compacted in nearly every
     * round, and is rejected by the provider when that part alone does not fit.
     *
     * @param fixedPromptChars characters of the system prompt, the tool descriptions and the task
     */
    public void warnIfLittleRoomForHistory(String runLabel, int fixedPromptChars) {
        if (contextWindowTokens <= 0 || historyBudgetChars(fixedPromptChars) >= fixedPromptChars) {
            return;
        }
        log.warn("""
                {}: the system prompt, tool descriptions and first message take up about {} of the \
                {} tokens of the model's context window. The agent can keep little history and may \
                forget earlier steps, or the provider may reject the request. Use a model with a \
                larger context window if this happens.""",
                runLabel, estimateTokens(fixedPromptChars), contextWindowTokens);
    }

    public static long estimateTokens(int chars) {
        return Math.max(1L, (long) Math.ceil((double) chars / CHARS_PER_TOKEN));
    }
}
