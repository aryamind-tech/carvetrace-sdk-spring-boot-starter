/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import com.carvetrace.protocol.event.CarveEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.PublicKey;
import java.util.Iterator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configures the v0.2.4 chain self-verification machinery. Activates when
 * {@code carvetrace.integrity.enabled=true} (default) AND an application-supplied
 * {@code Supplier<Iterator<CarveEvent>>} bean qualified {@code carveTraceChainEventsSupplier} is
 * present. Without the supplier the autoconfig logs an INFO line and registers nothing — same
 * graceful pattern as the TSA autoconfig.
 *
 * <p>See {@link ChainIntegrityChecker}'s class-level Javadoc for the rationale on why the supplier
 * pattern is used instead of injecting {@code ProducerContext}.
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveIntegrityProperties.class)
@ConditionalOnProperty(
        prefix = "carvetrace.integrity",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class CarveIntegrityAutoConfiguration {

    private static final Logger LOG =
            Logger.getLogger(CarveIntegrityAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(name = "carveTraceChainEventsSupplier")
    public ChainIntegrityChecker carveTraceChainIntegrityChecker(
            @Qualifier("carveTraceChainEventsSupplier")
                    Supplier<Iterator<CarveEvent>> chainEventsSupplier,
            ObjectProvider<MeterRegistry> meterRegistry,
            ApplicationEventPublisher publisher,
            @Qualifier("carveTraceMultiPartyKeyResolver")
                    ObjectProvider<Function<byte[], PublicKey>> keyResolver) {
        MeterRegistry mr = meterRegistry.getIfAvailable(SimpleMeterRegistry::new);
        // v0.2.6 — optional. When the application supplies a key resolver bean qualified
        // carveTraceMultiPartyKeyResolver, the checker re-verifies multi-party signatures
        // on the events it walks. Without the bean, multi-party verification is silently
        // skipped (the v0.2.4 surface).
        return new ChainIntegrityChecker(
                chainEventsSupplier, mr, publisher, keyResolver.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public IntegrityStateStore carveTraceIntegrityStateStore() {
        return new InMemoryIntegrityStateStore();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(ChainIntegrityChecker.class)
    public ChainIntegrityScheduler carveTraceChainIntegrityScheduler(
            ChainIntegrityChecker checker,
            CarveIntegrityProperties props,
            ConfigurableApplicationContext applicationContext,
            IntegrityStateStore stateStore) {
        return new ChainIntegrityScheduler(checker, props, applicationContext, stateStore);
    }
}
