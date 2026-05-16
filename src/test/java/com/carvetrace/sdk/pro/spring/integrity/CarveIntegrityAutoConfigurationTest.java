/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.event.CarveEvent;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class CarveIntegrityAutoConfigurationTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(CarveIntegrityAutoConfiguration.class));

    @Test
    void registersBeansWhenSupplierBeanPresent() {
        runner.withUserConfiguration(SupplierConfig.class)
                .run(
                        ctx -> {
                            assertThat(ctx).hasSingleBean(ChainIntegrityChecker.class);
                            assertThat(ctx).hasSingleBean(ChainIntegrityScheduler.class);
                        });
    }

    @Test
    void registersNothingWhenSupplierBeanAbsent() {
        runner.run(
                ctx -> {
                    assertThat(ctx).doesNotHaveBean(ChainIntegrityChecker.class);
                    assertThat(ctx).doesNotHaveBean(ChainIntegrityScheduler.class);
                });
    }

    @Test
    void registersNothingWhenDisabled() {
        runner.withPropertyValues("carvetrace.integrity.enabled=false")
                .withUserConfiguration(SupplierConfig.class)
                .run(
                        ctx -> {
                            assertThat(ctx).doesNotHaveBean(ChainIntegrityChecker.class);
                            assertThat(ctx).doesNotHaveBean(ChainIntegrityScheduler.class);
                        });
    }

    @Configuration
    static class SupplierConfig {
        @Bean(name = "carveTraceChainEventsSupplier")
        public Supplier<Iterator<CarveEvent>> supplier() {
            return () -> List.<CarveEvent>of().iterator();
        }
    }
}
