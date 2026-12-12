package org.remus.giteabot.workflowrun.model;

import org.remus.giteabot.ai.ToolCallAudit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Tool calls aggregated by source (an MCP server, or the bot's built-in tools) and tool: how often
 * each tool ran, how often it failed with which errors, and how long it took. Built in one pass over
 * the calls ({@link #of}), since min, max, the slowest call and the error messages are needed
 * together and the database cannot give them in one grouped query.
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

    /** All {@code facts} together, taken from {@code runs} runs. */
    public static ToolUsage of(Stream<ToolCallFact> facts, long runs) {
        Map<String, Map<String, ToolAccumulator>> bySource = new HashMap<>();
        facts.forEach(fact -> bySource.computeIfAbsent(fact.source(), source -> new HashMap<>())
                .computeIfAbsent(fact.toolName(), tool -> new ToolAccumulator())
                .add(fact));
        List<SourceUsage> sources = new ArrayList<>(bySource.size());
        bySource.forEach((source, tools) -> {
            List<ToolStats> stats = new ArrayList<>(tools.size());
            tools.forEach((tool, accumulator) -> stats.add(accumulator.toStats(tool)));
            stats.sort(LONGEST_TOOL_FIRST);
            sources.add(new SourceUsage(source, List.copyOf(stats)));
        });
        sources.sort(LONGEST_SOURCE_FIRST);
        return new ToolUsage(List.copyOf(sources), runs);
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

    /** Collects the calls of one tool; created by its first call. */
    private static final class ToolAccumulator {

        private long calls;
        private long failed;
        private long durationMs;
        private long minMs = Long.MAX_VALUE;
        private long maxMs = -1;
        private long slowestInteractionId;
        private final Set<Long> runIds = new HashSet<>();
        private final Map<String, ToolError> errors = new HashMap<>();

        void add(ToolCallFact fact) {
            long duration = fact.durationMs();
            calls++;
            durationMs += duration;
            minMs = Math.min(minMs, duration);
            if (duration > maxMs || duration == maxMs && fact.interactionId() < slowestInteractionId) {
                maxMs = duration;
                slowestInteractionId = fact.interactionId();
            }
            runIds.add(fact.runId());
            if (!fact.success()) {
                failed++;
                errors.merge(fact.errorMessage(), new ToolError(fact.errorMessage(), 1, fact.interactionId()),
                        (seen, next) -> new ToolError(seen.message(), seen.count() + 1,
                                Math.max(seen.latestInteractionId(), next.latestInteractionId())));
            }
        }

        ToolStats toStats(String tool) {
            List<ToolError> sorted = errors.values().stream()
                    .sorted(Comparator.comparingLong(ToolError::count).reversed()
                            .thenComparing(Comparator.comparingLong(ToolError::latestInteractionId).reversed()))
                    .toList();
            List<ToolError> listed = sorted.subList(0, Math.min(MAX_ERRORS_PER_TOOL, sorted.size()));
            return new ToolStats(tool, calls, failed, durationMs, minMs, maxMs, slowestInteractionId,
                    runIds.size(), listed, sorted.size() - listed.size());
        }
    }
}
