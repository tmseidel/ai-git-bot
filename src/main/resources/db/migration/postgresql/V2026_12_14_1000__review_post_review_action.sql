-- V2026_12_14_1000: The post-review action moves from the Git integration to the PR Review
-- workflow's parameters (#691). It only ever applied to that workflow.
--
-- A workflow configuration takes over the value when every bot using it has a Git integration
-- with the same post-review action. Configurations whose bots disagree, and bots without a
-- workflow configuration, end up with the default (no action); the migration guide asks
-- operators to check them.
INSERT INTO workflow_selection_params (workflow_selection_id, name, param_value)
SELECT s.id, 'postReviewAction', MIN(g.post_review_action)
FROM workflow_selections s
JOIN bots b ON b.workflow_configuration_id = s.workflow_configuration_id
JOIN git_integrations g ON g.id = b.git_integration_id
WHERE s.workflow_key = 'review'
  AND NOT EXISTS (SELECT 1 FROM workflow_selection_params p
                  WHERE p.workflow_selection_id = s.id AND p.name = 'postReviewAction')
GROUP BY s.id
HAVING COUNT(DISTINCT g.post_review_action) = 1
   AND MIN(g.post_review_action) <> 'NONE';

ALTER TABLE git_integrations DROP COLUMN IF EXISTS post_review_action;
