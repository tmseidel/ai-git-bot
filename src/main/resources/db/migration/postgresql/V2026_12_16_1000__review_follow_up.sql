-- ---------------------------------------------------------------------------------------------
-- Follow-up agentic reviews
--
-- A review of a pull request that already has a finalized review of the same bot is a follow-up:
-- it accounts for every finding of that previous review — carried over as a finding that
-- continues it, or resolved with a reason — and reports new findings only in code changed since
-- the previous review (blockers anywhere).
--   * review_records.follow_up_of_review_id: the previous review a follow-up accounts for.
--   * review_findings.continues_finding_id: the previous review's finding a finding carries over,
--     as the agent declared it.
--   * review_finding_resolutions: previous findings a follow-up declared resolved, with the reason.
-- Idempotent: every statement can be re-applied.
-- ---------------------------------------------------------------------------------------------

ALTER TABLE review_records ADD COLUMN IF NOT EXISTS follow_up_of_review_id BIGINT;

ALTER TABLE review_findings ADD COLUMN IF NOT EXISTS continues_finding_id BIGINT;

CREATE TABLE IF NOT EXISTS review_finding_resolutions (
    id                  BIGSERIAL PRIMARY KEY,
    review_id           BIGINT    NOT NULL,
    previous_finding_id BIGINT    NOT NULL,
    reason              TEXT      NOT NULL,
    created_at          TIMESTAMP NOT NULL,
    CONSTRAINT uk_review_finding_resolutions UNIQUE (review_id, previous_finding_id),
    CONSTRAINT fk_review_finding_resolutions_review
        FOREIGN KEY (review_id) REFERENCES review_records(id) ON DELETE CASCADE
);
