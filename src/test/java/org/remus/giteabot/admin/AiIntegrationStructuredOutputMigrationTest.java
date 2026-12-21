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
import static org.remus.giteabot.database.H2Migrations.queryString;

/**
 * Migration test for V2026_12_21_1000 in both dialects: existing AI integrations get
 * {@code structured_output_enabled = false}, so nothing changes until an operator enables it, and
 * the script can be re-applied. PostgreSQL runs only with {@code TEST_POSTGRES_URL} set.
 */
@Isolated("V12/V14 constraint guards inspect all PostgreSQL schemas")
class AiIntegrationStructuredOutputMigrationTest {

    private static final String SCRIPT = "V2026_12_21_1000__ai_integration_structured_output.sql";

    @ParameterizedTest
    @ValueSource(strings = {"h2", "postgresql"})
    void existingIntegrationsStartWithStructuredOutputOff(String vendor) throws Exception {
        try (var database = FlywayDatabase.open(vendor)) {
            Flyway.configure().dataSource(database.dataSource())
                    .locations("classpath:db/migration/" + vendor)
                    .defaultSchema(database.schema()).schemas(database.schema()).createSchemas(false)
                    .target("2026.12.17.1000")
                    .load().migrate();
            try (Connection c = database.dataSource().getConnection()) {
                exec(c, "INSERT INTO ai_integrations (name, provider_type, api_url, model, created_at, updated_at)"
                        + " VALUES ('local', 'LLAMACPP', 'http://localhost:8081', 'qwen',"
                        + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");

                database.flyway().migrate();

                assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"
                        + " WHERE name = 'local' AND structured_output_enabled = FALSE"));
                assertEquals("LLAMACPP", queryString(c,
                        "SELECT provider_type FROM ai_integrations WHERE name = 'local'"),
                        "existing llama.cpp rows are left untouched");

                // Idempotent: applying the script again changes nothing.
                exec(c, Files.readString(Path.of("src/main/resources/db/migration", vendor, SCRIPT)));
                assertEquals(1, queryLong(c, "SELECT COUNT(*) FROM ai_integrations"));
            }
        }
    }
}
