/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.lifecycle.LifecycleSchemaHashes;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.Ordering;
import com.carvetrace.sdk.pro.consumer.ConsumerDispatcher;
import com.carvetrace.sdk.pro.runtime.EventSink;
import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import com.carvetrace.sdk.pro.spring.CarveBeanPostProcessor;
import com.carvetrace.sdk.pro.spring.TestRuntimes;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.stereotype.Component;

/**
 * Integration tests for {@code consumer.error} lifecycle event emission through the Spring
 * Boot starter (D47.2; F-14 / F-16 closure, prompts 09.07.1 + 09.07.1.1).
 *
 * <h2>F-16 closure (prompt 09.07.1.1, 2026-05-09)</h2>
 *
 * <p>The two {@code @Disabled} tests added in 09.07.1 are now re-enabled. The underlying
 * wiring landed in 09.07.1.1 Phase 3 (D47.2c):
 *
 * <ul>
 *   <li>{@code CarveAnnotationRegistrar.registerConsumer(...)} now composes a reporter that
 *       fires both {@code CarveMetrics.recordConsumerError(...)} AND
 *       {@code CarveRuntime.emitLifecycle(LifecycleSchemaHashes.CONSUMER_ERROR,
 *       RuntimeLifecycleCodec.encodeError(...))}.
 *   <li>{@code ConsumerDispatcher} gained an {@code AtomicBoolean halted} guard;
 *       {@code onEvent(...)} returns immediately when halted, and {@code deliverGuarded}
 *       sets {@code halted=true} after the reporter fires (one-way; not recoverable per
 *       D47.2).
 * </ul>
 */
@SpringBootTest(classes = ConsumerErrorIntegrationTest.TestConsumerApp.class)
class ConsumerErrorIntegrationTest {

    @Autowired private CarveRuntime runtime;
    @Autowired private CarveAnnotationRegistrar registrar;
    @Autowired private LifecycleEventCapture capture;
    @Autowired private FailingConsumerService consumer;
    @Autowired private TestEventEmitter emitter;

    @BeforeEach
    void resetState() {
        capture.clear();
        consumer.reset();
        // D47.2c — dispatcher halt is one-way. To isolate failure-path tests across method
        // ordering we re-register the consumer bean which replaces the dispatcher entry in
        // CarveAnnotationRegistrar.consumerDispatchers with a fresh halted=false instance.
        registrar.register(consumer);
    }

    @Test
    void contextBootsAndRegistersFailingConsumer() {
        assertThat(runtime).isNotNull();
        assertThat(registrar.registeredConsumerIds())
                .as("FailingConsumerService.process is auto-registered through the post-processor")
                .contains("FailingConsumerService.process");
    }

    @Test
    void metricsRecordConsumerErrorWhenHandlerThrows() {
        // PASSING test — exercises the only end-to-end behaviour that v0.1.0 actually wires:
        // the error reporter increments the CarveMetrics counter when the handler throws.
        // This is the regression-guard for the metric path while F-16 (lifecycle-event
        // emission) remains pending.
        long errorsBefore =
                runtime.metrics().snapshotConsumer("FailingConsumerService.process").errors();

        try {
            emitter.emit("trigger-failure");
        } catch (RuntimeException expected) {
            // ConsumerDispatcher.deliverGuarded re-throws the handler exception after
            // invoking the error reporter — by design (D47.2). The reporter's side effect
            // (metric increment) is what the test asserts on.
        }

        long errorsAfter =
                runtime.metrics().snapshotConsumer("FailingConsumerService.process").errors();
        assertThat(errorsAfter - errorsBefore)
                .as("CarveMetrics.recordConsumerError should fire exactly once on a single throw")
                .isEqualTo(1L);
        assertThat(consumer.invocationCount())
                .as("the consumer's body must execute (and throw) before the error reporter fires")
                .isEqualTo(1);
    }

    @Test
    void consumerErrorEmittedWhenHandlerThrows() {
        try {
            emitter.emit("trigger-failure");
        } catch (RuntimeException expected) {
            // see metricsRecordConsumerErrorWhenHandlerThrows for the rethrow rationale
        }

        byte[] errorSchemaHash = LifecycleSchemaHashes.CONSUMER_ERROR;
        List<CarveEvent> errorEvents = capture.eventsBySchemaHash(errorSchemaHash);

        assertThat(errorEvents)
                .as("consumer.error should emit exactly once on a single throw")
                .hasSize(1);
    }

