package org.remus.giteabot.database;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Standalone Flyway probes of the shipped H2 migration chain for migration tests: the Spring test
 * profile runs with Flyway disabled, so these tests migrate a named in-memory H2 database to a
 * chosen version, insert legacy rows and migrate further.
 */
public final class H2Migrations {

    private static final String LOCATIONS = "filesystem:src/main/resources/db/migration/h2";

    private H2Migrations() {
    }

    /** Migrates the H2 database at {@code url} up to {@code target}, or to the latest version when it is null. */
    public static void migrateTo(String url, String target) {
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(url, "sa", "")
                .locations(LOCATIONS);
        if (target != null) {
            configuration = configuration.target(target);
        }
        configuration.load().migrate();
    }

    /** Runs one SQL statement. */
    public static void exec(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** The first column of the first row of {@code sql} as a long; fails when there is no row. */
    public static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new IllegalStateException("no row: " + sql);
            }
            return result.getLong(1);
        }
    }

    /** The first column of the first row of {@code sql} as a string; fails when there is no row. */
    public static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new IllegalStateException("no row: " + sql);
            }
            return result.getString(1);
        }
    }
}
