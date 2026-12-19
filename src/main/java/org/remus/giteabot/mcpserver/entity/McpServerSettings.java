package org.remus.giteabot.mcpserver.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.Instant;

/**
 * Whether the read-only MCP server for workflow-run usage data answers at {@code /mcp}. One row,
 * switched in the General application settings on the System settings page; off until an admin
 * enables it.
 */
@Data
@Entity
@Table(name = "mcp_server_settings")
public class McpServerSettings {

    /** The single row's id. */
    public static final long SINGLETON_ID = 1L;

    @Id
    private Long id = SINGLETON_ID;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.EPOCH;
}
