-- ---------------------------------------------------------------------------------------------
-- Structured JSON output for OpenAI-compatible integrations (#440)
--
--   * ai_integrations.structured_output_enabled: send response_format json_object on calls that
--     expect the agents' legacy JSON contract. Off for existing rows, so nothing changes until an
--     operator enables it.
--
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

ALTER TABLE ai_integrations ADD COLUMN IF NOT EXISTS structured_output_enabled BOOLEAN DEFAULT FALSE NOT NULL;
