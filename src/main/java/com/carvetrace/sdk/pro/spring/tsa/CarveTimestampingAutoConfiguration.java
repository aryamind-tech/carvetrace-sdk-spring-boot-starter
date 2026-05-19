/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.verify.tsa.TsaClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — Spring Boot auto-configuration for the v0.4
 * cadence-configurable RFC 3161 TSA scheduler.
 *
 * <p>Wires :
 *
 * <ul>
 *   <li>{@link CarveTimestampingProperties} — bound from {@code carvetrace.timestamping.tsa.*}
 *   <li>{@link CarveTimestampingPropertiesValidator} — fails the Spring context at startup if
 *       the config is invalid (rules in §1.4 of PROMPT_00)
 *   <li>{@link TsaClient} — default RFC 3161 client built from the provider list ; operator may
 *       override with their own bean
 *   <li>{@link Clock} — defaults to {@link Clock#systemUTC()} ; tests override
 *   <li>{@link TsaAnchorStore} — defaults to {@link TsaAnchorStore#NO_OP} with a startup WARN ;
 *       Phase 4 ships {@code RocksDbTsaAnchorStore} as a registered alternative
 *   <li>{@link TsaScheduler} — the lifecycle bean ; only ticks when cadence != ON_REPORT_ONLY
 * </ul>
 *
 * <p>The chain-head + chain-seq suppliers are injected lazily via {@code ObjectProvider} so the
 * scheduler degrades to "running but not anchoring" if no producer is wired (consistent with
 * {@link com.carvetrace.sdk.pro.spring.tsa.ots.CarveOtsUpgradeAutoConfiguration}).
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveTimestampingProperties.class)
@ConditionalOnProperty(
        prefix = "carvetrace.timestamping.tsa",
        name = "enabled",
        havingValue = "true")
public class CarveTimestampingAutoConfiguration {

    @Bean
    public CarveTimestampingPropertiesValidator carveTimestampingPropertiesValidator(
            CarveTimestampingProperties props) {
        return new CarveTimestampingPropertiesValidator(props);
    }

    @Bean
    @ConditionalOnMissingBean
    public Clock carveTimestampingClock() {
        return Clock.systemUTC();
    }

    /**
     * Default {@link TsaAnchorStore} : a RocksDB-backed persistent store at the operator-
     * configured path. Only wired when {@code rocksdbjni} is on the classpath AND the operator
     * has set {@code carvetrace.timestamping.tsa.anchors-dir}. Without either, the scheduler
     * falls back to {@link TsaAnchorStore#NO_OP} with a startup WARN — paid tokens would be
     * lost in that mode, see {@link RocksDbTsaAnchorStore} class javadoc.
     */
    @Bean
    @ConditionalOnMissingBean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(name = "org.rocksdb.RocksDB")
    public TsaAnchorStore carveTimestampingTsaAnchorStore(CarveTimestampingProperties props)
            throws java.io.IOException {
        if (props.anchorsDir() == null) {
            return TsaAnchorStore.NO_OP;
        }
        return RocksDbTsaAnchorStore.open(props.anchorsDir());
    }

    @Bean
    @ConditionalOnMissingBean
    public TsaClient carveTimestampingTsaClient(CarveTimestampingProperties props) {
        TsaClient.Builder b = TsaClient.builder().timeout(props.timeout());
        for (CarveTimestampingProperties.ProviderEndpoint p : props.providers()) {
            b.addProvider(p.name(), p.url());
        }
        return b.build();
    }

    /**
     * Default {@link TsaTokenSource} that delegates to the configured {@link TsaClient}. Tests
     * provide their own bean ; operators can override to add metrics, additional logging, or
     * custom failover strategies.
     */
    @Bean
    @ConditionalOnMissingBean
    public TsaTokenSource carveTimestampingTsaTokenSource(TsaClient tsaClient) {
        return tsaClient::requestToken;
    }

    @Bean
    public TsaScheduler carveTimestampingTsaScheduler(
            CarveTimestampingProperties props,
            ObjectProvider<TsaAnchorStore> store,
            @Qualifier("carveTraceChainHeadSupplier") @Lazy
                    ObjectProvider<Supplier<byte[]>> chainHeadSupplier,
            @Qualifier("carveTraceChainSeqSupplier") @Lazy
                    ObjectProvider<Supplier<Long>> chainSeqSupplier,
            Clock clock,
            TsaTokenSource tokenSource,
            ObjectProvider<MeterRegistry> meterRegistry) {
        return new TsaScheduler(
                props,
                store.getIfAvailable(() -> TsaAnchorStore.NO_OP),
                chainHeadSupplier.getIfAvailable(),
                chainSeqSupplier.getIfAvailable(),
                clock,
                tokenSource,
                meterRegistry.getIfAvailable());
    }

    /**
     * Default chain-seq supplier when the producer didn't wire one. Returns -1 (empty chain
     * sentinel) so the scheduler still ticks but writes anchors with covers_chain_seq_to = -1
     * — visible in logs as "chain not yet initialized" without crashing.
     *
     * <p>Producers that want correct {@code covers_chain_seq_to} values MUST provide their own
     * {@code @Bean(name = "carveTraceChainSeqSupplier") Supplier<Long>} that reads from their
     * {@code RocksDbChainHeadStore.getHead().producerSeq()}.
     */
    @Bean(name = "carveTraceChainSeqSupplier")
    @ConditionalOnMissingBean(name = "carveTraceChainSeqSupplier")
    public Supplier<Long> defaultChainSeqSupplier() {
        return () -> -1L;
    }

    /** Convenience constant : the operator-facing prefix. */
    public static final String PROPERTIES_PREFIX = "carvetrace.timestamping.tsa";

    /** Convenience : minimum sane timeout to avoid trivial misconfigurations. */
    public static final Duration MIN_TIMEOUT = Duration.ofSeconds(1);
}
