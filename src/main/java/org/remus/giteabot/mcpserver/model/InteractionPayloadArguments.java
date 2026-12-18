package org.remus.giteabot.mcpserver.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Arguments of {@code get_interaction_payload}: a window of one part of an interaction's raw
 * payload. The compact constructor fills in the defaults.
 */
public record InteractionPayloadArguments(
        @NotNull Long interactionId,
        @NotNull PayloadPart part,
        @Min(0) Integer offset,
        @Min(1) @Max(InteractionPayloadArguments.MAX_LIMIT) Integer limit) {

    public static final int DEFAULT_LIMIT = 20_000;
    public static final int MAX_LIMIT = 200_000;

    public InteractionPayloadArguments {
        offset = offset == null ? 0 : offset;
        limit = limit == null ? DEFAULT_LIMIT : limit;
    }
}
