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

import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.sdk.EventSigner;
import com.carvetrace.sdk.persistence.ChainHeadStore;
import com.carvetrace.sdk.persistence.ConsumerCheckpointer;
import com.carvetrace.sdk.pkcs11.Pkcs11EventSigner;
import com.carvetrace.sdk.pkcs11.Pkcs11Exception;
import com.carvetrace.sdk.pro.persistence.internal.EmbeddedChainHeadStore;
import com.carvetrace.sdk.pro.persistence.internal.EmbeddedConsumerCheckpointer;
import com.carvetrace.sdk.pro.runtime.EventSink;
import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Spring Boot auto-configuration for the Carvetrace annotation runtime (D47.4.1, prompt 09.11.0a).
 *
 * <p>Wires {@link CarveRuntime}, {@link CarveAnnotationRegistrar}, the
 * {@link CarveBeanPostProcessor} that auto-discovers annotated beans, and (only when actuator
 * types are on the classpath) the {@link CarveMetricsActuatorEndpoint}. Every bean is
 * {@link ConditionalOnMissingBean} so applications can override any of them.
 *
 * <h2>Loading</h2>
 *
 * <p>Spring Boot 3.x discovers this class via the
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}
 * file. The legacy {@code spring.factories} path is intentionally not used — Spring Boot 3.x
 * deprecated it.
 */
@AutoConfiguration
@ConditionalOnClass({SpringApplication.class, CarveRuntime.class})
@EnableConfigurationProperties(CarveProperties.class)
public class CarveAutoConfiguration {

