package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.workflowrun.model.RunStatus;

import java.time.Instant;
import java.util.List;

/** One AI request of a run (a round's attempt) with the tool calls of its response; no bodies. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InteractionSummary(Long id,
                                 int round,
                                 int attempt,
                                 String integration,
                                 RunStatus status,
                                 Instant started,
                                 Long modelMs,
                                 String stopReason,
                                 long inputTokens,
                                 long outputTokens,
                                 long cacheWriteTokens,
                                 long cacheReadTokens,
                                 String error,
                                 List<ToolCallSummary> toolCalls) {

    /** The interaction with {@code toolCalls}; an interaction without calls leaves the list out. */
    public static InteractionSummary of(InteractionRow interaction, List<ToolCallSummary> toolCalls) {
        return new InteractionSummary(interaction.id(), interaction.roundNumber(), interaction.attempt(),
                interaction.aiIntegrationName(), interaction.status(), interaction.startedAt(),
                interaction.durationMs(), interaction.stopReason(), interaction.inputTokens(),
                interaction.outputTokens(), interaction.cacheCreationInputTokens(),
                interaction.cacheReadInputTokens(), RunSummary.summary(interaction.errorMessage()),
                toolCalls.isEmpty() ? null : List.copyOf(toolCalls));
    }
}
