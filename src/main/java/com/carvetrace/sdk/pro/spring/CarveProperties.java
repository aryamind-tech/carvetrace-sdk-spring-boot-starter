/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.pro.spring;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the Carvetrace Spring Boot starter (D47.4.2, prompt 09.11.0a).
 * Bound from {@code application.yml} under prefix {@code carvetrace}:
 *
 * <pre>{@code
 * carvetrace:
 *   signing:
 *     type: software
 *     key-path: /var/carvetrace/producer-key.pem
 *   store:
 *     mode: embedded
 *     embedded-data-dir: /var/carvetrace/data
 *   consumer:
 *     reorder-buffer-ttl: PT5M
 *   runtime-mode: REFLECTION
 * }</pre>
 *
 * <p>All sub-records use Spring Boot's kebab-case property mapping
 * (e.g. {@code embeddedDataDir} ↔ {@code embedded-data-dir}). Defaults
 * are provided so a minimal application.yml that omits a section still
 * produces a working {@code CarveProperties} instance.
 */
@ConfigurationProperties(prefix = "carvetrace")
public record CarveProperties(
        SigningProperties signing,
        StoreProperties store,
        ConsumerProperties consumer,
        RuntimeMode runtimeMode) {

    /** Compact constructor that fills in null sub-records with defaults. */
    public CarveProperties {
        if (signing == null) {
            signing = SigningProperties.defaults();
        }
        if (store == null) {
            store = StoreProperties.defaults();
        }
        if (consumer == null) {
            consumer = ConsumerProperties.defaults();
        }
        if (runtimeMode == null) {
            runtimeMode = RuntimeMode.REFLECTION;
        }
    }

    /**
     * Signing configuration. Either software (PEM-encoded EC P-256 private key on disk) or
     * PKCS#11 (hardware-backed via a JCA provider — placeholder at v0.1.0; full PKCS#11 ships
     * via D52 / prompt 09.16).
     */
    public record SigningProperties(String type, Path keyPath, Pkcs11Properties pkcs11) {
        public SigningProperties {
            if (type == null || type.isBlank()) {
                type = "software";
            }
        }

        public static SigningProperties defaults() {
            return new SigningProperties("software", null, null);
        }
    }

    /** PKCS#11 hardware key configuration. Placeholder at v0.1.0 — see D52. */
    public record Pkcs11Properties(
            String configPath, String tokenLabel, String keyAlias, String pinEnvVar) {}

    /**
     * Chain-head + checkpointer storage configuration. Either embedded RocksDB (SDK-only
     * deployments) or an Carvetrace Store endpoint (network mode, v0.1.1+).
     */
    public record StoreProperties(String mode, String endpoint, Path embeddedDataDir) {
        public StoreProperties {
            if (mode == null || mode.isBlank()) {
                mode = "embedded";
            }
        }

        public static StoreProperties defaults() {
            return new StoreProperties("embedded", null, null);
        }
    }

    /** Consumer-side reorder buffer configuration. Used when {@code Ordering.CAUSAL} is in play. */
    public record ConsumerProperties(Duration reorderBufferTtl) {
        public static ConsumerProperties defaults() {
            return new ConsumerProperties(Duration.ofSeconds(30));
        }
    }

    /**
     * How the starter discovers annotated methods. {@code REFLECTION} is the default and matches
     * the runtime-default in carvetrace-sdk-java-pro. {@code ANNOTATION_PROCESSING} reads a
     * compile-time-generated manifest (D47.5; ships in carvetrace-sdk-java-pro-annotation-processor —
     * not yet on the classpath at v0.1.0).
     */
    public enum RuntimeMode {
        REFLECTION,
        ANNOTATION_PROCESSING
    }
}
