/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Onde commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package io.carvetrace.sdk.pro.spring;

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
                        "onde.signing.type=software",
                        "onde.signing.key-path=/var/onde/producer-key.pem",
                        "onde.store.mode=embedded",
                        "onde.store.embedded-data-dir=/var/onde/data",
                        "onde.consumer.reorder-buffer-ttl=PT5M",
                        "onde.runtime-mode=REFLECTION")
                .run(
                        ctx -> {
                            CarveProperties props = ctx.getBean(CarveProperties.class);
                            assertThat(props.signing().type()).isEqualTo("software");
                            assertThat(props.signing().keyPath())
                                    .isEqualTo(Path.of("/var/onde/producer-key.pem"));
                            assertThat(props.store().mode()).isEqualTo("embedded");
                            assertThat(props.store().embeddedDataDir())
                                    .isEqualTo(Path.of("/var/onde/data"));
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
                        "onde.signing.type=pkcs11",
                        "onde.signing.pkcs11.config-path=/usr/lib/softhsm/libsofthsm2.so",
                        "onde.signing.pkcs11.token-label=onde-test",
                        "onde.signing.pkcs11.key-alias=onde-producer-key",
                        "onde.signing.pkcs11.pin-env-var=HSM_PIN")
                .run(
                        ctx -> {
                            CarveProperties props = ctx.getBean(CarveProperties.class);
                            assertThat(props.signing().type()).isEqualTo("pkcs11");
                            assertThat(props.signing().pkcs11()).isNotNull();
                            assertThat(props.signing().pkcs11().configPath())
                                    .isEqualTo("/usr/lib/softhsm/libsofthsm2.so");
                            assertThat(props.signing().pkcs11().tokenLabel())
                                    .isEqualTo("onde-test");
                            assertThat(props.signing().pkcs11().keyAlias())
                                    .isEqualTo("onde-producer-key");
                            assertThat(props.signing().pkcs11().pinEnvVar())
                                    .isEqualTo("HSM_PIN");
                        });
    }

    @Test
    void runtimeModeAcceptsAnnotationProcessing() {
        runner.withPropertyValues("onde.runtime-mode=ANNOTATION_PROCESSING")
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
