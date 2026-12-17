package org.remus.giteabot.mcpserver.model;

import java.time.Instant;

/**
 * What the MCP server block of the General application settings shows.
 *
 * @param enabled             whether the server answers
 * @param tokenCreatedAt      when the signed-in admin's token was generated, or {@code null} without one
 * @param rawPayloadsEnabled  whether raw AI payloads are captured ({@code ai-usage.raw-payloads-enabled})
 * @param maxRawPayloadLength where captured payloads are cut ({@code ai-usage.max-raw-payload-length}),
 *                            0 for no limit
 */
public record McpServerStatus(boolean enabled,
                              Instant tokenCreatedAt,
                              boolean rawPayloadsEnabled,
                              int maxRawPayloadLength) {

    public boolean hasToken() {
        return tokenCreatedAt != null;
    }
}
