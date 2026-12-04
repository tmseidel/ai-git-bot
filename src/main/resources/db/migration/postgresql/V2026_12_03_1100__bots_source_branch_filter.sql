-- V2026_12_03_1100: Add the per-bot source-branch allowlist for PR-workflow triggering (#652).
-- Same semantics as branch_filter (V49), but matched against the PR's source (head) branch.
-- Empty (the default) or '*' allows every branch, so existing bots keep their current behaviour.
ALTER TABLE bots ADD COLUMN IF NOT EXISTS source_branch_filter VARCHAR(1000) NOT NULL DEFAULT '';
