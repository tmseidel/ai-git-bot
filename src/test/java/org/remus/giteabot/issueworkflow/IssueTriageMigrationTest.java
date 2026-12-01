package org.remus.giteabot.issueworkflow;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.remus.giteabot.database.H2Migrations.migrateTo;
import static org.remus.giteabot.database.H2Migrations.queryLong;

/**
 * Migration test for V42 (issue triage configuration seed): migrates a
 * scratch H2 database to 41, applies V42 and asserts the ready-made,
 * non-default 'Issue: Triage' configuration and its 'issue-triage' workflow
 * selection.
 *
 * <p>Standalone Flyway/H2 probe (the Spring test profile runs with Flyway
 * disabled), following {@link IssueWorkflowMigrationTest}.</p>
 */
class IssueTriageMigrationTest {

    private static final String URL = "jdbc:h2:mem:issue-triage-migration-test;DB_CLOSE_DELAY=-1";

    @Test
    void v42_seedsNonDefaultIssueTriageConfiguration() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, "sa", "")) {
            migrateTo(URL, "41");
            migrateTo(URL, "42");

            long triageCfgId = queryLong(c, "SELECT id FROM workflow_configurations"
                    + " WHERE name='Issue: Triage' AND kind='ISSUE' AND default_entry=FALSE");
            assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM workflow_selections"
                    + " WHERE workflow_configuration_id=" + triageCfgId
                    + " AND workflow_key='issue-triage'"));

            // Triage is opt-in: the ISSUE default is untouched and no params
            // rows are seeded (schema defaults apply on read).
            assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM workflow_configurations"
                    + " WHERE kind='ISSUE' AND default_entry=TRUE AND name='Issue: Coding Agent'"));
            assertEquals(0, queryLong(c, "SELECT COUNT(*) FROM workflow_selection_params p"
                    + " JOIN workflow_selections s ON p.workflow_selection_id = s.id"
                    + " WHERE s.workflow_configuration_id=" + triageCfgId));
        }
    }
}
