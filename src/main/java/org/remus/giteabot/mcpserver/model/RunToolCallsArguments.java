package org.remus.giteabot.mcpserver.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Arguments of {@code list_run_tool_calls}: one page of a run's tool calls, and the window of each
 * call's arguments to return. The compact constructor fills in the defaults.
 */
public record RunToolCallsArguments(@NotNull Long runId,
                                    @Min(1) Integer page,
                                    @Min(1) @Max(Paging.MAX_SIZE) Integer size,
                                    @Min(0) Integer argumentsOffset,
                                    @Min(0) @Max(RunToolCallsArguments.MAX_ARGUMENTS_LIMIT) Integer argumentsLimit) {

    public static final int DEFAULT_ARGUMENTS_LIMIT = 2_000;
    /** Arguments are stored up to this length, so a larger window would not return more. */
    public static final int MAX_ARGUMENTS_LIMIT = 65_535;

    public RunToolCallsArguments {
        page = Paging.page(page);
        size = Paging.size(size);
        argumentsOffset = argumentsOffset == null ? 0 : argumentsOffset;
        argumentsLimit = argumentsLimit == null ? DEFAULT_ARGUMENTS_LIMIT : argumentsLimit;
    }
}
