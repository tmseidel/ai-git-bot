-- ---------------------------------------------------------------------------------------------
-- Fallback AI integration when the provider reports exhausted credit (#767)
--
--   * ai_integrations.fallback_integration_id: the integration that repeats a call this one's
--     provider refused for lack of credit. NULL (no fallback) for existing rows, so nothing
--     changes until an operator picks one. Deleting the fallback clears the reference.
--
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

ALTER TABLE ai_integrations ADD COLUMN IF NOT EXISTS fallback_integration_id BIGINT;

ALTER TABLE ai_integrations
    ADD CONSTRAINT IF NOT EXISTS fk_ai_integrations_fallback
    FOREIGN KEY (fallback_integration_id) REFERENCES ai_integrations(id) ON DELETE SET NULL;
