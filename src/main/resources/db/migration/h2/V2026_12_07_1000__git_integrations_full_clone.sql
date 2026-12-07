-- V2026_12_07_1000: Opt-in full-history clones per Git integration (#667).
-- Default false keeps the shallow --depth 1 clone for existing integrations.
ALTER TABLE git_integrations ADD COLUMN IF NOT EXISTS full_clone BOOLEAN NOT NULL DEFAULT FALSE;
