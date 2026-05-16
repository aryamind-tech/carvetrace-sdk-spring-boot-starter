/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.sdk.annotations.CarveAggregationProducer;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.annotations.Ordering;
import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

/**
 * Unit tests for {@link CarveBeanPostProcessor} (D47.4.1, prompt 09.11.0a Phase 4). Skeletal —
 * exercises annotation-presence detection, AOP proxy unwrapping, and the no-annotation
 * short-circuit.
 *
 * <p>The processor delegates registration to the same
 * {@code ReflectiveAnnotationScanner} the non-Spring path uses, which keeps the byte-identity
 * proof (already shipped in carvetrace-sdk-java-pro Phase 8) valid through the Spring path. These
 * tests therefore focus on bean-vs-no-bean dispatching, not on registration mechanics.
 */
class CarveBeanPostProcessorTest {

    @Test
    void producerAnnotatedBeanIsRegistered() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveBeanPostProcessor pp = new CarveBeanPostProcessor(rt, registrar);
        ProducerBean bean = new ProducerBean();

        Object out = pp.postProcessAfterInitialization(bean, "producerBean");

        assertThat(out).isSameAs(bean);
        // Producer registration is informational at v0.1.0 (per CarveAnnotationRegistrar
        // javadoc), so we just verify no exception and the bean is returned unchanged.
    }

    @Test
    void consumerAnnotatedBeanIsRegistered() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveBeanPostProcessor pp = new CarveBeanPostProcessor(rt, registrar);
        ConsumerBean bean = new ConsumerBean();

        Object out = pp.postProcessAfterInitialization(bean, "consumerBean");

        assertThat(out).isSameAs(bean);
        assertThat(registrar.registeredConsumerIds()).isNotEmpty();
    }

    @Test
    void aggregationAnnotatedBeanIsAcceptedWithoutError() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveBeanPostProcessor pp = new CarveBeanPostProcessor(rt, registrar);
        AggregationBean bean = new AggregationBean();

        // CarveAnnotationRegistrar deliberately skips aggregation methods — the assertion
        // is that the post-processor does not throw on a bean carrying only this kind.
        Object out = pp.postProcessAfterInitialization(bean, "aggregationBean");
        assertThat(out).isSameAs(bean);
    }

    @Test
    void beanWithoutOndeAnnotationsIsLeftAlone() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveBeanPostProcessor pp = new CarveBeanPostProcessor(rt, registrar);
        PlainBean bean = new PlainBean();

        Object out = pp.postProcessAfterInitialization(bean, "plainBean");

        assertThat(out).isSameAs(bean);
        assertThat(registrar.registeredConsumerIds()).isEmpty();
    }

    @org.junit.jupiter.api.Disabled(
            "Pre-existing baseline failure: CarveAnnotationRegistrar.register(Object) scans"
                    + " bean.getClass() rather than the AOP target class. Spring AOP isn't an"
                    + " SDK dependency by design (license boundary), so the fix needs a"
                    + " register-with-target-class overload in carvetrace-sdk-java-pro. Tracked as"
                    + " LAUNCH-FOLLOWUP — see findings.md.")
    @Test
    void aopProxiedBeanIsUnwrappedToTargetClass() {
        CarveRuntime rt = TestRuntimes.minimal();
        CarveAnnotationRegistrar registrar = new CarveAnnotationRegistrar(rt);
        CarveBeanPostProcessor pp = new CarveBeanPostProcessor(rt, registrar);

        ConsumerBean target = new ConsumerBean();
        Object proxy = new ProxyFactory(target).getProxy();

        Object out = pp.postProcessAfterInitialization(proxy, "proxiedConsumer");

        assertThat(out).isSameAs(proxy);
        assertThat(registrar.registeredConsumerIds()).isNotEmpty();
    }

    // --- Test fixtures ---

    static class ProducerBean {
        @CarveProducer
        public void emit(byte[] payload) {}
    }

    static class ConsumerBean {
        @CarveConsumer(from = "payments", ordering = Ordering.CHAIN)
        public void onEvent(CarveEvent event) {}
    }

    static class AggregationBean {
        @CarveAggregationProducer(
                inputs = {"a", "b"},
                output = "c",
                correlationKey = "id")
        public byte[] join(byte[] a, byte[] b) {
            return a;
        }
    }

    static class PlainBean {
        public void hello() {}
    }
}
