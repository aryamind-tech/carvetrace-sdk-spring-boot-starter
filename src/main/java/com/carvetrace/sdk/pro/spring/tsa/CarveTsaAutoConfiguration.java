/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.lifecycle.proto.ExternalTimeAnchor;
import com.carvetrace.protocol.lifecycle.proto.LifecycleEvent;
import com.carvetrace.sdk.chain.ProducerContext;
import com.carvetrace.sdk.pro.anchor.TsaAnchorChainEmitter;
import com.carvetrace.sdk.pro.anchor.publisher.AnchorPublisher;
import com.carvetrace.sdk.pro.anchor.publisher.AnchorRecord;
import com.carvetrace.verify.tsa.TsaAnchorService;
import com.carvetrace.verify.tsa.TsaClient;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * Auto-configures the TSA anchor scheduler when {@code carvetrace.tsa.enabled=true} and at least
 * one provider is configured.
 *
 * <p>The scheduler uses a private {@link ScheduledExecutorService} (no {@code @EnableScheduling}
 * required), starts on bean initialization, and shuts down cleanly on context close.
 *
 * <p>The scheduler depends on a {@code Supplier&lt;byte[]&gt;} bean named
 * {@code carveTraceChainHeadSupplier} that the application provides ; without it the autoconfig
 * registers nothing (consistent with the v0.1.1 lazy wiring pattern).
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveTsaProperties.class)
@ConditionalOnProperty(prefix = "carvetrace.tsa", name = "enabled", havingValue = "true")
public class CarveTsaAutoConfiguration {

