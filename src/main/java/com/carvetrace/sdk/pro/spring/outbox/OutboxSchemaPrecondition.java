/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import jakarta.annotation.PostConstruct;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * Boot-time check that the {@code carvetrace_outbox} table and its v0.2.8 {@code integrity_mac}
 * column are both provisioned in the application's database. Runs once at bean init via
 * {@link PostConstruct}.
 *
 * <p>Three outcomes from the probe :
 *
 * <ul>
 *   <li>Probe succeeds → schema OK, log INFO, continue.
 *   <li>Table not found (probe SQLState 42S02 / 42P01) → log WARNING, continue. Common on first
 *       boot before any migration has run ; the outbox aspect will fail at first insert until the
 *       schema is in place.
 *   <li>Column not found (probe SQLState 42S22 / 42703) → log SEVERE and throw
 *       {@link OutboxSchemaNotReadyException}. Operator has an outbox table from a pre-v0.2.8
 *       deployment but did NOT wire the {@code carvetrace-outbox.xml} changelog. Boot aborts.
 *   <li>Other SQL error → log SEVERE and throw {@link OutboxSchemaNotReadyException} (treat
 *       conservatively as a missing schema rather than continuing into a broken state).
 * </ul>
 *
 * <p>Opt out with {@code carvetrace.outbox.schema-precondition.enabled=false}.
 */
public class OutboxSchemaPrecondition {

    private static final Logger LOG = Logger.getLogger(OutboxSchemaPrecondition.class.getName());

    static final String PROBE_SQL = "SELECT integrity_mac FROM carvetrace_outbox LIMIT 1";

    private final DataSource dataSource;

    public OutboxSchemaPrecondition(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void verify() {
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement();
                ResultSet rs = stmt.executeQuery(PROBE_SQL)) {
            LOG.info(
                    "CarveTrace outbox schema verified (table 'carvetrace_outbox' and column"
                            + " 'integrity_mac' both present).");
        } catch (SQLException e) {
            String state = e.getSQLState();
            int code = e.getErrorCode();
            String message = e.getMessage();
            if (isTableNotFound(state, code, message)) {
                LOG.log(
                        Level.WARNING,
                        "CarveTrace outbox table 'carvetrace_outbox' was not found at boot"
                                + " (SQLState="
                                + state
                                + ", errorCode="
                                + code
                                + "). The starter ships a Liquibase changelog at"
                                + " classpath:/db/changelog/carvetrace-outbox.xml — wire it into"
                                + " your master Liquibase changelog, or set"
                                + " carvetrace.outbox.enabled=false to opt out. Continuing boot ;"
                                + " the outbox aspect will fail at first insert until the schema"
                                + " is in place.");
                return;
            }
            if (isColumnNotFound(state, code, message)) {
                String msg = buildColumnMissingMessage();
                LOG.severe(msg);
                throw new OutboxSchemaNotReadyException(msg, e);
            }
            String msg =
                    "CarveTrace outbox schema probe failed unexpectedly (SQLState="
                            + state
                            + ", errorCode="
                            + code
                            + ", "
                            + message
                            + "). Check DataSource connectivity, then verify that the"
                            + " carvetrace-outbox.xml changelog has been applied.";
            LOG.log(Level.SEVERE, msg, e);
            throw new OutboxSchemaNotReadyException(msg, e);
        }
    }

    // Standard SQLStates : 42S02 (ANSI), 42P01 (PostgreSQL). H2 error codes : 42102, 42103, 42104.
    static boolean isTableNotFound(String sqlState, int errorCode, String message) {
        if ("42S02".equals(sqlState) || "42P01".equals(sqlState)) return true;
        if (errorCode == 42102 || errorCode == 42103 || errorCode == 42104) return true;
        if (message == null) return false;
        String lower = message.toLowerCase();
        return lower.contains("table")
                && (lower.contains("not found")
                        || lower.contains("doesn't exist")
                        || lower.contains("does not exist"));
    }

    // Standard SQLStates : 42S22 (ANSI), 42703 (PostgreSQL). H2 error code : 42122.
    static boolean isColumnNotFound(String sqlState, int errorCode, String message) {
        if ("42S22".equals(sqlState) || "42703".equals(sqlState)) return true;
        if (errorCode == 42122) return true;
        if (message == null) return false;
        String lower = message.toLowerCase();
        return (lower.contains("column") || lower.contains("integrity_mac"))
                && (lower.contains("not found")
                        || lower.contains("doesn't exist")
                        || lower.contains("does not exist")
                        || lower.contains("unknown"));
    }

    static String buildColumnMissingMessage() {
        return "CarveTrace outbox schema is not ready: column 'integrity_mac' is missing from"
                + " table 'carvetrace_outbox'.\n\n"
                + "The carvetrace-sdk-spring-boot-starter ships a Liquibase changelog at\n"
                + "classpath:/db/changelog/carvetrace-outbox.xml that creates the required schema.\n"
                + "You must wire this changelog into your application's Liquibase master changelog\n"
                + "or run it manually before starting the application.\n\n"
                + "Two common solutions:\n\n"
                + "1. Include the changelog in your master Liquibase setup:\n\n"
                + "   <include file=\"db/changelog/carvetrace-outbox.xml\"\n"
                + "            relativeToChangelogFile=\"false\"/>\n\n"
                + "2. Or apply the changelog directly via Liquibase CLI before the first boot:\n\n"
                + "   liquibase --changeLogFile=db/changelog/carvetrace-outbox.xml update\n\n"
                + "To opt out of CarveTrace outbox entirely, set:\n"
                + "   carvetrace.outbox.enabled=false\n\n"
                + "For details, see docs/outbox-integrity-guide.md section \"Schema setup\".";
    }
}
