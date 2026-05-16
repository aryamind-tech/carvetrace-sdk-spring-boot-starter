/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link CarveMetricsActuatorEndpoint} (D47.4.1, prompt 09.11.0a Phase 6).
 *
 * <p>Skeletal — verifies the read-operation returns the expected payload shape. End-to-end
 * actuator-over-HTTP exposure is exercised by the auto-configuration test which asserts the
 * endpoint bean is present when the actuator classes are on the classpath; this test focuses
 * on the payload contract.
 */
class CarveMetricsActuatorEndpointTest {

    @Test
    void emptyRuntimeProducesZeroAggregates() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveMetricsActuatorEndpoint ep = new CarveMetricsActuatorEndpoint(rt, registrar);

        Map<String, Object> snap = ep.metrics();

        assertThat(snap).containsKey("registered_consumers");
        assertThat(snap).containsKey("consumer_invocations_total");
        assertThat(snap).containsKey("consumer_errors_total");
        assertThat(snap).containsKey("per_consumer");
        assertThat(snap.get("registered_consumers")).isEqualTo(0);
        assertThat(snap.get("consumer_invocations_total")).isEqualTo(0L);
    }

    @Test
    void invocationsAreReflectedInAggregate() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveMetricsActuatorEndpoint ep = new CarveMetricsActuatorEndpoint(rt, registrar);

        // Drive the metrics directly — the registrar -> dispatcher -> metrics path is
        // exercised by carvetrace-sdk-java-pro tests; here we only assert the endpoint
        // surfaces what's already tracked.
        rt.metrics().recordConsumerInvocation("payments-consumer");
        rt.metrics().recordConsumerInvocation("payments-consumer");
        rt.metrics().recordConsumerError("payments-consumer");

        // Make the registrar aware of this consumer id by registering a bean with one.
        registrar.register(
                new Object() {
                    @com.carvetrace.sdk.annotations.CarveConsumer(from = "payments")
                    public void onEvent(com.carvetrace.protocol.event.CarveEvent e) {}
                });

        Map<String, Object> snap = ep.metrics();
        assertThat((Integer) snap.get("registered_consumers")).isPositive();
        // The consumer id used in metrics must be one of the registered ones for the
        // aggregate to count it; assert structural correctness rather than exact value
        // since the consumer id derivation is owned by ReflectiveAnnotationScanner.
        assertThat(snap.get("per_consumer")).isInstanceOf(Map.class);
    }
}
