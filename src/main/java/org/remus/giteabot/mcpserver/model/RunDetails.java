package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.util.List;

/**
 * Result of {@code get_workflow_run}: the run's row, whether raw payloads are captured, and its AI
 * interactions in round and attempt order.
 */
public record RunDetails(@JsonUnwrapped RunSummary run, boolean rawPayloads, List<InteractionSummary> interactions) {
}
