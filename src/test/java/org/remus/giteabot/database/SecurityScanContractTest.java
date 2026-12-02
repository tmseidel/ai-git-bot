package org.remus.giteabot.database;

import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The cve-impact tables (#619) on both shipped engines, migrated by the real Flyway chain: one scan
 * per run and role, one catalogue row per primary ID, one occurrence per finding and location, and
 * deleting a scan removes its occurrences while impact entries keep their row.
 */
@Isolated("migrates a full fixture; see FlywayDatabaseContractTest")
class SecurityScanContractTest {

    private static final Timestamp NOW = Timestamp.from(Instant.parse("2026-12-02T12:00:00Z"));

    @ParameterizedTest
    @ValueSource(strings = {"h2", "postgresql"})
    void aRunHasOneScanPerRoleAndTheCatalogueOneRowPerId(String vendor) throws Exception {
        try (var database = FlywayDatabase.open(vendor)) {
            database.flyway().migrate();
            var sql = new JdbcTemplate(database.dataSource());
            insertScan(sql, 1L, "BASE");
            insertScan(sql, 1L, "HEAD");
            assertThrows(DataIntegrityViolationException.class, () -> insertScan(sql, 1L, "HEAD"));
            // Scans outside a run (later default-branch triage) are not limited.
            insertScan(sql, null, "HEAD");
            insertScan(sql, null, "HEAD");

            insertVulnerability(sql, "CVE-2021-23337");
            assertThrows(DataIntegrityViolationException.class, () -> insertVulnerability(sql, "CVE-2021-23337"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"h2", "postgresql"})
    void deletingAScanRemovesItsOccurrencesAndDetachesImpactEntries(String vendor) throws Exception {
        try (var database = FlywayDatabase.open(vendor)) {
            database.flyway().migrate();
            var sql = new JdbcTemplate(database.dataSource());
            long scan = insertScan(sql, 7L, "BASE");
            long vulnerability = insertVulnerability(sql, "CVE-2021-44906");
            long occurrence = insertOccurrence(sql, scan, vulnerability, "package-lock.json");
            assertThrows(DataIntegrityViolationException.class,
                    () -> insertOccurrence(sql, scan, vulnerability, "package-lock.json"));
            insertOccurrence(sql, scan, vulnerability, "web/package-lock.json");

            long output = insertOutput(sql);
            sql.update("INSERT INTO cve_impact_entries (workflow_output_id, ordinal, vulnerability_id,"
                    + " base_occurrence_id, classification, decided_by, created_at) VALUES (?, 1, ?, ?,"
                    + " 'FIXED_BY_UPGRADE', 'COMPARISON', ?)", output, vulnerability, occurrence, NOW);
            assertThrows(DataIntegrityViolationException.class, () -> sql.update(
                    "INSERT INTO cve_impact_entries (workflow_output_id, ordinal, vulnerability_id, classification,"
                            + " decided_by, created_at) VALUES (?, 1, ?, 'UNCHANGED', 'COMPARISON', ?)",
                    output, vulnerability, NOW));

            sql.update("DELETE FROM security_scans WHERE id = ?", scan);

            assertEquals(0, sql.queryForObject(
                    "SELECT COUNT(*) FROM vulnerability_occurrences WHERE scan_id = ?", Integer.class, scan));
            assertNull(sql.queryForObject("SELECT base_occurrence_id FROM cve_impact_entries WHERE workflow_output_id = ?",
                    Long.class, output));
            assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM vulnerabilities WHERE id = ?",
                    Integer.class, vulnerability));
        }
    }

    private static long insertScan(JdbcTemplate sql, Long runId, String role) {
        sql.update("INSERT INTO security_scans (git_integration_id, bot_id, repo_owner, repo_name, pr_number,"
                + " pr_workflow_run_id, role, expected_commit_sha, report_format, report_digest, status,"
                + " finding_count, skipped_count, received_at) VALUES (1, 2, 'acme', 'web', 5, ?, ?, 'abc',"
                + " 'SARIF', 'd', 'COMPLETE', 0, 0, ?)", runId, role, NOW);
        return sql.queryForObject("SELECT MAX(id) FROM security_scans", Long.class);
    }

    private static long insertVulnerability(JdbcTemplate sql, String primaryId) {
        sql.update("INSERT INTO vulnerabilities (primary_id, severity, cvss_score, first_seen_at, last_seen_at)"
                + " VALUES (?, 'HIGH', 7.2, ?, ?)", primaryId, NOW, NOW);
        return sql.queryForObject("SELECT id FROM vulnerabilities WHERE primary_id = ?", Long.class, primaryId);
    }

    private static long insertOccurrence(JdbcTemplate sql, long scan, long vulnerability, String manifest) {
        sql.update("INSERT INTO vulnerability_occurrences (scan_id, vulnerability_id, ecosystem, package_name, purl,"
                + " installed_version, manifest_path, dependency_scope, direct, severity_reported)"
                + " VALUES (?, ?, 'npm', 'minimist', 'pkg:npm/minimist@1.2.5', '1.2.5', ?, 'unknown', TRUE, 'CRITICAL')",
                scan, vulnerability, manifest);
        return sql.queryForObject("SELECT MAX(id) FROM vulnerability_occurrences", Long.class);
    }

    private static long insertOutput(JdbcTemplate sql) {
        sql.update("INSERT INTO workflow_outputs (reference, git_integration_id, bot_id, repo_owner, repo_name,"
                + " pr_number, workflow_key, stage, invocation_id, created_at) VALUES ('O1', 1, 2, 'acme', 'web', 5,"
                + " 'cve-impact', 'comparison', '00000000-0000-0000-0000-000000000001', ?)", NOW);
        return sql.queryForObject("SELECT id FROM workflow_outputs WHERE reference = 'O1'", Long.class);
    }
}
