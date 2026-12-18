package org.remus.giteabot.prworkflow.review;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.remus.giteabot.database.H2Migrations.exec;
import static org.remus.giteabot.database.H2Migrations.migrateTo;
import static org.remus.giteabot.database.H2Migrations.queryLong;
import static org.remus.giteabot.database.H2Migrations.queryString;

/**
 * Migration test for V2026_12_14_1000: the post-review action moves from the Git integration to
 * the {@code review} workflow's parameters. A workflow configuration takes it over only when every
 * bot using it agrees on a value other than {@code NONE}.
 *
 * <p>Standalone Flyway/H2 probe (the Spring test profile runs with Flyway disabled).</p>
 */
class ReviewPostReviewActionMigrationTest {

    // The keys the workflow reads: a renamed constant fails this test instead of stranding the
    // migrated value where nothing reads it.
    private static final String WORKFLOW = ReviewWorkflow.KEY;
    private static final String PARAM = ReviewParam.POST_REVIEW_ACTION.key();

    private static final String URL = "jdbc:h2:mem:review-post-review-action-migration;DB_CLOSE_DELAY=-1";

    @Test
    void copiesAnAgreedActionIntoTheReviewWorkflowAndDropsTheColumn() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, "sa", "")) {
            migrateTo(URL, "2026.12.08.1000");

            long aiId = insert(c, "INSERT INTO ai_integrations (name, provider_type, api_url, model,"
                    + " created_at, updated_at) VALUES ('ai','OPENAI','http://x','m',"
                    + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", "ai_integrations", "name='ai'");
            long approveA = gitIntegration(c, "approve-a", "APPROVE");
            long approveB = gitIntegration(c, "approve-b", "APPROVE");
            long changes = gitIntegration(c, "changes", "REQUEST_CHANGES");
            long none = gitIntegration(c, "none", "NONE");

            long agreed = reviewConfiguration(c, "agreed");
            long conflicting = reviewConfiguration(c, "conflicting");
            long allNone = reviewConfiguration(c, "all-none");
            long alreadySet = reviewConfiguration(c, "already-set");
            exec(c, "INSERT INTO workflow_selection_params (workflow_selection_id, name, param_value)"
                    + " VALUES (" + reviewSelection(c, alreadySet) + ", '" + PARAM + "', 'NONE')");

            bot(c, "agreed-1", aiId, approveA, agreed);
            bot(c, "agreed-2", aiId, approveB, agreed);
            bot(c, "conflicting-1", aiId, approveA, conflicting);
            bot(c, "conflicting-2", aiId, changes, conflicting);
            bot(c, "all-none", aiId, none, allNone);
            bot(c, "already-set", aiId, changes, alreadySet);
            bot(c, "without-configuration", aiId, approveA, null);

            migrateTo(URL, "2026.12.14.1000");

            assertEquals("APPROVE", param(c, agreed));
            assertEquals(0, paramCount(c, conflicting), "bots disagree: nothing is copied");
            assertEquals(0, paramCount(c, allNone), "NONE is the default and is not copied");
            assertEquals("NONE", param(c, alreadySet), "an existing parameter is kept");
            assertEquals(2, queryLong(c, "SELECT COUNT(*) FROM workflow_selection_params"
                    + " WHERE name='" + PARAM + "'"),
                    "only the agreed and the existing parameter: a bot without a workflow configuration adds none");
            assertEquals(0, queryLong(c, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS"
                    + " WHERE TABLE_NAME = 'GIT_INTEGRATIONS' AND COLUMN_NAME = 'POST_REVIEW_ACTION'"));
        }
    }

    private static long gitIntegration(Connection c, String name, String action) throws Exception {
        return insert(c, "INSERT INTO git_integrations (name, provider_type, url, token, post_review_action,"
                        + " created_at, updated_at) VALUES ('" + name + "','GITLAB','http://x','t','" + action
                        + "', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "git_integrations", "name='" + name + "'");
    }

    private static long reviewConfiguration(Connection c, String name) throws Exception {
        long id = insert(c, "INSERT INTO workflow_configurations (name, default_entry, created_at, updated_at)"
                        + " VALUES ('" + name + "', FALSE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "workflow_configurations", "name='" + name + "'");
        exec(c, "INSERT INTO workflow_selections (workflow_configuration_id, workflow_key)"
                + " VALUES (" + id + ", '" + WORKFLOW + "')");
        return id;
    }

    private static void bot(Connection c, String name, long aiId, long gitId, Long workflowConfigurationId)
            throws Exception {
        long promptId = queryLong(c, "SELECT id FROM system_prompts WHERE default_entry=TRUE");
        long toolCfgId = queryLong(c, "SELECT id FROM bot_tool_configurations WHERE default_entry=TRUE");
        exec(c, "INSERT INTO bots (name, system_prompt_id, bot_tool_configuration_id,"
                + " workflow_configuration_id, enabled, ai_integration_id, git_integration_id,"
                + " created_at, updated_at) VALUES ('" + name + "', " + promptId + ", " + toolCfgId + ", "
                + workflowConfigurationId + ", TRUE, " + aiId + ", " + gitId
                + ", CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
    }

    private static long reviewSelection(Connection c, long configurationId) throws Exception {
        return queryLong(c, "SELECT id FROM workflow_selections WHERE workflow_configuration_id="
                + configurationId + " AND workflow_key='" + WORKFLOW + "'");
    }

    private static String param(Connection c, long configurationId) throws Exception {
        return queryString(c, "SELECT param_value FROM workflow_selection_params WHERE name='" + PARAM + "'"
                + " AND workflow_selection_id=" + reviewSelection(c, configurationId));
    }

    private static long paramCount(Connection c, long configurationId) throws Exception {
        return queryLong(c, "SELECT COUNT(*) FROM workflow_selection_params WHERE name='" + PARAM + "'"
                + " AND workflow_selection_id=" + reviewSelection(c, configurationId));
    }

    private static long insert(Connection c, String sql, String table, String where) throws Exception {
        exec(c, sql);
        return queryLong(c, "SELECT id FROM " + table + " WHERE " + where);
    }
}