    @Test
    void consumerHaltsAfterError() {
        try {
            emitter.emit("trigger-failure");
        } catch (RuntimeException expected) {
            /* see above */
        }
        assertThat(consumer.invocationCount()).isEqualTo(1);

        // Second event: consumer is halted (D47.2c) — onEvent must NOT invoke the handler
        // and must NOT throw. Halt is one-way per the prompt's anti-pattern guidance ("don't
        // make halt recoverable").
        emitter.emit("after-failure");
        assertThat(consumer.invocationCount())
                .as("consumer should halt after first error per D47.2 / D47.2c")
                .isEqualTo(1);
    }

    /**
     * Test app — same shape as {@link ProducerRegisteredIntegrationTest.TestProducerApp};
     * see that class's javadoc for why the autoconfig is excluded.
     */
    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = com.carvetrace.sdk.pro.spring.CarveAutoConfiguration.class)
    @ComponentScan(
            basePackageClasses = TestConsumerApp.class,
            // Exclude the producer-side test bean — its @CarveConsumer would also register
            // and pollute the registeredConsumerIds() assertion.
            useDefaultFilters = false,
            includeFilters =
                    @org.springframework.context.annotation.ComponentScan.Filter(
                            type = org.springframework.context.annotation.FilterType.ASSIGNABLE_TYPE,
                            classes = FailingConsumerService.class))
    public static class TestConsumerApp {

        @Bean
        public LifecycleEventCapture lifecycleEventCapture() {
            return new LifecycleEventCapture();
        }

        @Bean
        public EventSink testEventSink(LifecycleEventCapture capture) {
            return capture::capture;
        }

        @Bean
        public CarveRuntime carvetraceRuntime(EventSink sink) {
            return TestRuntimes.minimalWithSink(sink);
        }

        @Bean
        public CarveAnnotationRegistrar carvetraceAnnotationRegistrar(CarveRuntime runtime) {
            return new CarveAnnotationRegistrar(runtime);
        }

        @Bean
        public CarveBeanPostProcessor carvetraceBeanPostProcessor(
                CarveRuntime runtime, CarveAnnotationRegistrar registrar) {
            return new CarveBeanPostProcessor(runtime, registrar);
        }

        @Bean
        public TestEventEmitter testEventEmitter(CarveAnnotationRegistrar registrar) {
            return new TestEventEmitter(registrar);
        }
    }

    /**
     * Component-scanned consumer that throws on demand so the integration test can drive
     * the error path. The {@code from} value is informational at v0.1.0 — the test invokes
     * the dispatcher directly via {@link TestEventEmitter} rather than through a real source
     * log subscription.
     */
    @Component
    public static class FailingConsumerService {

        private final AtomicInteger invocationCount = new AtomicInteger();

        @CarveConsumer(from = "test-events", ordering = Ordering.CHAIN)
        public void process(CarveEvent event) {
            invocationCount.incrementAndGet();
            // Use the schema-hash bytes as the trigger discriminator — a real consumer would
            // decode the payload protobuf, but the v0.1.0 surface gives the test enough
            // signal via the event's payload bytes.
            String marker = new String(event.payload());
            if (marker.contains("trigger-failure")) {
                throw new RuntimeException("Simulated consumer failure for: " + marker);
            }
        }

        public int invocationCount() {
            return invocationCount.get();
        }

        public void reset() {
            invocationCount.set(0);
        }
    }

    /**
     * Test helper that synthesises a delivery to the registered {@link ConsumerDispatcher}
     * without a real source-log subscription. Mirrors the role the production framework's
     * source-iterator plays in dispatching events to {@code dispatcher.onEvent(...)}.
     */
    public static class TestEventEmitter {

        private final CarveAnnotationRegistrar registrar;

        public TestEventEmitter(CarveAnnotationRegistrar registrar) {
            this.registrar = registrar;
        }

        public void emit(String marker) {
            ConsumerDispatcher dispatcher = registrar.dispatcherFor("FailingConsumerService.process");
            if (dispatcher == null) {
                throw new IllegalStateException(
                        "no dispatcher for FailingConsumerService.process — registrar wiring failed");
            }
            // Build a minimal CarveEvent. The lifecycle integration tests only need the
            // payload bytes for the consumer's switch and (for the future emission test)
            // the event hash for the consumer.error reference. Schema-hash + signature can be
            // synthetic — the dispatcher does not validate them.
            CarveEvent event = SyntheticEvents.buildPayloadOnly(marker.getBytes());
            dispatcher.onEvent(event);
        }
    }
}
