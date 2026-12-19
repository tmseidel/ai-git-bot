package org.remus.giteabot.mcpserver.model;

import jakarta.validation.constraints.NotNull;

/** Arguments of {@code get_workflow_run}. */
public record RunArguments(@NotNull Long runId) {
}
