package org.remus.giteabot.aiusage.model;

import org.remus.giteabot.aiusage.entity.AiInteraction;
import org.remus.giteabot.workflowrun.model.OutputSpeed;
import org.remus.giteabot.workflowrun.model.RunStatus;

import java.time.Instant;

/**
 * An {@link AiInteraction} without its raw payloads and stack trace, which can be large; the
 * details modal loads those per interaction.
 */
public record InteractionRow(
        Long id,
        Long runId,
        int roundNumber,
        int attempt,
        String aiIntegrationName,
        RunStatus status,
        Instant startedAt,
        Long durationMs,
        String stopReason,
        long inputTokens,
        long outputTokens,
        long cacheCreationInputTokens,
        long cacheReadInputTokens,
        String errorMessage) {

    /**
     * The estimated output tokens per second ({@link OutputSpeed}) of a successful request;
     * {@code null} while it runs, when it failed, or when nothing was measured.
     */
    public Double outputTokensPerSecond() {
        return status == RunStatus.SUCCEEDED && durationMs != null
                ? OutputSpeed.tokensPerSecond(outputTokens, durationMs) : null;
    }
}
