/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.carvetrace.sdk.pro.spring.outbox.integrity.OutboxIntegrityCalculator;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * v0.2.x — exercises the bundled {@code db/changelog/carvetrace-outbox.xml} Liquibase changelog
 * end-to-end using the Liquibase Java API. Closes gap G2 from
 * {@code SHIP_OUTBOX_MIGRATION_CHECK.md} : the existing outbox integration tests use
 * {@code spring.jpa.hibernate.ddl-auto=create-drop} (Hibernate-driven schema), not the changelog.
 * A regression in the changelog would NOT have been caught by CI before this test.
 *
 * <p>All four tests run against an H2 in-memory DataSource ; the changelog is loaded via the
 * classpath (the file ships at {@code src/main/resources/db/changelog/carvetrace-outbox.xml}).
 */
class OutboxChangelogIntegrationTest {

    private static final String CHANGELOG = "db/changelog/carvetrace-outbox.xml";

    @Test
    void changelog_applies_from_scratch_to_produce_full_outbox_schema() throws Exception {
        JdbcDataSource ds = h2DataSource("clog_scratch");

        runLiquibaseUpdate(ds);

        // Table exists.
        assertThat(tableExists(ds, "CARVETRACE_OUTBOX")).isTrue();

        // Required columns are present.
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "ID")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "PRODUCER_ID")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "PAYLOAD")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "EVENT_TYPE")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTENDED_AFTER")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "CREATED_AT")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "PUBLISHED_AT")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "RETRY_COUNT")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "STATUS")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isTrue();

        // Insert + select round-trip.
        try (Connection c = ds.getConnection();
                Statement s = c.createStatement()) {
            int rows =
                    s.executeUpdate(
                            "INSERT INTO carvetrace_outbox"
                                + " (producer_id, payload, event_type, status, retry_count)"
                                + " VALUES ('payments', X'AB', 'payment.done', 'PENDING', 0)");
            assertThat(rows).isEqualTo(1);

            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM carvetrace_outbox")) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
            try (ResultSet rs = s.executeQuery(
                    "SELECT integrity_mac FROM carvetrace_outbox LIMIT 1")) {
                rs.next();
                // No default in the changelog : a row inserted without explicit MAC gets NULL,
                // which OutboxIntegrityCalculator.isLegacy() treats as legacy (skip verification).
                assertThat(rs.getBytes(1)).isNull();
            }
        }
    }

    @Test
    void changelog_adds_integrity_mac_column_to_pre_existing_v1_schema()
            throws Exception {
        JdbcDataSource ds = h2DataSource("clog_legacy");

        // Step 1 : apply the full changelog on a fresh DB. Both changeSets run, the column is
        // present.
        runLiquibaseUpdate(ds);
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isTrue();

        // Step 2 : roll back to a "v1" deployment :
        //   - drop the integrity_mac column (the changeSet-2 effect)
        //   - delete the DATABASECHANGELOG row for changeSet 2 so Liquibase re-applies it
        //   - insert a legacy row that pre-dates v0.2.8
        try (Connection c = ds.getConnection();
                Statement s = c.createStatement()) {
            s.execute("ALTER TABLE carvetrace_outbox DROP COLUMN integrity_mac");
            s.executeUpdate(
                    "DELETE FROM DATABASECHANGELOG WHERE id='carvetrace-outbox-2-integrity-mac'");
            s.executeUpdate(
                    "INSERT INTO carvetrace_outbox"
                        + " (producer_id, payload, event_type, status, retry_count)"
                        + " VALUES ('payments', X'01', 'payment.done', 'PENDING', 0)");
        }
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isFalse();

        // Step 3 : re-apply the changelog. ChangeSet 1 is still marked applied ; only changeSet 2
        // (addColumn integrity_mac) runs.
        runLiquibaseUpdate(ds);

        // Step 4 : the column is back AND the legacy row is preserved with integrity_mac = NULL.
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isTrue();

        try (Connection c = ds.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery(
                        "SELECT integrity_mac FROM carvetrace_outbox WHERE producer_id='payments'")) {
            rs.next();
            byte[] mac = rs.getBytes(1);
            // Current changelog does NOT specify a default. Legacy rows get NULL (which
            // isLegacy() also treats as legacy). If the changelog later adds an
            // X'0000...32-byte...' default, this assertion stays valid because the helper
            // accepts both null and all-zero MAC.
            assertThat(mac == null || isAllZeros(mac)).isTrue();
        }

        // Step 5 : OutboxIntegrityCalculator.isLegacy() must treat such a row as legacy.
        OutboxEntry legacy = new OutboxEntry("payments", new byte[] {0x01}, "payment.done");
        legacy.setIntegrityMac(null);
        assertThat(OutboxIntegrityCalculator.isLegacy(legacy)).isTrue();
    }

    @Test
    void changelog_rollback_drops_integrity_mac_and_leaves_v1_table_intact() throws Exception {
        JdbcDataSource ds = h2DataSource("clog_rollback");

        // Apply full changelog : table + integrity_mac column.
        runLiquibaseUpdate(ds);
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isTrue();

        // Roll back the last changeSet (integrity-mac addColumn). The explicit <rollback> in
        // the changeSet drops the column ; other v1 columns are untouched.
        try (Connection conn = ds.getConnection()) {
            Database database =
                    DatabaseFactory.getInstance()
                            .findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase =
                    new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.rollback(1, new Contexts(), new LabelExpression());
            }
        }

        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isFalse();
        // The v1 surface survives the rollback : table + key columns still present.
        assertThat(tableExists(ds, "CARVETRACE_OUTBOX")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "ID")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "PRODUCER_ID")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "PAYLOAD")).isTrue();
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "STATUS")).isTrue();
    }

    @Test
    void changelog_is_idempotent_when_applied_twice() throws Exception {
        JdbcDataSource ds = h2DataSource("clog_idempotent");

        runLiquibaseUpdate(ds);
        // Second invocation : no changes, no error (Liquibase tracks applied changeSets in
        // DATABASECHANGELOG and skips already-executed ones).
        assertThatCode(() -> runLiquibaseUpdate(ds)).doesNotThrowAnyException();

        // Schema is unchanged after the second run.
        assertThat(columnExists(ds, "CARVETRACE_OUTBOX", "INTEGRITY_MAC")).isTrue();
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------

    private static void runLiquibaseUpdate(JdbcDataSource ds) throws Exception {
        try (Connection conn = ds.getConnection()) {
            Database database =
                    DatabaseFactory.getInstance()
                            .findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (Liquibase liquibase =
                    new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    private static boolean tableExists(JdbcDataSource ds, String table) throws SQLException {
        try (Connection c = ds.getConnection();
                ResultSet rs = c.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    private static boolean columnExists(JdbcDataSource ds, String table, String column)
            throws SQLException {
        try (Connection c = ds.getConnection();
                ResultSet rs = c.getMetaData().getColumns(null, null, table, column)) {
            return rs.next();
        }
    }

    private static boolean isAllZeros(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) return false;
        }
        return true;
    }

    private static JdbcDataSource h2DataSource(String name) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:"
                        + name
                        + System.nanoTime()
                        + ";DB_CLOSE_DELAY=-1;MODE=LEGACY");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }
}
