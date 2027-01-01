-- ---------------------------------------------------------------------------------------------
-- Suggested changes and inline comments of agentic-review findings
--
-- A finding may carry an exact replacement for lines of the pull request head. The bot shows it in
-- the review comment and can post the finding on its lines, where the change is applied with one click.
-- The suggestion columns are NULL for a finding without a suggestion; an empty suggestion_replacement
-- deletes the lines. posted_inline tells whether the review posted the finding on its lines, so a
-- re-review does not post it again.
-- first_reference is the reference a finding keeps when a re-review carries it over, such as O41-F2. It
-- is NULL for a new finding and for findings stored before this column existed: those keep their own.
-- The indexes serve finding the versions of a finding and the feedback on it.
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_path VARCHAR(1024);
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_start_line INTEGER;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_end_line INTEGER;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_original TEXT;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS suggestion_replacement TEXT;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS posted_inline BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS first_reference VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_review_findings_origin ON review_findings (origin_finding_id);
CREATE INDEX IF NOT EXISTS idx_workflow_feedback_target ON workflow_feedback (target_reference);
