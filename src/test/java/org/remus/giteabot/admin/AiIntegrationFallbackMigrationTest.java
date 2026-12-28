package org.remus.giteabot.admin;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.database.FlywayDatabase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.remus.giteabot.database.H2Migrations.exec;
import static org.remus.giteabot.database.H2Migrations.queryLong;

/**
 * Migration test for V2026_12_23_1000 in both dialects (#767): existing AI integrations get no
 * fallback, deleting a fallback clears the reference instead of failing, and the script can be
 * re-applied. PostgreSQL runs only with {@code TEST_POSTGRES_URL} set.
 */
@Isolated("V12/V14 constraint guards inspect all PostgreSQL schemas")
class AiIntegrationFallbackMigrationTest {

    private static final String SCRIPT = "V2026_12_23_1000__ai_integration_fallback.sql";

    @ParameterizedTest
    @ValueSource(strings = {"h2", "postgresql"})
    void existingIntegrationsHaveNoFallbackAndDeletingAFallbackClearsTheReference(String vendor) throws Exception {
        try (var database = FlywayDatabase.open(vendor)) {
            Flyway.configure().dataSource(database.dataSource())
                    .locations("classpath:db/migration/" + vendor)
                    .defaultSchema(database.schema()).schemas(database.schema()).createSchemas(false)
                    .target("2026.12.21.1000")
                    .load().migrate();
            try (Connection c = database.dataSource().getConnection()) {
                for (String name : new String[]{"main", "reserve"}) {
                    exec(c, "INSERT INTO ai_integrations (name, provider_type, api_url, model, created_at, updated_at)"
                            + " VALUES ('" + name + "', 'ANTHROPIC', 'https://api.anthropic.com', 'claude',"
                            + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                }

                database.flyway().migrate();

                assertEquals(2, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"
                        + " WHERE fallback_integration_id IS NULL"));

                exec(c, "UPDATE ai_integrations SET fallback_integration_id ="
                        + " (SELECT id FROM ai_integrations WHERE name = 'reserve') WHERE name = 'main'");
                assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"
                        + " WHERE fallback_integration_id IS NOT NULL"));

                // Idempotent: applying the script again changes nothing.
                exec(c, Files.readString(Path.of("src/main/resources/db/migration", vendor, SCRIPT)));
                assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"
                        + " WHERE fallback_integration_id IS NOT NULL"));

                exec(c, "DELETE FROM ai_integrations WHERE name = 'reserve'");
                assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"
                        + " WHERE name = 'main' AND fallback_integration_id IS NULL"));
            }
        }
    }
}
