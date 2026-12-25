-- ---------------------------------------------------------------------------------------------
-- Suggested changes and inline comments of agentic-review findings
--
-- A finding may carry an exact replacement for lines of the pull request head. The bot shows it in
-- the review comment and can post it as an inline suggestion that is applied with one click.
-- The suggestion columns are NULL for a finding without a suggestion; an empty suggestion_replacement
-- deletes the lines. inline_content is what the review posted on the finding's lines (SUGGESTION or
-- FINDING), NULL for nothing, so a re-review does not post the same comment again.
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_path VARCHAR(1024);
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_old_path VARCHAR(1024);
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_start_line INTEGER;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_end_line INTEGER;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_old_end_line INTEGER;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_original TEXT;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_replacement TEXT;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS inline_content VARCHAR(16);
