package org.remus.giteabot.workflowrun.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ToolUsageTest {

    @Test
    void sourcesAndToolsAreSortedByTimeSpentLongestFirst() {
        ToolUsage usage = ToolUsage.of(Stream.of(
                ok(1L, 10L, "built-in", "read_file", 5),
                ok(1L, 10L, "built-in", "search", 40),
                ok(1L, 11L, "jira", "get_issue", 300),
                ok(2L, 20L, "built-in", "read_file", 15)), 2);

        assertThat(usage.sources()).extracting(ToolUsage.SourceUsage::source).containsExactly("jira", "built-in");
        assertThat(usage.sources().getLast().tools()).extracting(ToolUsage.ToolStats::toolName)
                .containsExactly("search", "read_file");
        assertThat(usage.sources().getLast().isBuiltIn()).isTrue();
        assertThat(usage.calls()).isEqualTo(4);
        assertThat(usage.durationMs()).isEqualTo(360);
        assertThat(usage.timeShare(300)).isEqualTo(300.0 / 360);
    }

    @Test
    void toolStatsCountCallsRunsAndDurations() {
        ToolUsage usage = ToolUsage.of(Stream.of(
                ok(1L, 10L, "built-in", "read_file", 5),
                ok(1L, 11L, "built-in", "read_file", 20),
                ok(2L, 20L, "built-in", "read_file", 8)), 4);

        ToolUsage.ToolStats readFile = usage.sources().getFirst().tools().getFirst();
        assertThat(readFile.calls()).isEqualTo(3);
        assertThat(readFile.runs()).isEqualTo(2);
        assertThat(readFile.callsPerRun()).isEqualTo(1.5);
        assertThat(readFile.minMs()).isEqualTo(5);
        assertThat(readFile.avgMs()).isEqualTo(11);
        assertThat(readFile.maxMs()).isEqualTo(20);
        assertThat(readFile.slowestInteractionId()).isEqualTo(11L);
        assertThat(usage.runShare(readFile.runs())).isEqualTo(0.5);

        ToolUsage.SourceUsage builtIn = usage.sources().getFirst();
        assertThat(builtIn.minMs()).isEqualTo(5);
        assertThat(builtIn.maxMs()).isEqualTo(20);
        assertThat(builtIn.avgMs()).isEqualTo(11);
    }

    @Test
    void theEarliestRoundWinsATieForTheSlowestCall() {
        ToolUsage usage = ToolUsage.of(Stream.of(
                ok(1L, 30L, "built-in", "search", 50),
                ok(1L, 12L, "built-in", "search", 50),
                ok(1L, 40L, "built-in", "search", 10)), 1);

        assertThat(usage.sources().getFirst().tools().getFirst().slowestInteractionId()).isEqualTo(12L);
    }

    @Test
    void errorsAreGroupedByMessageMostFrequentFirstAndCapped() {
        List<ToolCallFact> facts = new ArrayList<>();
        facts.add(ok(1L, 1L, "jira", "get_issue", 10));
        // "timeout" three times, "not found" twice (latest in round 9), then five single messages.
        facts.add(failed(1L, 2L, "timeout"));
        facts.add(failed(1L, 3L, "timeout"));
        facts.add(failed(2L, 4L, "timeout"));
        facts.add(failed(2L, 5L, "not found"));
        facts.add(failed(2L, 9L, "not found"));
        facts.add(failed(3L, 6L, null));
        for (int i = 0; i < 4; i++) {
            facts.add(failed(3L, 10L + i, "error " + i));
        }

        ToolUsage.ToolStats getIssue = ToolUsage.of(facts.stream(), 3).sources().getFirst().tools().getFirst();

        assertThat(getIssue.calls()).isEqualTo(11);
        assertThat(getIssue.failed()).isEqualTo(10);
        assertThat(getIssue.failureRate()).isEqualTo(10.0 / 11);
        assertThat(getIssue.errors()).hasSize(ToolUsage.MAX_ERRORS_PER_TOOL);
        assertThat(getIssue.errors().get(0)).isEqualTo(new ToolUsage.ToolError("timeout", 3, 4L));
        assertThat(getIssue.errors().get(1)).isEqualTo(new ToolUsage.ToolError("not found", 2, 9L));
        // Single occurrences: the most recent first, so the message without text (round 6) is cut.
        assertThat(getIssue.errors().subList(2, 5)).extracting(ToolUsage.ToolError::message)
                .containsExactly("error 3", "error 2", "error 1");
        assertThat(getIssue.otherErrors()).isEqualTo(2);
    }

    @Test
    void aFailureWithoutMessageIsListedWithoutOne() {
        ToolUsage.ToolStats stats = ToolUsage.of(Stream.of(failed(1L, 7L, null)), 1)
                .sources().getFirst().tools().getFirst();

        assertThat(stats.errors()).containsExactly(new ToolUsage.ToolError(null, 1, 7L));
        assertThat(stats.otherErrors()).isZero();
    }

    @Test
    void withoutCallsTheUsageIsEmpty() {
        ToolUsage none = ToolUsage.of(Stream.empty(), 5);

        assertThat(none.isEmpty()).isTrue();
        assertThat(none.runs()).isEqualTo(5);
        assertThat(none.timeShare(0)).isNull();
    }

    private static ToolCallFact ok(long runId, long interactionId, String source, String tool, long durationMs) {
        return new ToolCallFact(runId, interactionId, source, tool, durationMs, true, null);
    }

    private static ToolCallFact failed(long runId, long interactionId, String message) {
        return new ToolCallFact(runId, interactionId, "jira", "get_issue", 10, false, message);
    }
}