    private static final Logger LOG = Logger.getLogger(CarveTsaAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean
    public TsaClient carveTraceTsaClient(CarveTsaProperties props) {
        TsaClient.Builder b = TsaClient.builder();
        for (CarveTsaProperties.ProviderProperties p : props.providers()) {
            b.addProvider(p.name(), p.url());
        }
        return b.build();
    }

    @Bean
    @ConditionalOnMissingBean
    public TsaAnchorService carveTraceTsaAnchorService(
            TsaClient client,
            CarveTsaProperties props,
            @Qualifier("carveTraceChainHeadSupplier") @Lazy Supplier<byte[]> headSupplier)
            throws IOException {
        Path dir = props.anchorsDir() != null
                ? props.anchorsDir()
                : Path.of(System.getProperty("java.io.tmpdir"), "carvetrace-tsa-anchors");
        return new TsaAnchorService(client, headSupplier, dir);
    }

    @Bean
    @ConditionalOnMissingBean(TsaAnchorChainEmitter.class)
    @ConditionalOnProperty(
            prefix = "carvetrace.tsa",
            name = "mode",
            havingValue = "chain")
    public TsaAnchorChainEmitter carveTraceTsaAnchorChainEmitter(TsaClient client) {
        return new TsaAnchorChainEmitter(client);
    }

    @Bean
    public TsaAnchorScheduler carveTraceTsaAnchorScheduler(
            TsaAnchorService service,
            CarveTsaProperties props,
            ObjectProvider<MeterRegistry> meterRegistry,
            ApplicationEventPublisher events,
            ObjectProvider<ConfigurableApplicationContext> appContext,
            ObjectProvider<TsaAnchorChainEmitter> chainEmitter,
            ObjectProvider<ProducerContext> producerContext,
            ObjectProvider<AnchorPublisher> anchorPublisher) {
        return new TsaAnchorScheduler(
                service,
                props,
                meterRegistry.getIfAvailable(SimpleMeterRegistry::new),
                events,
                appContext.getIfAvailable(),
                chainEmitter.getIfAvailable(),
                producerContext.getIfAvailable(),
                anchorPublisher.getIfAvailable());
    }

    /**
     * v0.2.x — TSA health indicator exposed at /actuator/health/tsa. Conditional on Spring Boot
     * Actuator being on the runtime classpath (the starter's existing actuator integration
     * keeps actuator types optional).
     */
    @Bean
    @ConditionalOnMissingBean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.boot.actuate.health.HealthIndicator")
    public TsaHealthIndicator tsaHealthIndicator(TsaAnchorScheduler scheduler) {
        return new TsaHealthIndicator(scheduler);
    }

    /**
     * v0.2.11 — TSA scheduler status REST endpoint. Mirrors the v0.2.10 anchor-publisher-status
     * surface. Wired only when Spring MVC is on the classpath ; same conditional pattern as the
     * outbox-integrity and anchor-publisher REST controllers.
     */
    @Bean
    @ConditionalOnMissingBean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.web.bind.annotation.RestController")
    public TsaSchedulerStatusController carveTraceTsaSchedulerStatusController(
            TsaAnchorScheduler scheduler) {
        return new TsaSchedulerStatusController(scheduler);
    }

    /**
     * Owns the ScheduledExecutorService and bridges it to TsaAnchorService.anchor().
     *
     * <p>v0.2.9 — tracks consecutive failures and gap since last success ; on threshold cross,
     * publishes a {@link TsaAnchorEscalationEvent} and optionally closes the application context
     * per {@link CarveTsaProperties.OnEscalation}.
     */
    public static class TsaAnchorScheduler implements InitializingBean, DisposableBean {
        private final TsaAnchorService service;
        private final CarveTsaProperties props;
        private final ApplicationEventPublisher events;
        private final ConfigurableApplicationContext appContext;
        // v0.2.5 — when both chainEmitter AND producerContext are wired, the scheduler writes
        // anchors as chain events instead of .tsaa files. Falls back to the legacy .tsaa path
        // when either dep is absent.
        private final TsaAnchorChainEmitter chainEmitter;
        private final ProducerContext producerContext;
        // v0.2.7 — optional. When present, every successful chain-mode anchor write is fanned
        // out to the configured external publishers (S3 / webhook / file / etc.). The chain is
        // the primary truth ; the publisher is the "two-out-of-two compromise needed" defense
        // layer for scenario 5.
        private final AnchorPublisher anchorPublisher;
        private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
        private final AtomicReference<Instant> lastSuccessfulAnchorAt = new AtomicReference<>();
        private final Counter escalationConsecutiveCounter;
        private final Counter escalationStalenessCounter;
        private ScheduledExecutorService exec;

        public TsaAnchorScheduler(TsaAnchorService service, java.time.Duration interval) {
            this(
                    service,
                    new CarveTsaProperties(
                            true, interval, null, java.util.List.of(), null, null),
                    new SimpleMeterRegistry(),
                    null,
                    null,
                    null,
                    null,
                    null);
        }

        /** v0.2.x — accessor for the health indicator. */
        public int consecutiveFailures() {
            return consecutiveFailures.get();
        }

        /** v0.2.x — accessor for the health indicator. {@code null} if no anchor has succeeded. */
        public Instant lastSuccessfulAnchorAt() {
            return lastSuccessfulAnchorAt.get();
        }

        /** v0.2.x — accessor for the configured failure policy (the indicator reads thresholds). */
        public CarveTsaProperties.FailurePolicy failurePolicy() {
            return props.failurePolicy();
        }

        public TsaAnchorScheduler(
                TsaAnchorService service,
                CarveTsaProperties props,
                MeterRegistry meterRegistry,
                ApplicationEventPublisher events,
                ConfigurableApplicationContext appContext) {
            this(service, props, meterRegistry, events, appContext, null, null, null);
        }

        public TsaAnchorScheduler(
                TsaAnchorService service,
                CarveTsaProperties props,
                MeterRegistry meterRegistry,
                ApplicationEventPublisher events,
                ConfigurableApplicationContext appContext,
                TsaAnchorChainEmitter chainEmitter,
                ProducerContext producerContext) {
            this(
                    service,
                    props,
                    meterRegistry,
                    events,
                    appContext,
                    chainEmitter,
                    producerContext,
                    null);
        }

        public TsaAnchorScheduler(
                TsaAnchorService service,
                CarveTsaProperties props,
                MeterRegistry meterRegistry,
                ApplicationEventPublisher events,
                ConfigurableApplicationContext appContext,
                TsaAnchorChainEmitter chainEmitter,
                ProducerContext producerContext,
                AnchorPublisher anchorPublisher) {
            this.service = service;
            this.props = props;
            this.events = events;
            this.appContext = appContext;
            this.chainEmitter = chainEmitter;
            this.producerContext = producerContext;
            this.anchorPublisher = anchorPublisher;
            this.escalationConsecutiveCounter =
                    Counter.builder("carvetrace_tsa_anchor_escalation_total")
                            .tag("reason", "consecutive_failures")
                            .register(meterRegistry);
            this.escalationStalenessCounter =
                    Counter.builder("carvetrace_tsa_anchor_escalation_total")
                            .tag("reason", "staleness")
                            .register(meterRegistry);
            Gauge.builder(
                            "carvetrace_tsa_anchor_consecutive_failures",
                            consecutiveFailures,
                            AtomicInteger::doubleValue)
                    .register(meterRegistry);
            Gauge.builder(
                            "carvetrace_tsa_anchor_gap_seconds",
                            this,
                            self -> {
                                Instant last = self.lastSuccessfulAnchorAt.get();
                                return last == null
                                        ? Double.POSITIVE_INFINITY
                                        : Duration.between(last, Instant.now()).toMillis() / 1000.0;
                            })
                    .register(meterRegistry);
        }

        @Override
        public void afterPropertiesSet() {
            exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "carvetrace-tsa-anchor");
                t.setDaemon(true);
                return t;
            });
            long ms = Math.max(1000, props.anchorInterval().toMillis());
            exec.scheduleAtFixedRate(this::tick, ms, ms, TimeUnit.MILLISECONDS);
            LOG.info(
                    "CarveTrace TSA anchor scheduler started (interval="
                            + props.anchorInterval()
                            + ", on-escalation="
                            + props.failurePolicy().onEscalation()
                            + ")");
        }

        /** Visible for tests. */
        void tick() {
            try {
                if (chainEmitter != null && producerContext != null) {
                    CarveEvent written = chainEmitter.emit(producerContext);
                    publishExternal(written);
                } else {
                    service.anchor();
                }
                consecutiveFailures.set(0);
                lastSuccessfulAnchorAt.set(Instant.now());
            } catch (Exception e) {
                int failures = consecutiveFailures.incrementAndGet();
                LOG.log(
                        Level.WARNING,
                        "TSA anchor failed (will retry next interval ; consecutive="
                                + failures
                                + "): "
                                + e.getMessage());
                if (failures >= props.failurePolicy().maxConsecutiveFailures()) {
                    escalate(TsaAnchorEscalationEvent.Reason.CONSECUTIVE_FAILURES, failures);
                }
            }
            // Staleness check fires even when the current tick succeeds — covers the case where
            // earlier failures left a large gap and the operator wants alerting on it.
            Instant last = lastSuccessfulAnchorAt.get();
            if (last != null) {
                Duration gap = Duration.between(last, Instant.now());
                if (gap.compareTo(props.failurePolicy().gapAlertThreshold()) > 0) {
                    escalate(TsaAnchorEscalationEvent.Reason.STALENESS, consecutiveFailures.get());
                }
            }
        }

        private void escalate(TsaAnchorEscalationEvent.Reason reason, int failures) {
            Instant last = lastSuccessfulAnchorAt.get();
            Duration gap = last == null ? Duration.ZERO : Duration.between(last, Instant.now());
            CarveTsaProperties.OnEscalation policy = props.failurePolicy().onEscalation();
            if (reason == TsaAnchorEscalationEvent.Reason.CONSECUTIVE_FAILURES) {
                escalationConsecutiveCounter.increment();
            } else {
                escalationStalenessCounter.increment();
            }
            String msg =
                    "TSA anchor escalation : reason="
                            + reason
                            + " consecutiveFailures="
                            + failures
                            + " gap="
                            + gap;
            switch (policy) {
                case WARN -> LOG.severe(msg);
                case PUBLISH -> LOG.info(msg);
                case HALT -> LOG.severe(msg + " — closing ApplicationContext (HALT mode)");
            }
            if (events != null) {
                events.publishEvent(
                        new TsaAnchorEscalationEvent(this, reason, failures, last, gap));
            }
            if (policy == CarveTsaProperties.OnEscalation.HALT && appContext != null) {
                appContext.close();
            }
        }

        @Override
        public void destroy() {
            if (exec != null) exec.shutdownNow();
        }

        /**
         * v0.2.7 — fan out the just-written anchor event to the configured external publishers.
         * Failure here NEVER aborts the chain write — the chain is already authoritative ; the
         * external publication is the "two-out-of-two compromise needed" defense layer.
         */
        private void publishExternal(CarveEvent anchorEvent) {
            if (anchorPublisher == null) return;
            try {
                LifecycleEvent lc = LifecycleEvent.parseFrom(anchorEvent.payload());
                if (!lc.hasExternalTimeAnchor()) {
                    LOG.log(
                            Level.WARNING,
                            "anchor event payload missing ExternalTimeAnchor — skipping publish");
                    return;
                }
                ExternalTimeAnchor anchor = lc.getExternalTimeAnchor();
                AnchorRecord record =
                        new AnchorRecord(
                                anchorEvent.hlc(),
                                Instant.ofEpochMilli(anchor.getAnchoredHlc()),
                                anchor.getAnchoredChainHash().toByteArray(),
                                anchor.getTsaIdentity(),
                                anchor.getRfc3161Token().toByteArray(),
                                producerContext != null ? producerContext.producerId() : "unknown");
                anchorPublisher.publish(record);
            } catch (Exception e) {
                LOG.log(
                        Level.WARNING,
                        "external anchor publisher failed (chain anchor is still authoritative): "
                                + e.getMessage(),
                        e);
            }
        }
    }
}
