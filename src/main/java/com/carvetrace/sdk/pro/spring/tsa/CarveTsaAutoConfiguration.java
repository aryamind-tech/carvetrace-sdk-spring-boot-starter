/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.verify.tsa.TsaAnchorService;
import com.carvetrace.verify.tsa.TsaClient;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
    public TsaAnchorScheduler carveTraceTsaAnchorScheduler(
            TsaAnchorService service, CarveTsaProperties props) {
        return new TsaAnchorScheduler(service, props.anchorInterval());
    }

    /** Owns the ScheduledExecutorService and bridges it to TsaAnchorService.anchor(). */
    public static class TsaAnchorScheduler implements InitializingBean, DisposableBean {
        private final TsaAnchorService service;
        private final java.time.Duration interval;
        private ScheduledExecutorService exec;

        public TsaAnchorScheduler(TsaAnchorService service, java.time.Duration interval) {
            this.service = service;
            this.interval = interval;
        }

        @Override
        public void afterPropertiesSet() {
            exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "carvetrace-tsa-anchor");
                t.setDaemon(true);
                return t;
            });
            long ms = Math.max(1000, interval.toMillis());
            exec.scheduleAtFixedRate(() -> {
                try {
                    service.anchor();
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "TSA anchor failed (will retry next interval): "
                            + e.getMessage());
                }
            }, ms, ms, TimeUnit.MILLISECONDS);
            LOG.info("CarveTrace TSA anchor scheduler started (interval=" + interval + ")");
        }

        @Override
        public void destroy() {
            if (exec != null) exec.shutdownNow();
        }
    }
}
