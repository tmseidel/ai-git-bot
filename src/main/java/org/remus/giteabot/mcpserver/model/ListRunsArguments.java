package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.workflowrun.model.RunStatus;
import org.remus.giteabot.workflowrun.model.WorkflowRunFilter;
import org.springframework.data.domain.Sort;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Arguments of {@code list_workflow_runs}: the filters of the Workflow runs page. The compact
 * constructor fills in the defaults.
 */
public record ListRunsArguments(
        @JsonPropertyDescription("exact run id") Long runId,
        @JsonPropertyDescription("owner/name") String project,
        @JsonPropertyDescription("PR or issue number") Long number,
        @JsonPropertyDescription("workflow key, e.g. agentic-review") String type,
        @JsonPropertyDescription("bot id") Long bot,
        RunStatus state,
        @JsonPropertyDescription("only runs with round limit or truncated output") Boolean warnings,
        @JsonPropertyDescription("only runs with a failed AI call") Boolean failedCalls,
        @JsonPropertyDescription("started at/after, local date-time such as 2026-12-01T00:00") LocalDateTime from,
        @JsonPropertyDescription("started before, local date-time") LocalDateTime to,
        @JsonPropertyDescription("IANA zone for from/to, e.g. Europe/Berlin; default server zone") ZoneId tz,
        @Min(1) Integer page,
        @JsonPropertyDescription("larger sizes are lowered to the maximum") @Min(1) @Max(Paging.MAX_SIZE) Integer size,
        @JsonPropertyDescription("by start time") Sort.Direction dir) {

    public ListRunsArguments {
        warnings = warnings != null && warnings;
        failedCalls = failedCalls != null && failedCalls;
        page = Paging.page(page);
        size = Paging.size(size);
        dir = dir == null ? Sort.Direction.DESC : dir;
    }

    /** The filter of these arguments, read as the Workflow runs page reads its form. */
    public WorkflowRunFilter toFilter() {
        ZoneId zone = tz == null ? ZoneId.systemDefault() : tz;
        return new WorkflowRunFilter(runId, TextSupport.blankToNull(project), number, TextSupport.blankToNull(type),
                bot, state, warnings, failedCalls, instantOf(from, zone), instantOf(to, zone));
    }

    private static Instant instantOf(LocalDateTime value, ZoneId zone) {
        return value == null ? null : value.atZone(zone).toInstant();
    }
}
