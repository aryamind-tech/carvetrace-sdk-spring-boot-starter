/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring.sample;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.annotations.Ordering;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Component;

/**
 * Sample Spring Boot app for the integration test (D47.4 Phase 7, prompt 09.11.0a).
 *
 * <p>Demonstrates wiring of a {@link CarveProducer}-annotated method and an
 * {@link CarveConsumer}-annotated method through the auto-configuration. The producer
 * annotation in {@code carvetrace-sdk-java-core} is currently a marker (no {@code log}/{@code
 * delivery} elements at v0.1.0 per its javadoc); the {@code log} target the prompt template
 * sketches is implicit in the bean's role rather than annotation-supplied.
 *
 * <p>An aggregation-annotated bean is intentionally NOT included here — the registrar
 * deliberately skips aggregation annotations (they are handled by the separate
 * {@code AggregationProducerProcessor}, D44.6). Including one would still pass the test
 * but adds no signal to "the wiring is correct".
 */
@SpringBootApplication
public class SampleProducerApp {

    @Component
    public static class PaymentProducer {
        @CarveProducer
        public void processPayment(byte[] requestBytes) {
            // Application logic — at v0.1.0 the producer-side runtime is invoked
            // explicitly via CarveRuntime.invokeProducer(...) (per CarveAnnotationRegistrar
            // javadoc); this method body is the hook for the dynamic-proxy wiring that
            // ships post-v0.1.0.
        }
    }

    @Component
    public static class PaymentConsumer {
        @CarveConsumer(from = "payments", ordering = Ordering.CHAIN)
        public void onPaymentProcessed(CarveEvent event) {
            // Application logic.
        }
    }
}
