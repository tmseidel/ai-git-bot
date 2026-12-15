package org.remus.giteabot.workflowrun.model;

import org.remus.giteabot.ai.ToolCallAudit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Tool calls aggregated by source (an MCP server, or the bot's built-in tools) and tool: how often
 * each tool ran, how often it failed with which errors, and how long it took. Assembled
 * ({@link #of}) from what the database aggregates per tool: its totals ({@link CallGroup}), the
 * round of its slowest call ({@link SlowestCall}) and its error messages ({@link ErrorGroup}).
 *
 * <p>Sources and tools are sorted by the time spent in them, longest first.</p>
 *
 * @param sources the sources with their tools
 * @param runs    the runs the calls were taken from, including those without any call; the
 *                denominator of {@link #runShare}
 */
public record ToolUsage(List<SourceUsage> sources, long runs) {

    /** Error messages listed per tool; the rest are only counted ({@link ToolStats#otherErrors}). */
    public static final int MAX_ERRORS_PER_TOOL = 5;

    private static final Comparator<ToolStats> LONGEST_TOOL_FIRST =
            Comparator.comparingLong(ToolStats::durationMs).reversed()
                    .thenComparing(ToolStats::toolName);

    private static final Comparator<SourceUsage> LONGEST_SOURCE_FIRST =
            Comparator.comparingLong(SourceUsage::durationMs).reversed()
                    .thenComparing(SourceUsage::source);

    /**
     * The usage of {@code runs} runs from the aggregates of their tool calls.
     *
     * @param errors each tool's error messages, most frequent first; only the first
     *               {@link #MAX_ERRORS_PER_TOOL} of a tool are kept, the rest are counted
     */
    public static ToolUsage of(List<CallGroup> groups, List<SlowestCall> slowest, Stream<ErrorGroup> errors,
                               long runs) {
        Map<ToolKey, Long> slowestByTool = slowest.stream()
                .collect(Collectors.toMap(call -> new ToolKey(call.source(), call.toolName()),
                        SlowestCall::interactionId));
        Map<ToolKey, ErrorTally> errorsByTool = new HashMap<>();
        errors.forEach(error -> errorsByTool
                .computeIfAbsent(new ToolKey(error.source(), error.toolName()), tool -> new ErrorTally())
                .add(error));
        Map<String, List<ToolStats>> bySource = new HashMap<>();
        for (CallGroup group : groups) {
            ToolKey key = new ToolKey(group.source(), group.toolName());
            ErrorTally tally = errorsByTool.getOrDefault(key, new ErrorTally());
            bySource.computeIfAbsent(group.source(), source -> new ArrayList<>()).add(new ToolStats(
                    group.toolName(), group.calls(), group.failed(), group.durationMs(), group.minMs(),
                    group.maxMs(), slowestByTool.getOrDefault(key, 0L), group.runs(),
                    List.copyOf(tally.listed), tally.others));
        }
        List<SourceUsage> sources = new ArrayList<>(bySource.size());
        bySource.forEach((source, tools) -> {
            tools.sort(LONGEST_TOOL_FIRST);
            sources.add(new SourceUsage(source, List.copyOf(tools)));
        });
        sources.sort(LONGEST_SOURCE_FIRST);
        return new ToolUsage(List.copyOf(sources), runs);
    }

    /** The usage of {@code runs} runs without any tool call. */
    public static ToolUsage none(long runs) {
        return new ToolUsage(List.of(), runs);
    }

    public boolean isEmpty() {
        return sources.isEmpty();
    }

    public long calls() {
        return sources.stream().mapToLong(SourceUsage::calls).sum();
    }

    public long failed() {
        return sources.stream().mapToLong(SourceUsage::failed).sum();
    }

    public long durationMs() {
        return sources.stream().mapToLong(SourceUsage::durationMs).sum();
    }

    /** Share of the time of all calls spent in {@code durationMs}; {@code null} when all calls took 0 ms. */
    public Double timeShare(long durationMs) {
        long total = durationMs();
        return total > 0 ? (double) durationMs / total : null;
    }

    /** Share of the runs that called a tool {@code runsWithCalls} times; asked only for a tool that ran. */
    public double runShare(long runsWithCalls) {
        return (double) runsWithCalls / runs;
    }

    /**
     * The tools of one source.
     *
     * @param source MCP server name, or {@link ToolCallAudit#BUILT_IN}
     */
    public record SourceUsage(String source, List<ToolStats> tools) {

        public boolean isBuiltIn() {
            return ToolCallAudit.BUILT_IN.equals(source);
        }

        public long calls() {
            return tools.stream().mapToLong(ToolStats::calls).sum();
        }

        public long failed() {
            return tools.stream().mapToLong(ToolStats::failed).sum();
        }

        public long durationMs() {
            return tools.stream().mapToLong(ToolStats::durationMs).sum();
        }

        public long minMs() {
            return tools.stream().mapToLong(ToolStats::minMs).min().orElseThrow();
        }

        public long maxMs() {
            return tools.stream().mapToLong(ToolStats::maxMs).max().orElseThrow();
        }

        public long avgMs() {
            return Math.round((double) durationMs() / calls());
        }

        public double failureRate() {
            return (double) failed() / calls();
        }
    }

    /**
     * One tool of one source.
     *
     * @param durationMs           the time of all its calls
     * @param slowestInteractionId the round of its slowest call (the earliest one on a tie)
     * @param runs                 the runs that called it
     * @param errors               its most frequent error messages, most frequent first
     * @param otherErrors          how many further distinct error messages are not listed
     */
    public record ToolStats(String toolName,
                            long calls,
                            long failed,
                            long durationMs,
                            long minMs,
                            long maxMs,
                            long slowestInteractionId,
                            long runs,
                            List<ToolError> errors,
                            int otherErrors) {

        public long avgMs() {
            return Math.round((double) durationMs / calls);
        }

        public double failureRate() {
            return (double) failed / calls;
        }

        /** Calls per run that called the tool, to one decimal. */
        public double callsPerRun() {
            return Math.round(10.0 * calls / runs) / 10.0;
        }
    }

    /**
     * One error message of a tool.
     *
     * @param message             the message, or {@code null} for failures that reported none
     * @param latestInteractionId the round of its most recent occurrence
     */
    public record ToolError(String message, long count, long latestInteractionId) {
    }

    /**
     * The calls of one tool, aggregated.
     *
     * @param failed     how many of them failed
     * @param durationMs the time of all of them
     * @param runs       the distinct runs that called the tool
     */
    public record CallGroup(String source, String toolName, Long calls, Long failed, Long durationMs, Long minMs,
                            Long maxMs, Long runs) {
    }

    /** The round of a tool's slowest call. */
    public record SlowestCall(String source, String toolName, Long interactionId) {
    }

    /**
     * The failed calls of one tool with one error message.
     *
     * @param message             the message, or {@code null} for failures that reported none
     * @param latestInteractionId the round of its most recent occurrence
     */
    public record ErrorGroup(String source, String toolName, String message, Long count, Long latestInteractionId) {
    }

    private record ToolKey(String source, String toolName) {
    }

    /** The error messages of one tool as they arrive, most frequent first: the first few are kept. */
    private static final class ErrorTally {

        private final List<ToolError> listed = new ArrayList<>(MAX_ERRORS_PER_TOOL);
        private int others;

        void add(ErrorGroup error) {
            if (listed.size() < MAX_ERRORS_PER_TOOL) {
                listed.add(new ToolError(error.message(), error.count(), error.latestInteractionId()));
            } else {
                others++;
            }
        }
    }
}
