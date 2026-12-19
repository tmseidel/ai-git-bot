-- ---------------------------------------------------------------------------------------------
-- Read-only MCP server for workflow-run usage data (#742)
--
--   * mcp_server_settings: one row, whether the server answers at /mcp. No row means off.
--   * mcp_access_tokens: one access token per admin, stored as its SHA-256 hash only; the token
--     itself is shown once when it is generated.
--
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS mcp_server_settings (
    id         BIGINT       NOT NULL PRIMARY KEY,
    enabled    BOOLEAN      DEFAULT FALSE NOT NULL,
    updated_by VARCHAR(255),
    updated_at TIMESTAMP    NOT NULL
);

CREATE TABLE IF NOT EXISTS mcp_access_tokens (
    id         BIGSERIAL PRIMARY KEY,
    owner      VARCHAR(255) NOT NULL,
    token_hash VARCHAR(64)  NOT NULL,
    created_at TIMESTAMP    NOT NULL,
    CONSTRAINT uk_mcp_access_tokens_owner UNIQUE (owner),
    CONSTRAINT uk_mcp_access_tokens_token_hash UNIQUE (token_hash)
);
