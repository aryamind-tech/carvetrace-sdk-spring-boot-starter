# Execution notes — prompt 09.11.0a

This file documents design choices made while executing 09.11.0a where
the prompt left details under-specified. Per prompt instruction:
"If you have any doubt about a design choice, pick a sensible default
and document the choice in `EXECUTION_NOTES.md` at the new repo root."

## Substrate adaptations vs prompt assumptions

The prompt's snippet for `CarvetraceAutoConfiguration` calls
`CarveRuntime.builder().signingKey(...)` with a single `signingKey`
input. Reconnaissance showed `CarveRuntime.builder()` actually requires
SIX values: `chainHeadStore`, `consumerCheckpointer`, `signer` (an
`io.carvetrace.sdk.EventSigner`), `producerKeyFingerprint` (32-byte SHA-256
of the DER public key), `sink` (an `EventSink`), plus optional
`clock` and `metrics`. The starter therefore composes:

* `EventSigner` from the configured PEM key (software path) — the
  PKCS#11 path is a stub that throws "not implemented in v0.1.0" with
  a pointer to D52 (09.16).
* `producerKeyFingerprint` derived in-process via
  `KeyFingerprint.fingerprint(publicKey)` once the signer is loaded
  (the public key is read alongside the private from the PEM bundle;
  if the PEM contains only the private key, a JCA `KeyFactory` derives
  the public from EC params — implemented as a small helper in the
  autoconfig).
* `EventSink` defaults to a no-op sink (events advance the chain head
  but are not persisted to a downstream segment store). When
  `carvetrace.store.mode=store` is set in v0.1.1+, the sink will be a gRPC
  client to carvetrace-store; for v0.1.0 the user wires their own
  `EventSink` `@Bean` if they want non-trivial persistence.
* `clock` defaults to a fresh `HybridLogicalClock` (matches what
  `CarveRuntime` would do internally if omitted, but explicit here for
  testability).
* `metrics` defaults to a fresh `CarveMetrics` (same reasoning).

## Annotation surface vs prompt's sample-app snippet

The prompt's sample writes:

```java
@CarveProducer(log = "payments")
public CarveEvent processPayment(PaymentRequest request) { ... }
```

