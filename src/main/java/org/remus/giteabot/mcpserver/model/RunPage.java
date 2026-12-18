package org.remus.giteabot.mcpserver.model;

import java.util.List;

/** Result of {@code list_workflow_runs}: one page of runs. */
public record RunPage(int page, int size, int totalPages, long totalRuns, List<RunSummary> runs) {
}
