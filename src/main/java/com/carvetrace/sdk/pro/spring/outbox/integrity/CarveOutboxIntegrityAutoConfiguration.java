/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import com.carvetrace.sdk.pro.spring.outbox.OutboxRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * v0.2.8 — auto-configures the outbox row-integrity calculator. Activates only when JPA is on the
 * classpath AND both {@code carvetrace.outbox.enabled=true} AND
 * {@code carvetrace.outbox.integrity.enabled=true} (default {@code true} : on-by-default in
 * production).
 *
 * <p>Boot fails fast when integrity is enabled but the configured env var is unset / empty —
 * silently disabling integrity protection because of a missing secret is a footgun the
 * autoconfig refuses to enable.
 */
@AutoConfiguration
@AutoConfigureBefore(name = "com.carvetrace.sdk.pro.spring.outbox.CarveOutboxAutoConfiguration")
@ConditionalOnClass(EntityManager.class)
@ConditionalOnProperty(prefix = "carvetrace.outbox", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(CarveOutboxIntegrityProperties.class)
public class CarveOutboxIntegrityAutoConfiguration {

    private static final Logger LOG =
            Logger.getLogger(CarveOutboxIntegrityAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "carvetrace.outbox.integrity",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public OutboxIntegrityCalculator carveOutboxIntegrityCalculator(
            CarveOutboxIntegrityProperties props) {
        String envName = props.hmacSecretEnv();
        String secret = System.getenv(envName);
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "carvetrace.outbox.integrity.enabled=true but env var '"
                            + envName
                            + "' is unset or empty. Set the env var to a 32+ byte secret"
                            + " (`openssl rand -base64 32`) or set"
                            + " carvetrace.outbox.integrity.enabled=false (NOT recommended in"
                            + " production).");
        }
        LOG.info("Outbox integrity protection enabled (HMAC-SHA256 over row preimage)");
        return new OutboxIntegrityCalculator(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Bean-less "decoration" hook : if integrity is disabled, emit a WARNING at boot so the
     * operator is reminded that DB-level tampering will not be detected.
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "carvetrace.outbox.integrity",
            name = "enabled",
            havingValue = "false")
    public OutboxIntegrityDisabledMarker carveOutboxIntegrityDisabledMarker() {
        LOG.log(
                Level.WARNING,
                "Outbox integrity protection DISABLED — DB-level row tampering will not be"
                        + " detected. Set carvetrace.outbox.integrity.enabled=true and bind the"
                        + " HMAC secret env var before going to production.");
        return new OutboxIntegrityDisabledMarker();
    }

    public static final class OutboxIntegrityDisabledMarker {
        OutboxIntegrityDisabledMarker() {}
    }

    /**
     * v0.2.x — query service for the outbox-integrity REST surface. POJO, available even when
     * Spring MVC is absent ; applications can consume from CLI or scheduled job paths too.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(OutboxRepository.class)
    public OutboxIntegrityQueryService carveOutboxIntegrityQueryService(OutboxRepository repo) {
        return new OutboxIntegrityQueryService(repo);
    }

    /**
     * v0.2.x — REST controller wiring. Conditional on Spring MVC being present (the starter
     * declares {@code spring-web} as optional). Customers running Spring Boot Web pick up
     * {@code GET /api/v1/outbox/integrity} automatically.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    @ConditionalOnBean(OutboxIntegrityQueryService.class)
    public OutboxIntegrityController carveOutboxIntegrityController(
            OutboxIntegrityQueryService service) {
        return new OutboxIntegrityController(service);
    }
}
