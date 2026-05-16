/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Tests for {@link CarveProperties} kebab-case binding from Spring's environment (D47.4.2,
 * prompt 09.11.0a Phase 5). Skeletal — exercises representative property paths and the
 * default fall-through.
 */
class CarvePropertiesTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(EnablePropsConfig.class);

    @Test
    void kebabCaseBindingProducesExpectedRecord() {
        runner.withPropertyValues(
                        "carvetrace.signing.type=software",
                        "carvetrace.signing.key-path=/var/carvetrace/producer-key.pem",
                        "carvetrace.store.mode=embedded",
                        "carvetrace.store.embedded-data-dir=/var/carvetrace/data",
                        "carvetrace.consumer.reorder-buffer-ttl=PT5M",
                        "carvetrace.runtime-mode=REFLECTION")
                .run(
                        ctx -> {
                            CarveProperties props = ctx.getBean(CarveProperties.class);
                            assertThat(props.signing().type()).isEqualTo("software");
                            assertThat(props.signing().keyPath())
                                    .isEqualTo(Path.of("/var/carvetrace/producer-key.pem"));
                            assertThat(props.store().mode()).isEqualTo("embedded");
                            assertThat(props.store().embeddedDataDir())
                                    .isEqualTo(Path.of("/var/carvetrace/data"));
                            assertThat(props.consumer().reorderBufferTtl())
                                    .isEqualTo(Duration.ofMinutes(5));
                            assertThat(props.runtimeMode())
                                    .isEqualTo(CarveProperties.RuntimeMode.REFLECTION);
                        });
    }

    @Test
    void defaultsAppliedWhenNothingConfigured() {
        runner.run(
                ctx -> {
                    CarveProperties props = ctx.getBean(CarveProperties.class);
                    // The compact constructor fills in all sub-records.
                    assertThat(props.signing()).isNotNull();
                    assertThat(props.store()).isNotNull();
                    assertThat(props.consumer()).isNotNull();
                    assertThat(props.runtimeMode())
                            .isEqualTo(CarveProperties.RuntimeMode.REFLECTION);
                    assertThat(props.signing().type()).isEqualTo("software");
                    assertThat(props.store().mode()).isEqualTo("embedded");
                });
    }

    @Test
    void pkcs11PropertiesBindFromKebabCaseYaml() {
        // D52 / 09.16: verify the existing Pkcs11Properties record binds from the
        // application.yml-style kebab-case property paths that the auto-configuration
        // expects. This is a binding test only — the SDK call is exercised separately.
        runner.withPropertyValues(
                        "carvetrace.signing.type=pkcs11",
                        "carvetrace.signing.pkcs11.config-path=/usr/lib/softhsm/libsofthsm2.so",
                        "carvetrace.signing.pkcs11.token-label=carvetrace-test",
                        "carvetrace.signing.pkcs11.key-alias=carvetrace-producer-key",
                        "carvetrace.signing.pkcs11.pin-env-var=HSM_PIN")
                .run(
                        ctx -> {
                            CarveProperties props = ctx.getBean(CarveProperties.class);
                            assertThat(props.signing().type()).isEqualTo("pkcs11");
                            assertThat(props.signing().pkcs11()).isNotNull();
                            assertThat(props.signing().pkcs11().configPath())
                                    .isEqualTo("/usr/lib/softhsm/libsofthsm2.so");
                            assertThat(props.signing().pkcs11().tokenLabel())
                                    .isEqualTo("carvetrace-test");
                            assertThat(props.signing().pkcs11().keyAlias())
                                    .isEqualTo("carvetrace-producer-key");
                            assertThat(props.signing().pkcs11().pinEnvVar())
                                    .isEqualTo("HSM_PIN");
                        });
    }

    @Test
    void runtimeModeAcceptsAnnotationProcessing() {
        runner.withPropertyValues("carvetrace.runtime-mode=ANNOTATION_PROCESSING")
                .run(
                        ctx -> {
                            CarveProperties props = ctx.getBean(CarveProperties.class);
                            assertThat(props.runtimeMode())
                                    .isEqualTo(CarveProperties.RuntimeMode.ANNOTATION_PROCESSING);
                        });
    }

    @EnableConfigurationProperties(CarveProperties.class)
    static class EnablePropsConfig {}
}