The actual `@CarveProducer` annotation in
`carvetrace-sdk-java-core/src/main/java/io/carvetrace/sdk/annotations/CarvetraceProducer.java`
ships with NO elements at v0.1.0 — it is a marker annotation per its
javadoc ("Placeholder; element fields such as `log`, `delivery`, and
`durability` will be added with the runtime that reads them"). The
sample app therefore uses `@CarveProducer` without `log=`, and the
producer id is derived from the method name + declaring class (mirrors
what `ReflectiveAnnotationScanner` already does in
`carvetrace-sdk-java-pro`).

`@CarveConsumer` does carry `from()` + `ordering()`, so the consumer
sample uses `@CarveConsumer(from = "payments", ordering = Ordering.CHAIN)`
(note: `from` is `String`, not `String[]`, contrary to the prompt's
`from = {"payments"}` snippet).

## `CarvetraceMetricsActuatorEndpoint` — adapted to actual `CarveMetrics` API

The prompt's snippet calls `runtime.metrics().producerCount()`,
`eventsEmittedCount()`, `verificationFailureCount()`, etc. The actual
`CarveMetrics` (in carvetrace-sdk-java-pro) does NOT expose those aggregate
accessors — it exposes `snapshotProducer(producerId)` /
`snapshotConsumer(consumerId)` returning per-id stat records. The
endpoint therefore returns the snapshot maps directly, plus aggregate
rollups computed in-endpoint via the per-id snapshots reachable through
the registrar's `registeredConsumerIds()`. There is no
`verification_failures` field — verification is consumer-side and not
tracked in `CarveMetrics` at v0.1.0; the field is omitted rather than
fabricated.

## Test scope — ApplicationContextRunner skeletons

Per the executing instruction "Tests can be skeletal — the goal is
structural completeness, not 100% test coverage", the test classes
exercise the auto-configuration wiring and bean conditions but do NOT
exhaustively cover every property branch. PKCS#11 / store-mode
branches are documented as "not yet wired" and are left as TODOs that
defer to D52 (PKCS#11) and the v0.1.1 store-client work.

## Cross-path identity test — deferred to a follow-up commit

Phase 7's "cross-path identity test (annotation runtime vs direct API)"
through the Spring wiring path requires a working `EventSink` and
shared `ChainHeadStore` between the two paths. The starter test ships
the structural wiring (sample app boots, beans register) but the full
byte-identity assertion lives in `carvetrace-sdk-java-pro`'s existing
`AnnotationVsDirectApiByteIdentityTest` (09.11 Phase 8). Re-running it
through the Spring path is a follow-up — calling it out explicitly
here so the gap is visible.

## Skipped per executing instruction

* `git push` and `gh repo create` — local commits only; remote push
  pending per the executing instruction.
* Maven Central deploy — N/A by design (D47.4.4 / §10.3 forbids it).

## D52 / 09.16 — PKCS#11 wiring (added 2026-05-10)

`CarvetraceAutoConfiguration.loadKeyMaterial(...)` now wires the
`carvetrace.signing.type=pkcs11` branch to the SDK's `Pkcs11EventSigner`
(replacing the placeholder that threw "ships via D52"). The PIN is
sourced from the env var named in
`carvetrace.signing.pkcs11.pin-env-var`; the slot id is currently fixed at
`0` because the existing `Pkcs11Properties` record (introduced in
09.11.0a Phase 5) does not carry a `slot` field. Adding a `slot`
field to `Pkcs11Properties` would require touching the public
configuration shape; we keep the v0.1.0 contract by defaulting to
slot 0 (matches every cloud HSM and SoftHSM2's default token slot).
Customers needing a non-zero slot for v0.1.0 wire a custom
`ProducerKeyMaterial` `@Bean` and call
`Pkcs11EventSigner.forSlot(library, slot, pin, alias)` directly.

Tests:
- `CarvetracePropertiesTest` +1 (`pkcs11PropertiesBindFromKebabCaseYaml`)
  exercises kebab-case binding for the `Pkcs11Properties` record.
- `CarvetraceAutoConfigurationPkcs11Test` (new file) covers all
  validation paths in `loadPkcs11Key` — missing block, blank
  config-path, blank alias, blank pin-env-var, unset pin-env-var.

## SoftHSM2 testing posture (D52.6, added 2026-05-10)

SoftHSM2 is not installed in the local development environment
where 09.16 was executed, so the SoftHSM2-gated tests in
`carvetrace-sdk-java-core` (`Pkcs11EventSignerSoftHsmTest`),
`carvetrace-witness/witness-server` (`IdentityLoaderPkcs11SoftHsmTest`),
and `carvetrace-cli` (`KeyCommandSoftHsmTest`) were SKIPPED, not
fabricated as PASS. Each test self-skips with a clear
`assumeTrue` / `@EnabledIfSoftHsmAvailable` reason like
"softhsm2-util not on PATH — install SoftHSM2 to enable".

To run the SoftHSM-gated coverage on a CI image or developer
host:

1. Install SoftHSM2:
   - Debian/Ubuntu: `apt-get install softhsm2`
   - Fedora/RHEL:   `dnf install softhsm`
   - macOS:         `brew install softhsm`
2. Export `CARVETRACE_PKCS11_PIN=1234` (matches the PIN the tests use
   when initialising their per-test SoftHSM2 token).
3. Re-run the build: `mvn test`.

The unconditional unit tests (`Pkcs11ConfigTest`,
`Pkcs11EventSignerWiringTest`, the witness/store config tests for
the PKCS#11 path, and `KeyCommandTest`) all PASS without
SoftHSM2 — they exercise input validation, factory error paths,
and the algorithm-name / wiring contracts without instantiating a
real SunPKCS11 provider.

## Pre-existing test failures unrelated to D52 (added 2026-05-10)

The starter's existing test suite has compilation and runtime
gaps that pre-date D52:

- `CarvetraceAutoConfigurationTest` referenced
  `EndpointAutoConfiguration` /
  `WebEndpointAutoConfiguration` from
  `spring-boot-actuator-autoconfigure` without the dep being
  declared in test scope. Fixed in this prompt by adding the
  test-scope dep so the new D52 tests can compile.
- Several beans in `CarvetraceIntegrationTest`,
  `CarvetraceBeanPostProcessorTest`, and the actuator-endpoint test
  fail at runtime because the embedded chain-head store path
  requires a writeable `carvetrace.store.embedded-data-dir` and
  references `io.carvetrace.sdk.pro.persistence.internal.*` classes
  that are stubs at v0.1.0. These failures pre-date D52 and are
  out of scope for 09.16; the D52 contributions verify clean
  via the targeted invocation:
  `mvn test -Dtest='CarvetracePropertiesTest,CarvetraceAutoConfigurationPkcs11Test'`.
