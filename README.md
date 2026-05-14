# onde-sdk-java-pro-spring-boot-starter

Spring Boot 3.x auto-configuration for the Onde annotation runtime
(D47.4, prompt 09.11.0a). Add the dependency, configure the
properties, annotate your beans — Onde wires itself.

**License:** proprietary commercial. See `LICENSE.md`.
**Distribution:** private channel only (no Maven Central, per spec
§10.3).

---

## Quick start

### Add the dependency

The starter ships via Aryamind's private Maven channel. Configure your
`settings.xml` or `pom.xml` repository to point at your customer-issued
Maven repository, then:

```xml
<dependency>
    <groupId>io.carvetrace</groupId>
    <artifactId>onde-sdk-java-pro-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

### Configure properties

In `application.yml`:

```yaml
onde:
  signing:
    type: software
    key-path: /var/onde/producer-key.pem
  store:
    mode: embedded
    embedded-data-dir: /var/onde/data
  consumer:
    reorder-buffer-ttl: PT5M
  runtime-mode: REFLECTION
```

### Annotate your beans

```java
@Component
public class PaymentService {

    @CarveProducer
    public void processPayment(byte[] requestBytes) {
        // your application logic
    }
}

@Component
public class PaymentAuditor {

    @CarveConsumer(from = "payments", ordering = Ordering.CHAIN)
    public void onPaymentEvent(CarveEvent event) {
        // your consumer logic
    }
}
```

That's it. The starter wires the runtime, registers the producer
and consumer, signs and chains every event.

---

## Configuration reference

| Property | Type | Default | Description |
|---|---|---|---|
| `onde.signing.type` | string | `software` | `software` or `pkcs11` (PKCS#11 ships via D52). |
| `onde.signing.key-path` | path | none | PEM file containing the EC P-256 private + public key (software mode). |
| `onde.signing.pkcs11.config-path` | path | none | JCA PKCS#11 config (D52). |
| `onde.signing.pkcs11.token-label` | string | none | Token label (D52). |
| `onde.signing.pkcs11.key-alias` | string | none | Key alias (D52). |
| `onde.signing.pkcs11.pin-env-var` | string | none | Env var holding the PIN (D52). |
| `onde.store.mode` | string | `embedded` | `embedded` (RocksDB) or `store` (gRPC to onde-store; v0.1.1+). |
| `onde.store.endpoint` | string | none | Onde Store gRPC endpoint (`store` mode). |
| `onde.store.embedded-data-dir` | path | none | Directory for embedded RocksDB (`embedded` mode). |
| `onde.consumer.reorder-buffer-ttl` | duration | `PT30S` | TTL for `Ordering.CAUSAL` reorder buffer. |
| `onde.runtime-mode` | enum | `REFLECTION` | `REFLECTION` or `ANNOTATION_PROCESSING`. |

Every collaborator bean (`OndeRuntime`, `EventSigner`, `ChainHeadStore`,
`ConsumerCheckpointer`, `EventSink`, `OndeAnnotationRegistrar`) is
`@ConditionalOnMissingBean` — define your own and the auto-config
backs off.

---

## Examples

### Multi-party signing with `@CarveProducer` co-signers

```java
// Multi-party signing (D49) is a v0.1.1+ feature (prompt 09.13).
// At v0.1.0 the starter wires single-key ECDSA P-256 signing only.
// When co-signers ship, the starter will accept an additional
// `onde.signing.co-signers[]` property and a CoSigner bean strategy.
```

### Aggregation with `@OndeAggregationProducer`

```java
@Component
public class RiskAggregator {
    @OndeAggregationProducer(
        inputs = {"fraud-service/checks", "payment-service/starts"},
        output = "risk-scores",
        correlationKey = "orderId")
    public byte[] computeRisk(FraudCheck fraud, PaymentStart payment) {
        return riskEngine.compute(fraud, payment).serialize();
    }
}
```

The aggregation runtime lives in `onde-sdk-java-pro`'s
`AggregationProducerProcessor` (D44.6). The starter discovers the
annotation but the registrar deliberately does not register it
(per the `OndeAnnotationRegistrar` contract); applications wire the
processor explicitly. Future versions of the starter will auto-wire
this.

### Consumer with each `Ordering` mode

```java
@CarveConsumer(from = "payments", ordering = Ordering.CHAIN)
void chainOrdered(CarveEvent e) {}

