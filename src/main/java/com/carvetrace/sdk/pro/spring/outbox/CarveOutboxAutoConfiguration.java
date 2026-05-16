/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import com.carvetrace.sdk.pro.spring.outbox.integrity.OutboxIntegrityCalculator;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import jakarta.persistence.EntityManager;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Auto-configures the v0.1.1 outbox stack. Activated when both :
 *
 * <ul>
 *   <li>JPA is on the classpath ({@code @ConditionalOnClass(EntityManager.class)})
 *   <li>{@code carvetrace.outbox.enabled=true}
 * </ul>
 *
 * <p>Beans wired :
 *
 * <ul>
 *   <li>JPA entity scan + repository scan rooted at {@code com.carvetrace.sdk.pro.spring.outbox}
 *   <li>{@link CarveOutboxAspect} — intercepts annotated methods + persists outbox rows
 *   <li>{@link OutboxScheduler} — drains pending rows + publishes via the configured callback
 *   <li>A default {@link BiConsumer} publisher that LOGS-AND-MARKS-PUBLISHED (a stub) — the
 *       application overrides this with a real EventProducer-backed publisher by declaring its
 *       own {@code BiConsumer<OutboxEntry, OutboxRepository>} bean. The stub keeps the autoconfig
 *       self-contained for tests + minimal apps that don't yet wire a chain.
 * </ul>
 */
@AutoConfiguration
@ConditionalOnClass(EntityManager.class)
@ConditionalOnProperty(prefix = "carvetrace.outbox", name = "enabled", havingValue = "true")
@EnableConfigurationProperties({
    CarveOutboxProperties.class,
    CarveOutboxSchemaPreconditionProperties.class
})
@EntityScan(basePackages = "com.carvetrace.sdk.pro.spring.outbox")
@EnableJpaRepositories(basePackages = "com.carvetrace.sdk.pro.spring.outbox")
@EnableScheduling
public class CarveOutboxAutoConfiguration {

    private static final Logger LOG = Logger.getLogger(CarveOutboxAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean
    public CarveOutboxAspect carveOutboxAspect(
            OutboxRepository repository,
            ObjectProvider<OutboxIntegrityCalculator> integrity) {
        return new CarveOutboxAspect(repository, integrity.getIfAvailable());
    }

    /**
     * v0.2.x — boot-time schema verification. Fail-loud if the operator forgot to wire the
     * {@code carvetrace-outbox.xml} changelog and the {@code integrity_mac} column is missing.
     * Opt out with {@code carvetrace.outbox.schema-precondition.enabled=false}.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(DataSource.class)
    @ConditionalOnProperty(
            prefix = "carvetrace.outbox.schema-precondition",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public OutboxSchemaPrecondition outboxSchemaPrecondition(DataSource dataSource) {
        return new OutboxSchemaPrecondition(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean
    public BiConsumer<OutboxEntry, OutboxRepository> carveOutboxPublisher() {
        // Default no-op publisher : marks the row as PUBLISHED without doing anything else.
        // The application overrides this with a real chain-write publisher.
        return (entry, repo) -> LOG.log(Level.FINE,
                "outbox publisher (default no-op): entry " + entry.getId()
                        + " producer=" + entry.getProducerId()
                        + " payloadBytes=" + (entry.getPayload() == null ? 0 : entry.getPayload().length));
    }

    @Bean
    @ConditionalOnMissingBean
    public OutboxScheduler outboxScheduler(
            OutboxRepository repository,
            BiConsumer<OutboxEntry, OutboxRepository> publisher,
            CarveOutboxProperties props,
            ObjectProvider<OutboxIntegrityCalculator> integrity,
            ObjectProvider<MeterRegistry> meterRegistry,
            ApplicationEventPublisher events) {
        return new OutboxScheduler(
                repository, publisher,
                props.batchSize(), props.maxRetries(), props.retryBackoffMs(),
                meterRegistry.getIfAvailable(() -> Metrics.globalRegistry),
                integrity.getIfAvailable(),
                events);
    }
}
