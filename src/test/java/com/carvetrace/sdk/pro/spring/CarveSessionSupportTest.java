/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import com.carvetrace.sdk.pii.EnvPseudonymKeyStore;
import com.carvetrace.sdk.pii.HmacPseudonymizer;
import com.carvetrace.sdk.pii.Pseudonymizer;
import com.carvetrace.sdk.pii.PseudonymKeyStore;
import com.carvetrace.sdk.pii.runtime.PiiAwareWrite;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class CarveSessionSupportTest {

    @Configuration(proxyBeanMethods = false)
    static class TestKeyStoreConfig {
        @Bean
        PseudonymKeyStore keyStore() {
            byte[] key = "0123456789abcdef0123456789abcdef".getBytes();
            return new EnvPseudonymKeyStore("k", Map.of(
                    "CARVETRACE_PII_KEY_K", Base64.getEncoder().encodeToString(key)));
        }
    }

    @Test
    void pseudonymizer_bean_wired_when_keystore_present() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TestKeyStoreConfig.class, CarveSessionSupport.class);
            ctx.refresh();
            Pseudonymizer p = ctx.getBean(Pseudonymizer.class);
            assertInstanceOf(HmacPseudonymizer.class, p);
            assertEquals("k", p.keyId());
        }
    }

    @Test
    void pii_aware_write_bean_wired_when_pseudonymizer_present() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TestKeyStoreConfig.class, CarveSessionSupport.class);
            ctx.refresh();
            PiiAwareWrite w = ctx.getBean(PiiAwareWrite.class);
            assertNotNull(w);
        }
    }

    @Test
    void no_pseudonymizer_when_keystore_missing() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(CarveSessionSupport.class);
            ctx.refresh();
            assertEquals(0, ctx.getBeansOfType(Pseudonymizer.class).size());
        }
    }
}
