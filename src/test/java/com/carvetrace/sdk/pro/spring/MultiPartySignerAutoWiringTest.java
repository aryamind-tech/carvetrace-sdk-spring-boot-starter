/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.carvetrace.sdk.annotations.MultiPartySigner;
import com.carvetrace.sdk.multiparty.MultiPartyEventSigner;
import com.carvetrace.sdk.pro.multiparty.MultiPartySignerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * F-STORE-QUERY-ERGONOMICS item 15 — verifies that the
 * {@link CarveAutoConfiguration#carvetraceMultiPartySignerRegistry} bean factory discovers beans
 * annotated with {@link MultiPartySigner} and registers them under their declared aliases.
 *
 * <p>The test invokes the bean factory directly on a minimal {@code
 * AnnotationConfigApplicationContext} that contains only the signer beans + the bean factory
 * method — avoids the full {@code CarveAutoConfiguration} startup (which requires signing-key
 * properties not relevant to this unit's contract).
 */
class MultiPartySignerAutoWiringTest {

    @Test
    void registersAnnotatedSignerBeansByAlias() {
        try (AnnotationConfigApplicationContext ctx =
                new AnnotationConfigApplicationContext(SignersConfig.class)) {
            MultiPartySignerRegistry registry =
                    new CarveAutoConfiguration().carvetraceMultiPartySignerRegistry(ctx);
            assertThat(registry.require("auditor")).isInstanceOf(AuditorSigner.class);
            assertThat(registry.require("treasurer")).isInstanceOf(TreasurerSigner.class);
        }
    }

    @Test
    void requireUnknownAliasThrows() {
        try (AnnotationConfigApplicationContext ctx =
                new AnnotationConfigApplicationContext(SignersConfig.class)) {
            MultiPartySignerRegistry registry =
                    new CarveAutoConfiguration().carvetraceMultiPartySignerRegistry(ctx);
            assertThatThrownBy(() -> registry.require("not-a-real-alias"))
                    .isInstanceOf(com.carvetrace.sdk.pro.multiparty.MultiPartyTimeoutException.class)
                    .hasMessageContaining("not-a-real-alias");
        }
    }

    @Test
    void emptyContextProducesEmptyRegistry() {
        try (AnnotationConfigApplicationContext ctx =
                new AnnotationConfigApplicationContext()) {
            ctx.refresh();
            MultiPartySignerRegistry registry =
                    new CarveAutoConfiguration().carvetraceMultiPartySignerRegistry(ctx);
            assertThat(registry.registered()).isEmpty();
        }
    }

    @Test
    void nonSignerBeanWithAnnotationFailsFast() {
        try (AnnotationConfigApplicationContext ctx =
                new AnnotationConfigApplicationContext(MisannotatedConfig.class)) {
            assertThatThrownBy(
                            () -> new CarveAutoConfiguration().carvetraceMultiPartySignerRegistry(ctx))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("must implement");
        }
    }

    @Configuration
    static class SignersConfig {
        @Bean
        AuditorSigner auditorSigner() {
            return new AuditorSigner();
        }

        @Bean
        TreasurerSigner treasurerSigner() {
            return new TreasurerSigner();
        }
    }

    @Configuration
    static class MisannotatedConfig {
        @Bean
        BogusNonSigner bogus() {
            return new BogusNonSigner();
        }
    }

    /** Auditor stand-in. */
    @MultiPartySigner(alias = "auditor")
    static final class AuditorSigner implements MultiPartyEventSigner {
        @Override
        public byte[] signAsSigner(byte[] preimage) {
            return new byte[64];
        }

        @Override
        public byte[] signerFingerprint() {
            byte[] fp = new byte[32];
            java.util.Arrays.fill(fp, (byte) 0xAA);
            return fp;
        }
    }

    /** Treasurer stand-in. */
    @MultiPartySigner(alias = "treasurer")
    static final class TreasurerSigner implements MultiPartyEventSigner {
        @Override
        public byte[] signAsSigner(byte[] preimage) {
            return new byte[64];
        }

        @Override
        public byte[] signerFingerprint() {
            byte[] fp = new byte[32];
            java.util.Arrays.fill(fp, (byte) 0xBB);
            return fp;
        }
    }

    /** Carries the annotation but does NOT implement MultiPartyEventSigner — should fail fast. */
    @MultiPartySigner(alias = "bogus")
    static final class BogusNonSigner {}
}
