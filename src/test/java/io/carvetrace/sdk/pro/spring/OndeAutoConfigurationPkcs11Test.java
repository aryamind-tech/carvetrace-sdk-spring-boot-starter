/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Onde commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package io.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * D52 / 09.16 wiring tests for the PKCS#11 branch in {@link OndeAutoConfiguration#loadKeyMaterial}.
 * Pure validation-path coverage — no SunPKCS11 provider is instantiated. End-to-end SoftHSM2
 * coverage lives in {@code onde-sdk-java-core}'s gated test suite.
 */
class OndeAutoConfigurationPkcs11Test {

    @Test
    void rejectsMissingPkcs11Block() {
        OndeProperties props =
                new OndeProperties(
                        new OndeProperties.SigningProperties("pkcs11", null, null),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> OndeAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requires the onde.signing.pkcs11 block");
    }

    @Test
    void rejectsBlankConfigPath() {
        OndeProperties props =
                new OndeProperties(
                        new OndeProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new OndeProperties.Pkcs11Properties("", "label", "alias", "PIN")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> OndeAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("config-path");
    }

    @Test
    void rejectsBlankAlias() {
        OndeProperties props =
                new OndeProperties(
                        new OndeProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new OndeProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "  ", "PIN")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> OndeAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("key-alias");
    }

    @Test
    void rejectsBlankPinEnvVar() {
        OndeProperties props =
                new OndeProperties(
                        new OndeProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new OndeProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "alias", "")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> OndeAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pin-env-var");
    }

    @Test
    void rejectsUnsetPinEnvVar() {
        String unsetEnv = "ONDE_PROPS_TEST_DEFINITELY_UNSET_" + System.nanoTime();
        OndeProperties props =
                new OndeProperties(
                        new OndeProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new OndeProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "alias", unsetEnv)),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> OndeAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(unsetEnv);
    }
}
