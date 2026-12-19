package org.remus.giteabot.mcpserver.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * The MCP server access token of one admin. The token itself is shown once when it is generated;
 * only its SHA-256 hash is stored, so it can be checked but never read back.
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "mcp_access_tokens")
public class McpAccessToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The admin the token identifies: the login name of the account that generated it. */
    @Column(nullable = false, unique = true, length = 255)
    private String owner;

    /** Hex SHA-256 of the token. */
    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