@CarveConsumer(from = "payments", ordering = Ordering.CAUSAL)
void causalOrdered(CarveEvent e) {}
```

`Ordering.AGGREGATION` is reserved for the aggregation runtime and
throws on a plain `@CarveConsumer` — see `OndeAnnotationRegistrar`.

### PKCS#11 hardware-backed signing

```yaml
onde:
  signing:
    type: pkcs11
    pkcs11:
      config-path: /etc/onde/pkcs11.cfg
      token-label: ONDE-PROD
      key-alias: producer-key
      pin-env-var: ONDE_HSM_PIN
```

Full PKCS#11 wiring ships via D52 / prompt 09.16. At v0.1.0 the
starter throws `IllegalStateException` for `type: pkcs11` with a
pointer to the workaround (define your own `EventSigner` bean).

### Native Mode with onde-store endpoint

```yaml
onde:
  store:
    mode: store
    endpoint: onde-store.internal:9090
```

Wiring lands in v0.1.1; v0.1.0 throws on `mode: store` with the
recommended workaround (define your own `ChainHeadStore` and
`ConsumerCheckpointer` beans).

---

## Actuator endpoint

When Spring Boot Actuator is on the classpath, the starter registers
an `/actuator/onde` endpoint surfacing per-consumer invocation /
error counts plus aggregate rollups.

Expose it via:

```yaml
management:
  endpoints:
    web:
      exposure:
        include: onde,health,info
```

Sample response:

```json
{
  "registered_consumers": 2,
  "consumer_invocations_total": 1234,
  "consumer_errors_total": 3,
  "per_consumer": {
    "PaymentAuditor.onPaymentEvent": { "invocations": 1000, "errors": 1 },
    "RiskRouter.onRisk":              { "invocations":  234, "errors": 2 }
  }
}
```

The exact field set is the v0.1.0 surface — `OndeMetrics` is
deliberately small and grows under customer signal. The starter does
not introduce new metrics fields beyond what `OndeMetrics` already
tracks.

---

## Compatibility matrix

| `onde-sdk-java-pro` | starter version | Spring Boot |
|---|---|---|
| 0.1.0 | 0.1.0 | 3.2+ |

Spring Boot 2.x is past end-of-life and not supported. GraalVM native
image is not supported in v0.1.0; the AP module from D47.5 ships native
support separately.

---

## Architecture

```
+-----------------------------+
| Spring Application Context  |
|                             |
|  @Component PaymentService  |
|    @CarveProducer ...        |       discovered by
|  @Component PaymentAuditor  |   OndeBeanPostProcessor
|    @CarveConsumer ...        +-----------------------+
+-----------------------------+                       |
                                                      v
+-----------------------------+      +----------------+----------+
| OndeAutoConfiguration       +----->| OndeAnnotationRegistrar   |
|   builds OndeRuntime        |      | (in onde-sdk-java-pro)    |
|   wires all collaborators   |      +-----------+----------+----+
+--------------+--------------+                  |          |
               |                                 v          v
               v                            ProducerInvoker  ConsumerDispatcher
+--------------+--------------+              (D47.1)         (D47.2 — extended)
| OndeRuntime                 |
|   ChainHeadStore (embedded  |
|   or store-backed)          |
|   ConsumerCheckpointer      |
|   EventSigner (software/    |
|   pkcs11)                   |
|   EventSink (no-op default) |
|   OndeMetrics               |
+-----------------------------+
```

The starter is a thin auto-configuration layer over the existing
`OndeAnnotationRegistrar` API in `onde-sdk-java-pro`. Non-Spring
applications can wire that API directly per the
`onde-sdk-java-pro` README.

---

## License

Proprietary commercial. See `LICENSE.md` for full terms. Not for
redistribution. Distributed via private channel only — see spec
§10.3.
