/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.anchor;

import com.carvetrace.sdk.pro.anchor.publisher.AnchorPublisher;
import com.carvetrace.sdk.pro.anchor.publisher.CompositeAnchorPublisher;
import com.carvetrace.sdk.pro.anchor.publisher.FileAnchorPublisher;
import com.carvetrace.sdk.pro.anchor.publisher.HttpWebhookAnchorPublisher;
import com.carvetrace.sdk.pro.anchor.publisher.SyslogAnchorPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * v0.2.7 — auto-configures the external anchor publisher fan-out. Activates only when
 * {@code carvetrace.anchor.publisher.enabled=true} (default {@code false} — opt-in).
 *
 * <p>Reads the configured {@code targets[]} and instantiates the matching {@link AnchorPublisher}
 * for each. Wires them into a single {@link CompositeAnchorPublisher} bean that the producer-side
 * scheduler invokes after every successful anchor-in-chain write.
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveAnchorPublisherProperties.class)
@ConditionalOnProperty(
        prefix = "carvetrace.anchor.publisher",
        name = "enabled",
        havingValue = "true")
public class CarveAnchorPublisherAutoConfiguration {

    private static final Logger LOG =
            Logger.getLogger(CarveAnchorPublisherAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean(CompositeAnchorPublisher.class)
    public CompositeAnchorPublisher carveTraceAnchorPublisher(
            CarveAnchorPublisherProperties props, ObjectProvider<MeterRegistry> meterRegistry) {
        List<AnchorPublisher> built = new ArrayList<>();
        for (CarveAnchorPublisherProperties.TargetProperties t : props.targets()) {
            try {
                built.add(instantiate(t));
            } catch (Exception e) {
                LOG.log(
                        Level.SEVERE,
                        "anchor publisher target "
                                + t.id()
                                + " (type "
                                + t.type()
                                + ") failed to instantiate : "
                                + e.getMessage(),
                        e);
            }
        }
        MeterRegistry mr = meterRegistry.getIfAvailable(SimpleMeterRegistry::new);
        if (built.isEmpty()) {
            LOG.warning(
                    "carvetrace.anchor.publisher.enabled=true but no targets instantiated."
                            + " External anchor publishing is a no-op until at least one target"
                            + " is configured.");
        }
        LOG.info(
                "CarveAnchorPublisher registered with "
                        + built.size()
                        + " target(s), per-target timeout "
                        + props.timeout());
        return new CompositeAnchorPublisher(
                "composite", built, props.timeout(), mr);
    }

    /**
     * v0.2.10 — REST status surface. Conditional on Spring MVC being on the classpath, mirroring
     * the v0.2.4 chain-integrity REST controller pattern.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    public AnchorPublisherStatusController carveTraceAnchorPublisherStatusController(
            CompositeAnchorPublisher composite) {
        return new AnchorPublisherStatusController(composite);
    }

    private static AnchorPublisher instantiate(
            CarveAnchorPublisherProperties.TargetProperties t) throws IOException {
        if (t.type() == null) {
            throw new IllegalArgumentException(
                    "carvetrace.anchor.publisher.targets[*].type must be set");
        }
        switch (t.type()) {
            case FILE -> {
                if (t.directory() == null) {
                    throw new IllegalArgumentException(
                            "FILE publisher " + t.id() + " requires `directory`");
                }
                return new FileAnchorPublisher(t.id(), t.directory());
            }
            case WEBHOOK -> {
                if (t.url() == null || t.url().isBlank()) {
                    throw new IllegalArgumentException(
                            "WEBHOOK publisher " + t.id() + " requires `url`");
                }
                String secretEnv =
                        t.hmacSecretEnv() == null || t.hmacSecretEnv().isBlank()
                                ? "CARVETRACE_WEBHOOK_HMAC"
                                : t.hmacSecretEnv();
                String secret = System.getenv(secretEnv);
                if (secret == null || secret.isBlank()) {
                    throw new IllegalStateException(
                            "WEBHOOK publisher "
                                    + t.id()
                                    + " requires env var "
                                    + secretEnv
                                    + " to be set ; refusing to publish unsigned bodies");
                }
                String producerId = t.producerIdHeader() == null ? "" : t.producerIdHeader();
                return new HttpWebhookAnchorPublisher(
                        t.id(), URI.create(t.url()), secret, producerId, java.time.Duration.ofSeconds(5));
            }
            case SYSLOG -> {
                if (t.host() == null || t.host().isBlank()) {
                    throw new IllegalArgumentException(
                            "SYSLOG publisher " + t.id() + " requires `host`");
                }
                if (t.port() == null) {
                    throw new IllegalArgumentException(
                            "SYSLOG publisher " + t.id() + " requires `port`");
                }
                SyslogAnchorPublisher.Protocol proto =
                        (t.protocol() == CarveAnchorPublisherProperties.SyslogProtocol.UDP)
                                ? SyslogAnchorPublisher.Protocol.UDP
                                : SyslogAnchorPublisher.Protocol.TCP;
                String hostnameField = t.hostnameField() == null ? "-" : t.hostnameField();
                String procId = t.procId() == null ? "-" : t.procId();
                return new SyslogAnchorPublisher(
                        t.id(), t.host(), t.port(), proto, 16, 6, hostnameField, procId);
            }
            case S3 -> {
                if (t.bucket() == null || t.bucket().isBlank()) {
                    throw new IllegalArgumentException(
                            "S3 publisher " + t.id() + " requires `bucket`");
                }
                software.amazon.awssdk.services.s3.S3ClientBuilder b =
                        software.amazon.awssdk.services.s3.S3Client.builder();
                if (t.region() != null && !t.region().isBlank()) {
                    b.region(software.amazon.awssdk.regions.Region.of(t.region()));
                }
                software.amazon.awssdk.services.s3.S3Client client = b.build();
                software.amazon.awssdk.services.s3.model.ObjectLockMode mode = null;
                if (t.lockMode() != null
                        && t.lockMode() != CarveAnchorPublisherProperties.S3LockMode.NONE) {
                    mode =
                            t.lockMode() == CarveAnchorPublisherProperties.S3LockMode.GOVERNANCE
                                    ? software.amazon.awssdk.services.s3.model.ObjectLockMode.GOVERNANCE
                                    : software.amazon.awssdk.services.s3.model.ObjectLockMode.COMPLIANCE;
                }
                java.time.Duration retention =
                        t.retentionDays() == null
                                ? null
                                : java.time.Duration.ofDays(t.retentionDays());
                return new com.carvetrace.sdk.pro.anchor.publisher.S3AnchorPublisher(
                        t.id(), client, t.bucket(), t.prefix(), mode, retention);
            }
            default -> throw new IllegalStateException("unhandled publisher type " + t.type());
        }
    }
}
