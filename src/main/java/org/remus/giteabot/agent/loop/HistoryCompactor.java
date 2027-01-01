package org.remus.giteabot.agent.loop;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tool-pair-aware sliding window for in-memory agent history.
 *
 * <p>A "compaction unit" is either:</p>
 * <ul>
 *     <li>A single user or assistant message (no tool calls), or</li>
 *     <li>An assistant message with {@code tool_calls} + all subsequent tool-role
 *     messages that reference those calls.</li>
 * </ul>
 *
 * <p>Units are kept or dropped atomically. When the total character count exceeds
 * the budget, older units are replaced with a single summary message.</p>
 *
 * <p>This prevents the in-memory history from growing unbounded during a single
 * {@link AgentLoop#run AgentLoop.run()} execution — the most impactful defense
 * against "prompt too long" crashes mid-run.</p>
 */
@Slf4j
public final class HistoryCompactor {

    private static final String COMPACTED_SUMMARY =
            "[Earlier conversation compacted to fit context window. "
            + "Previous tool results are no longer available in history but their effects persist. "
            + "You can re-read files or re-run tools if needed.]";

    private static final String AGGRESSIVE_SUMMARY =
            "[Context was aggressively compacted due to provider prompt-length limits. "
            + "Only the most recent exchanges remain.]";

    private final int maxChars;
    private final int keepLastN;

    /**
     * @param maxChars  character budget for the entire history list
     * @param keepLastN minimum number of compaction units to always keep,
     *                  even if they exceed the character budget
     */
    public HistoryCompactor(int maxChars, int keepLastN) {
        this.maxChars = maxChars;
        this.keepLastN = Math.max(2, keepLastN);
    }

    /**
     * Compacts history in-place using the standard budget.
     *
     * @param history the mutable history list (modified in-place)
     * @return the number of characters freed, or 0 if no compaction occurred
     */
    public int compact(List<AiMessage> history) {
        return compact(history, maxChars);
    }

    /**
     * Compacts history in-place to a smaller budget than the configured one, for a model whose
     * context window holds less.
     *
     * @param history     the mutable history list (modified in-place)
     * @param budgetChars character budget for this call; the configured budget stays the upper limit
     * @return the number of characters freed, or 0 if no compaction occurred
     */
    public int compact(List<AiMessage> history, int budgetChars) {
        return doCompact(history, COMPACTED_SUMMARY, keepLastN, Math.min(maxChars, budgetChars));
    }

    /**
     * Compacts history in-place to what the model's context window has room for, leaving room for
     * the task when {@link #restoreTask} has to put it back.
     *
     * @param otherPromptChars characters of the prompt besides the history
     * @return the number of characters freed, or 0 if no compaction occurred
     */
    public int compactToWindow(List<AiMessage> history, String currentMessage, AiMessage taskMessage,
                               int otherPromptChars, TokenUsageTracker tokenTracker) {
        String task = taskMessage.getContent();
        int taskChars = carries(currentMessage, task) ? 0 : task.length();
        return compact(history, tokenTracker.historyBudgetChars(otherPromptChars + taskChars));
    }

    /**
     * Aggressively compacts history, keeping only the last 2 units whatever the budget is.
     * Used as a last resort when the provider rejects a request due to
     * prompt length: the budget did not prevent that, so it cannot decide what still fits.
     *
     * @param history the mutable history list (modified in-place)
     * @return the number of characters freed, or 0 if no compaction occurred
     */
    public int compactAggressively(List<AiMessage> history) {
        return doCompact(history, AGGRESSIVE_SUMMARY, 2, 0);
    }

    private int doCompact(List<AiMessage> history, String summaryText, int minKeepUnits,
                          int budgetChars) {
        if (history == null || history.isEmpty()) {
            return 0;
        }

        int totalChars = historyChars(history);

        if (totalChars <= budgetChars && history.size() <= keepLastN * 3) {
            return 0;
        }

        // Group messages into compaction units
        List<CompactionUnit> units = groupIntoUnits(history);

        if (units.size() <= minKeepUnits) {
            return 0;
        }

        // Walk from the end, keeping units until we hit the budget or minKeepUnits
        int keptChars = 0;
        int keptUnits = 0;
        int cutIndex = units.size(); // index of first unit to drop

        for (int i = units.size() - 1; i >= 0; i--) {
            CompactionUnit unit = units.get(i);
            int unitChars = unit.totalChars();

            if (keptUnits >= minKeepUnits && keptChars + unitChars > budgetChars) {
                break;
            }
            keptChars += unitChars;
            keptUnits++;
            cutIndex = i;
        }

        if (cutIndex == 0) {
            // Nothing to drop
            return 0;
        }

        // Calculate how many chars we're freeing
        int droppedChars = 0;
        for (int i = 0; i < cutIndex; i++) {
            droppedChars += units.get(i).totalChars();
        }

        // Build the new history: summary + kept units
        List<AiMessage> newHistory = new ArrayList<>();
        newHistory.add(AiMessage.builder()
                .role("user")
                .content(summaryText)
                .build());

        for (int i = cutIndex; i < units.size(); i++) {
            newHistory.addAll(units.get(i).messages());
        }

        log.debug("HistoryCompactor: dropped {} units ({} chars), kept {} units ({} chars)",
                cutIndex, droppedChars, units.size() - cutIndex, keptChars);

        // Replace history contents in-place
        history.clear();
        history.addAll(newHistory);

        return droppedChars;
    }

    /**
     * Groups messages into compaction units. An assistant message with tool_calls
     * and all subsequent tool messages that reference those calls form one unit.
     */
    static List<CompactionUnit> groupIntoUnits(List<AiMessage> messages) {
        List<CompactionUnit> units = new ArrayList<>();
        int i = 0;

        while (i < messages.size()) {
            AiMessage msg = messages.get(i);

            if ("assistant".equals(msg.getRole()) && msg.getToolCalls() != null
                    && !msg.getToolCalls().isEmpty()) {
                // Start of an assistant+tool group
                List<AiMessage> group = new ArrayList<>();
                group.add(msg);

                // Collect the tool call IDs this assistant message emitted
                Set<String> expectedIds = msg.getToolCalls().stream()
                        .map(ToolCall::id)
                        .collect(Collectors.toSet());

                // Consume subsequent tool messages that match
                int j = i + 1;
                while (j < messages.size()) {
                    AiMessage next = messages.get(j);
                    if ("tool".equals(next.getRole()) && next.getToolCallId() != null
                            && expectedIds.contains(next.getToolCallId())) {
                        group.add(next);
                        j++;
                    } else {
                        break;
                    }
                }

                units.add(new CompactionUnit(group));
                i = j;
            } else {
                // Single message unit (user, assistant without tools, or orphan tool)
                units.add(new CompactionUnit(List.of(msg)));
                i++;
            }
        }

        return units;
    }

    /**
     * Shortens the long messages the model has already read, in-place. Leaves everything after the
     * last assistant message alone: those tool results are still to be read.
     *
     * @param complete messages that stay complete; {@code null} entries are ignored
     */
    public static void shortenReadMessages(List<AiMessage> history, int maxChars, AiMessage... complete) {
        int lastAssistant = history.size() - 1;
        while (lastAssistant >= 0 && !"assistant".equals(history.get(lastAssistant).getRole())) {
            lastAssistant--;
        }
        shortenMessages(history.subList(0, lastAssistant + 1), maxChars, complete);
    }

    /**
     * Shortens every message to the model that is longer than {@code maxChars}, in-place. Without
     * native tool calling, a round's tool results are one user message, so user messages count too.
     */
    static void shortenMessages(List<AiMessage> messages, int maxChars, AiMessage... complete) {
        for (AiMessage message : messages) {
            if (!"assistant".equals(message.getRole())) {
                message.setContent(shorten(message.getContent(), maxChars, complete));
                message.setToolResult(AgentSessionService.truncateToolResult(message.getToolResult(), maxChars));
            }
        }
    }

    /** Shortens a message's text, unless it carries one of the messages that stay complete. */
    static String shorten(String text, int maxChars, AiMessage... complete) {
        for (AiMessage message : complete) {
            if (message != null && carries(text, message.getContent())) {
                return text;
            }
        }
        return AgentSessionService.truncateToolResult(text, maxChars);
    }

    /**
     * Puts the message that states the run's task back at the start of the history when no message
     * of this request carries it any more, because compaction dropped it. Checking the request as a
     * whole (history and the pending user message) is what keeps it to one copy. The restored copy
     * is never written to a persisted session.
     */
    public static void restoreTask(List<AiMessage> history, String currentMessage, AiMessage taskMessage) {
        String task = taskMessage.getContent();
        if (carries(currentMessage, task)
                || history.stream().anyMatch(message -> carries(message.getContent(), task))) {
            return;
        }
        history.addFirst(taskMessage);
    }

    private static boolean carries(String text, String task) {
        return text != null && text.contains(task);
    }

    /** Sums visible content, tool results, tool call arguments and opaque reasoning for all history messages. */
    private static int historyChars(List<AiMessage> history) {
        return history.stream()
                .mapToInt(HistoryCompactor::messageChars)
                .sum();
    }

    /** Rough character count for native tool descriptors sent with every API call. */
    private static int toolDescriptorChars(List<ToolDescriptor> tools) {
        return tools.stream()
                .mapToInt(t -> (t.name() == null ? 0 : t.name().length())
                        + (t.description() == null ? 0 : t.description().length())
                        + (t.jsonSchema() == null ? 0 : t.jsonSchema().toString().length()))
                .sum();
    }

    /** Total character count of the full prompt: history + system + user message + tools. */
    public static int promptChars(List<AiMessage> history, String systemPrompt,
                                  String currentMessage, List<ToolDescriptor> tools) {
        return historyChars(history)
                + (systemPrompt != null ? systemPrompt.length() : 0)
                + (currentMessage != null ? currentMessage.length() : 0)
                + toolDescriptorChars(tools);
    }

    static int messageChars(AiMessage msg) {
        int total = 0;
        if (msg.getContent() != null) total += msg.getContent().length();
        if (msg.getToolResult() != null) total += msg.getToolResult().length();
        if (msg.getToolCalls() != null) {
            for (ToolCall call : msg.getToolCalls()) {
                if (call.args() != null) total += call.args().toString().length();
            }
        }
        // Opaque reasoning blobs also consume context; counting their serialized size is conservative.
        // Recompute per estimate because messages/blobs are mutable; a cached size could become stale.
        if (msg.getReasoningDetails() != null) total += msg.getReasoningDetails().toString().length();
        return total;
    }

    /**
     * A compaction unit: either a single message or an assistant+tool group
     * that must be kept or dropped atomically.
     */
    record CompactionUnit(List<AiMessage> messages) {
        CompactionUnit {
            messages = List.copyOf(messages);
        }

        int totalChars() {
            return messages.stream().mapToInt(HistoryCompactor::messageChars).sum();
        }
    }
}
