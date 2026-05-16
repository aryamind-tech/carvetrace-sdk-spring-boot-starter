/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring;

import com.carvetrace.sdk.oversight.OversightEmitter;
import com.carvetrace.sdk.pii.runtime.PiiAwareWrite;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.carvetrace.sdk.pii.PseudonymKeyStore;
import com.carvetrace.sdk.pro.producer.EventProducer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring auto-configuration for the REPACKAGING.FULL Round 2 APIs : OversightEmitter
 * (Step 22), PiiAwareWrite (Step 26), and the default Pseudonymizer wiring.
 *
 * <p>Beans are conditional : if the application defines its own {@code Pseudonymizer} or
 * {@code OversightEmitter}, the auto-config defers. CarveSession is intentionally NOT
 * auto-wired as a bean (it's a per-batch-run resource, not a singleton).
 */
@Configuration(proxyBeanMethods = false)
public class CarveSessionSupport {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(PseudonymKeyStore.class)
    public Pseudonymizer carvePseudonymizer(PseudonymKeyStore keyStore) {
        return new HmacPseudonymizer(keyStore);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(Pseudonymizer.class)
    public PiiAwareWrite carvePiiAwareWrite(Pseudonymizer p) {
        return new PiiAwareWrite(p);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(EventProducer.class)
    public OversightEmitter carveOversightEmitter(EventProducer producer) {
        return new OversightEmitter(producer);
    }
}
