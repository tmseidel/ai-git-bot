package org.remus.giteabot.webhook;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.remus.giteabot.database.H2Migrations.migrateTo;

class WebhookSigningSecretMigrationTest {

    private static final String NORMAL_UPGRADE_URL =
            "jdbc:h2:mem:webhook-signing-secret-normal-upgrade-test;DB_CLOSE_DELAY=-1";
    private static final String EXISTING_COLUMN_URL =
            "jdbc:h2:mem:webhook-signing-secret-existing-column-test;DB_CLOSE_DELAY=-1";

    @Test
    void v40_addsTheSigningSecretColumn() throws Exception {
        migrateTo(NORMAL_UPGRADE_URL, "39");
        migrateTo(NORMAL_UPGRADE_URL, "40");

        assertSigningSecretColumn(NORMAL_UPGRADE_URL);
    }

    @Test
    void v40_acceptsAnExistingSigningSecretColumn() throws Exception {
        migrateTo(EXISTING_COLUMN_URL, "39");

        try (Connection connection = DriverManager.getConnection(EXISTING_COLUMN_URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE bots ADD COLUMN webhook_signing_secret VARCHAR(1000)");
        }

        migrateTo(EXISTING_COLUMN_URL, "40");

        assertSigningSecretColumn(EXISTING_COLUMN_URL);
    }

    private static void assertSigningSecretColumn(String url) throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                     + "WHERE TABLE_NAME = 'BOTS' AND COLUMN_NAME = 'WEBHOOK_SIGNING_SECRET'")) {
            result.next();
            assertEquals(1, result.getInt(1));
        }
    }
}
