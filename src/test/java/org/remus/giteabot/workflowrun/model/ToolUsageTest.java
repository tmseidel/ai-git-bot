package org.remus.giteabot.workflowrun.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ToolUsageTest {

    @Test
    void sourcesAndToolsAreSortedByTimeSpentLongestFirst() {
        ToolUsage usage = ToolUsage.of(List.of(
                group("built-in", "read_file", 2, 0, 20, 5, 15, 2),
                group("built-in", "search", 1, 0, 40, 40, 40, 1),
                group("jira", "get_issue", 1, 0, 300, 300, 300, 1)), List.of(), Stream.empty(), 2);

        assertThat(usage.sources()).extracting(ToolUsage.SourceUsage::source).containsExactly("jira", "built-in");
        assertThat(usage.sources().getLast().tools()).extracting(ToolUsage.ToolStats::toolName)
                .containsExactly("search", "read_file");
        assertThat(usage.sources().getLast().isBuiltIn()).isTrue();
        assertThat(usage.calls()).isEqualTo(4);
        assertThat(usage.durationMs()).isEqualTo(360);
        assertThat(usage.timeShare(300)).isEqualTo(300.0 / 360);
    }

    @Test
    void toolStatsCarryTheAggregatesAndTheSlowestRound() {
        ToolUsage usage = ToolUsage.of(List.of(group("built-in", "read_file", 3, 0, 33, 5, 20, 2)),
                List.of(new ToolUsage.SlowestCall("built-in", "read_file", 11L)), Stream.empty(), 4);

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
    void theFirstErrorMessagesOfEachToolAreListedAndTheRestCounted() {
        List<ToolUsage.ErrorGroup> errors = new ArrayList<>();
        errors.add(error("get_issue", "timeout", 3, 4L));
        errors.add(error("get_issue", "not found", 2, 9L));
        for (int i = 3; i >= 0; i--) {
            errors.add(error("get_issue", "error " + i, 1, 10L + i));
        }
        errors.add(error("get_issue", null, 1, 6L));
        errors.add(error("search", "bad query", 1, 7L));

        ToolUsage usage = ToolUsage.of(List.of(
                group("jira", "get_issue", 11, 10, 110, 10, 10, 3),
                group("jira", "search", 1, 1, 10, 10, 10, 1)), List.of(), errors.stream(), 3);

        ToolUsage.ToolStats getIssue = usage.sources().getFirst().tools().getFirst();
        assertThat(getIssue.failureRate()).isEqualTo(10.0 / 11);
        assertThat(getIssue.errors()).hasSize(ToolUsage.MAX_ERRORS_PER_TOOL);
        assertThat(getIssue.errors().get(0)).isEqualTo(new ToolUsage.ToolError("timeout", 3, 4L));
        assertThat(getIssue.errors().subList(1, 5)).extracting(ToolUsage.ToolError::message)
                .containsExactly("not found", "error 3", "error 2", "error 1");
        assertThat(getIssue.otherErrors()).isEqualTo(2);
        ToolUsage.ToolStats search = usage.sources().getFirst().tools().getLast();
        assertThat(search.errors()).containsExactly(new ToolUsage.ToolError("bad query", 1, 7L));
        assertThat(search.otherErrors()).isZero();
    }

    @Test
    void withoutCallsTheUsageIsEmpty() {
        ToolUsage none = ToolUsage.none(5);

        assertThat(none.isEmpty()).isTrue();
        assertThat(none.runs()).isEqualTo(5);
        assertThat(none.timeShare(0)).isNull();
    }

    private static ToolUsage.CallGroup group(String source, String tool, long calls, long failed, long durationMs,
                                             long minMs, long maxMs, long runs) {
        return new ToolUsage.CallGroup(source, tool, calls, failed, durationMs, minMs, maxMs, runs);
    }

    private static ToolUsage.ErrorGroup error(String tool, String message, long count, long latestInteractionId) {
        return new ToolUsage.ErrorGroup("jira", tool, message, count, latestInteractionId);
    }
}
