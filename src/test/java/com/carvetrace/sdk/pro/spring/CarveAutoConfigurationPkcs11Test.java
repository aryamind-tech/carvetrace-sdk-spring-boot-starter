/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * D52 / 09.16 wiring tests for the PKCS#11 branch in {@link CarveAutoConfiguration#loadKeyMaterial}.
 * Pure validation-path coverage — no SunPKCS11 provider is instantiated. End-to-end SoftHSM2
 * coverage lives in {@code carvetrace-sdk-java-core}'s gated test suite.
 */
class CarveAutoConfigurationPkcs11Test {

    @Test
    void rejectsMissingPkcs11Block() {
        CarveProperties props =
                new CarveProperties(
                        new CarveProperties.SigningProperties("pkcs11", null, null),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> CarveAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requires the carvetrace.signing.pkcs11 block");
    }

    @Test
    void rejectsBlankConfigPath() {
        CarveProperties props =
                new CarveProperties(
                        new CarveProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new CarveProperties.Pkcs11Properties("", "label", "alias", "PIN")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> CarveAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("config-path");
    }

    @Test
    void rejectsBlankAlias() {
        CarveProperties props =
                new CarveProperties(
                        new CarveProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new CarveProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "  ", "PIN")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> CarveAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("key-alias");
    }

    @Test
    void rejectsBlankPinEnvVar() {
        CarveProperties props =
                new CarveProperties(
                        new CarveProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new CarveProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "alias", "")),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> CarveAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pin-env-var");
    }

    @Test
    void rejectsUnsetPinEnvVar() {
        String unsetEnv = "CARVETRACE_PROPS_TEST_DEFINITELY_UNSET_" + System.nanoTime();
        CarveProperties props =
                new CarveProperties(
                        new CarveProperties.SigningProperties(
                                "pkcs11",
                                null,
                                new CarveProperties.Pkcs11Properties(
                                        "/usr/lib/lib.so", "label", "alias", unsetEnv)),
                        null,
                        null,
                        null);
        assertThatThrownBy(() -> CarveAutoConfiguration.loadKeyMaterial(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(unsetEnv);
    }
}