    /**
     * Build the central {@link CarveRuntime} bean. Customers who want to wire a custom
     * {@link EventSink}, {@link ChainHeadStore}, etc. can either define their own
     * {@code CarveRuntime} bean (overriding this entirely) or define the individual collaborator
     * beans below.
     */
    @Bean
    @ConditionalOnMissingBean
    public CarveRuntime carvetraceRuntime(
            CarveProperties props,
            ChainHeadStore chainHeadStore,
            ConsumerCheckpointer consumerCheckpointer,
            EventSigner signer,
            EventSink sink,
            ProducerKeyMaterial keyMaterial) {
        return CarveRuntime.builder()
                .chainHeadStore(chainHeadStore)
                .consumerCheckpointer(consumerCheckpointer)
                .signer(signer)
                .producerKeyFingerprint(keyMaterial.fingerprint())
                .sink(sink)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    public CarveAnnotationRegistrar carvetraceAnnotationRegistrar(CarveRuntime runtime) {
        return new CarveAnnotationRegistrar(runtime);
    }

    @Bean
    @ConditionalOnMissingBean
    public CarveBeanPostProcessor carvetraceBeanPostProcessor(
            CarveRuntime runtime, CarveAnnotationRegistrar registrar) {
        return new CarveBeanPostProcessor(runtime, registrar);
    }

    /**
     * D47.4c (F-16 closure, prompt 09.07.1.1 Phase 4) — Spring lifecycle participation that
     * fires {@link CarveRuntime#shutdown()} on context shutdown. Combines {@code @PreDestroy} +
     * {@code SmartLifecycle.stop()} so both production app shutdown AND
     * {@code @SpringBootTest}-driven context cleanup observe the suspend events.
     */
    @Bean
    @ConditionalOnMissingBean
    public CarveRuntimeShutdownLifecycle carvetraceRuntimeShutdownLifecycle(CarveRuntime runtime) {
        return new CarveRuntimeShutdownLifecycle(runtime);
    }

    // --- Default collaborators (each is @ConditionalOnMissingBean so users can override) ---

    @Bean
    @ConditionalOnMissingBean
    public ChainHeadStore carvetraceChainHeadStore(CarveProperties props) {
        return buildChainHeadStore(props);
    }

    @Bean
    @ConditionalOnMissingBean
    public ConsumerCheckpointer carvetraceConsumerCheckpointer(CarveProperties props) {
        return buildConsumerCheckpointer(props);
    }

    @Bean
    @ConditionalOnMissingBean
    public ProducerKeyMaterial carvetraceProducerKeyMaterial(CarveProperties props) {
        return loadKeyMaterial(props);
    }

    @Bean
    @ConditionalOnMissingBean
    public EventSigner carvetraceEventSigner(ProducerKeyMaterial keyMaterial) {
        return new EventSigner(keyMaterial.privateKey());
    }

    /**
     * F-STORE-QUERY-ERGONOMICS item 6 — virtual-threads executor for heavy Carvetrace call sites
     * (consumer dispatch, EventSink, query iterators). Each task spawns a fresh virtual thread,
     * Java 21 Loom. Applications opting out (e.g. carrier-thread-affinity-sensitive code) supply
     * their own bean named {@code carvetraceVirtualExecutor}.
     *
     * <p>Reactive callers (Project Reactor / WebFlux): wrap blocking Carvetrace calls in
     * {@code Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())}; the SDK does NOT
     * provide a native reactive surface in v0.1.x. See the starter README "Virtual threads
     * (Java 21) and reactive callers" section.
     */
    @Bean(name = "carvetraceVirtualExecutor")
    @ConditionalOnMissingBean(name = "carvetraceVirtualExecutor")
    public java.util.concurrent.ExecutorService carvetraceVirtualExecutor() {
        return java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * F-STORE-QUERY-ERGONOMICS item 15 — auto-discover {@code @MultiPartySigner}-annotated
     * beans and register them in a {@link com.carvetrace.sdk.pro.multiparty.MultiPartySignerRegistry}.
     * Producers declaring {@code coSigners} / {@code thresholdSigners} on their
     * {@code @CarveProducer} annotation resolve the named aliases through this registry.
     *
     * <p>Missing matching beans manifest only at invoke-time today (via
     * {@code MultiPartySignerRegistry.require}'s throw); a future hook can add a startup-time
     * validation against every producer's declared aliases. Out of scope for v0.1.x.
     */
    @Bean
    @ConditionalOnMissingBean
    public com.carvetrace.sdk.pro.multiparty.MultiPartySignerRegistry carvetraceMultiPartySignerRegistry(
            org.springframework.context.ApplicationContext ctx) {
        com.carvetrace.sdk.pro.multiparty.MultiPartySignerRegistry registry =
                new com.carvetrace.sdk.pro.multiparty.MultiPartySignerRegistry();
        // Scan all beans for @MultiPartySigner annotation and register by declared alias.
        java.util.Map<String, Object> annotated =
                ctx.getBeansWithAnnotation(com.carvetrace.sdk.annotations.MultiPartySigner.class);
        for (java.util.Map.Entry<String, Object> e : annotated.entrySet()) {
            Object bean = e.getValue();
            com.carvetrace.sdk.annotations.MultiPartySigner annotation =
                    org.springframework.core.annotation.AnnotationUtils.findAnnotation(
                            bean.getClass(), com.carvetrace.sdk.annotations.MultiPartySigner.class);
            if (annotation == null) {
                continue; // synthesized failure — defensive
            }
            if (!(bean instanceof com.carvetrace.sdk.multiparty.MultiPartyEventSigner signer)) {
                throw new IllegalStateException(
                        "Bean '"
                                + e.getKey()
                                + "' annotated @MultiPartySigner must implement"
                                + " com.carvetrace.sdk.multiparty.MultiPartyEventSigner — got "
                                + bean.getClass().getName());
            }
            registry.register(annotation.alias(), signer);
        }
        return registry;
    }

    /**
     * F-STORE-QUERY-ERGONOMICS item 12 — expose the {@link Pkcs11EventSigner} as a bean when
     * {@code carvetrace.signing.type=pkcs11}. Applications that need direct HSM metadata access (e.g.
     * to retrieve the public key for trust-store setup) inject this bean; the canonical signing
     * entry point remains {@link #carvetraceEventSigner}, which wraps the same PKCS#11 private-key
     * handle as a standard {@link EventSigner}. The {@code @ConditionalOnProperty} guard means
     * the bean is absent when signing is in software mode — applications that depend on it
     * declaratively get a wiring failure on startup with a clear message.
     */
    @Bean
    @ConditionalOnMissingBean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            prefix = "carvetrace.signing",
            name = "type",
            havingValue = "pkcs11")
    public Pkcs11EventSigner carvetracePkcs11Signer(CarveProperties props) {
        return loadPkcs11Signer(props.signing().pkcs11());
    }

    /**
     * Default {@link EventSink} is a no-op — events advance the chain head but nothing is
     * persisted downstream. Applications wire their own sink (e.g. an Carvetrace Store gRPC client)
     * by defining an {@code EventSink} bean.
     */
    @Bean
    @ConditionalOnMissingBean
    public EventSink carvetraceEventSink() {
        return new NoOpEventSink();
    }

    @Bean
    @ConditionalOnClass(name = "org.springframework.boot.actuate.endpoint.annotation.Endpoint")
    @ConditionalOnMissingBean
    public CarveMetricsActuatorEndpoint carvetraceMetricsEndpoint(
            CarveRuntime runtime, CarveAnnotationRegistrar registrar) {
        return new CarveMetricsActuatorEndpoint(runtime, registrar);
    }

    // --- Helpers (package-private for test introspection) ---

    static ChainHeadStore buildChainHeadStore(CarveProperties props) {
        String mode = props.store().mode();
        return switch (mode) {
            case "embedded" -> {
                Path dir = props.store().embeddedDataDir();
                if (dir == null) {
                    throw new IllegalStateException(
                            "carvetrace.store.mode=embedded requires carvetrace.store.embedded-data-dir");
                }
                yield new EmbeddedChainHeadStore(dir.resolve("head"));
            }
            case "store" -> throw new IllegalStateException(
                    "carvetrace.store.mode=store ships in v0.1.1 — wire a custom ChainHeadStore @Bean"
                            + " for v0.1.0");
            default -> throw new IllegalStateException(
                    "unknown carvetrace.store.mode: " + mode + " (expected: embedded | store)");
        };
    }

    static ConsumerCheckpointer buildConsumerCheckpointer(CarveProperties props) {
        String mode = props.store().mode();
        return switch (mode) {
            case "embedded" -> {
                Path dir = props.store().embeddedDataDir();
                if (dir == null) {
                    throw new IllegalStateException(
                            "carvetrace.store.mode=embedded requires carvetrace.store.embedded-data-dir");
                }
                yield new EmbeddedConsumerCheckpointer(dir.resolve("cp"));
            }
            case "store" -> throw new IllegalStateException(
                    "carvetrace.store.mode=store ships in v0.1.1 — wire a custom ConsumerCheckpointer"
                            + " @Bean for v0.1.0");
            default -> throw new IllegalStateException(
                    "unknown carvetrace.store.mode: " + mode + " (expected: embedded | store)");
        };
    }

    static ProducerKeyMaterial loadKeyMaterial(CarveProperties props) {
        String type = props.signing().type();
        return switch (type) {
            case "software" -> loadSoftwareKey(props.signing().keyPath());
            case "pkcs11" -> loadPkcs11Key(props.signing().pkcs11());
            default -> throw new IllegalStateException(
                    "unknown carvetrace.signing.type: " + type + " (expected: software | pkcs11)");
        };
    }

    /**
     * Resolve a {@link ProducerKeyMaterial} from a PKCS#11 token (D52, prompt 09.16). The PIN is
     * sourced from the env var named in {@code pkcs11.pin_env_var} so secrets never live in
     * application.yml. The returned bundle carries:
     *
     * <ul>
     *   <li>The SunPKCS11-backed {@link PrivateKey} handle — the private scalar never leaves the
     *       HSM
     *   <li>The token-resident {@link PublicKey} (read from the cert stored alongside the key by
     *       {@code carvetrace key gen --pkcs11})
     *   <li>The 32-byte SHA-256 fingerprint of the public key (the {@link CarveRuntime} primary
     *       identity)
     * </ul>
     */
    private static ProducerKeyMaterial loadPkcs11Key(CarveProperties.Pkcs11Properties pkcs11) {
        Pkcs11EventSigner signer = loadPkcs11Signer(pkcs11);
        String alias = pkcs11.keyAlias();
        PublicKey pub = signer.publicKey();
        if (pub == null) {
            throw new IllegalStateException(
                    "PKCS#11 alias '"
                            + alias
                            + "' has no associated public key on the token — the token must"
                            + " store a certificate alongside the key (created automatically"
                            + " by `carvetrace key gen --pkcs11`)");
        }
        byte[] fingerprint = KeyFingerprint.fingerprint(pub);
        return new ProducerKeyMaterial(signer.privateKey(), pub, fingerprint);
    }

    /**
     * F-STORE-QUERY-ERGONOMICS item 12 — shared PKCS#11 loader extracted so both the
     * {@link ProducerKeyMaterial} bean and the {@link Pkcs11EventSigner} bean reach the same
     * token via the same parameters. {@code Pkcs11EventSigner.forSlot} internally caches the
     * SunPKCS11 provider per (library, slot) pair, so calling this twice during auto-config is
     * cheap — the second call reuses the cached provider.
     */
    private static Pkcs11EventSigner loadPkcs11Signer(CarveProperties.Pkcs11Properties pkcs11) {
        if (pkcs11 == null) {
            throw new IllegalStateException(
                    "carvetrace.signing.type=pkcs11 requires the carvetrace.signing.pkcs11 block");
        }
        String configPath = pkcs11.configPath();
        String alias = pkcs11.keyAlias();
        String pinEnv = pkcs11.pinEnvVar();
        if (configPath == null || configPath.isBlank()) {
            throw new IllegalStateException(
                    "carvetrace.signing.pkcs11.config-path must point at the vendor PKCS#11 library"
                            + " (.so / .dll)");
        }
        if (alias == null || alias.isBlank()) {
            throw new IllegalStateException(
                    "carvetrace.signing.pkcs11.key-alias must name the CKA_LABEL of the private key"
                            + " on the token (typically created via `carvetrace key gen --pkcs11`)");
        }
        if (pinEnv == null || pinEnv.isBlank()) {
            throw new IllegalStateException(
                    "carvetrace.signing.pkcs11.pin-env-var must name an env var holding the user PIN");
        }
        String pin = System.getenv(pinEnv);
        if (pin == null || pin.isEmpty()) {
            throw new IllegalStateException(
                    "carvetrace.signing.pkcs11.pin-env-var=" + pinEnv + " is unset or empty");
        }
        Path libraryPath = Path.of(configPath);
        int slot = 0; // SunPKCS11's default slot — overridable in v0.1.1 via a slot field
        try {
            return Pkcs11EventSigner.forSlot(libraryPath, slot, pin.toCharArray(), alias);
        } catch (Pkcs11Exception e) {
            throw new IllegalStateException(
                    "Failed to load PKCS#11 producer key for alias '" + alias + "'", e);
        }
    }

    private static ProducerKeyMaterial loadSoftwareKey(Path keyPath) {
        if (keyPath == null) {
            throw new IllegalStateException(
                    "carvetrace.signing.type=software requires carvetrace.signing.key-path");
        }
        try {
            String pem = Files.readString(keyPath, StandardCharsets.UTF_8);
            PrivateKey priv = parsePrivateKeyFromPem(pem);
            PublicKey pub = parsePublicKeyFromPem(pem); // optional; second BEGIN block
            byte[] fingerprint = KeyFingerprint.fingerprint(pub);
            return new ProducerKeyMaterial(priv, pub, fingerprint);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed to read producer key at " + keyPath + ": " + e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to parse producer key at " + keyPath + ": " + e.getMessage(), e);
        }
    }

    private static PrivateKey parsePrivateKeyFromPem(String pem) throws Exception {
        String body = extractPemBlock(pem, "PRIVATE KEY");
        byte[] der = Base64.getMimeDecoder().decode(body);
        KeyFactory kf = KeyFactory.getInstance("EC");
        return kf.generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static PublicKey parsePublicKeyFromPem(String pem) throws Exception {
        String body = extractPemBlock(pem, "PUBLIC KEY");
        byte[] der = Base64.getMimeDecoder().decode(body);
        KeyFactory kf = KeyFactory.getInstance("EC");
        return kf.generatePublic(new X509EncodedKeySpec(der));
    }

    private static String extractPemBlock(String pem, String label) {
        String begin = "-----BEGIN " + label + "-----";
        String end = "-----END " + label + "-----";
        int b = pem.indexOf(begin);
        int e = pem.indexOf(end);
        if (b < 0 || e < 0) {
            throw new IllegalStateException(
                    "PEM block '" + label + "' not found — software signing requires both PRIVATE"
                            + " KEY and PUBLIC KEY blocks in one file at v0.1.0 (no separate"
                            + " public-key derivation yet)");
        }
        return pem.substring(b + begin.length(), e);
    }

    /**
     * Bundle of producer key material returned by the configurable
     * {@link #carvetraceProducerKeyMaterial} bean. Carries the private key (for the signer), the
     * public key (callers may want it for trust-store wiring), and the 32-byte SHA-256
     * fingerprint of the DER-encoded public key (the {@link CarveRuntime} primary identity).
     */
    public record ProducerKeyMaterial(
            PrivateKey privateKey, PublicKey publicKey, byte[] fingerprint) {}

    /** Trivial sink that drops every event — see {@link #carvetraceEventSink()} javadoc. */
    static final class NoOpEventSink implements EventSink {
        @Override
        public void accept(CarveEvent event) {
            // intentional no-op — applications wire their own sink for non-trivial persistence
        }
    }
}
