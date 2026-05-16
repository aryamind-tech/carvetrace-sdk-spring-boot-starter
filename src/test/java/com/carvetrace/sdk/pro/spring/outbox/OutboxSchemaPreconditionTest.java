/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * v0.2.x — boot-time outbox schema precondition tests. T1-T3 exercise the probe behaviour
 * directly against an H2 in-memory DataSource. T4 exercises the autoconfig wiring : the bean
 * must NOT be registered when the operator opts out.
 */
class OutboxSchemaPreconditionTest {

    @Test
    void verify_succeeds_when_table_and_integrity_mac_column_present() throws Exception {
        DataSource ds = h2DataSource("psok");
        try (Connection c = ds.getConnection();
                Statement s = c.createStatement()) {
            s.execute(
                    "CREATE TABLE carvetrace_outbox ("
                            + "  id BIGINT,"
                            + "  producer_id VARCHAR(255),"
                            + "  integrity_mac VARBINARY(32)"
                            + ")");
        }
        OutboxSchemaPrecondition p = new OutboxSchemaPrecondition(ds);
        assertThatCode(p::verify).doesNotThrowAnyException();
    }

    @Test
    void verify_throws_when_table_present_but_integrity_mac_column_absent() throws Exception {
        DataSource ds = h2DataSource("pscolmissing");
        try (Connection c = ds.getConnection();
                Statement s = c.createStatement()) {
            // v0.1.1-shape outbox table, before the v0.2.8 addColumn migration.
            s.execute(
                    "CREATE TABLE carvetrace_outbox ("
                            + "  id BIGINT,"
                            + "  producer_id VARCHAR(255),"
                            + "  payload BLOB"
                            + ")");
        }
        OutboxSchemaPrecondition p = new OutboxSchemaPrecondition(ds);
        assertThatThrownBy(p::verify)
                .isInstanceOf(OutboxSchemaNotReadyException.class)
                .hasMessageContaining("integrity_mac")
                .hasMessageContaining("carvetrace-outbox.xml")
                .hasMessageContaining("carvetrace.outbox.enabled=false");
    }

    @Test
    void verify_warns_and_continues_when_table_absent() throws Exception {
        // Empty schema — no carvetrace_outbox table at all.
        DataSource ds = h2DataSource("psnotable");
        OutboxSchemaPrecondition p = new OutboxSchemaPrecondition(ds);
        assertThatCode(p::verify).doesNotThrowAnyException();
    }

    @Test
    void bean_not_registered_when_schema_precondition_disabled() {
        new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(
                                DataSourceAutoConfiguration.class,
                                HibernateJpaAutoConfiguration.class,
                                CarveOutboxAutoConfiguration.class))
                .withPropertyValues(
                        "carvetrace.outbox.enabled=true",
                        "carvetrace.outbox.schema-precondition.enabled=false",
                        "spring.datasource.url=jdbc:h2:mem:psdisabled"
                                + System.nanoTime()
                                + ";DB_CLOSE_DELAY=-1",
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.jpa.hibernate.ddl-auto=create-drop")
                .run(
                        ctx ->
                                assertThat(ctx)
                                        .doesNotHaveBean(OutboxSchemaPrecondition.class));
    }

    private static DataSource h2DataSource(String name) throws SQLException {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:"
                        + name
                        + System.nanoTime()
                        + ";DB_CLOSE_DELAY=-1;MODE=LEGACY");
        ds.setUser("sa");
        ds.setPassword("");
        // Open and close a connection to ensure the schema is bootstrapped (empty by default).
        try (Connection c = ds.getConnection()) {
            // no-op
        }
        return ds;
    }
}
