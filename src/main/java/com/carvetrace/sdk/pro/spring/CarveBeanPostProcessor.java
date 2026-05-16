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

import com.carvetrace.sdk.annotations.CarveAggregationProducer;
import com.carvetrace.sdk.annotations.CarveConsumer;
import com.carvetrace.sdk.annotations.CarveProducer;
import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.lang.reflect.Method;
import java.util.Objects;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Spring {@link BeanPostProcessor} that auto-registers Carvetrace-annotated beans through the existing
 * {@link CarveAnnotationRegistrar}. Created by {@link CarveAutoConfiguration} (D47.4.1, prompt
 * 09.11.0a).
 *
 * <p>For every Spring bean post-construction, the processor:
 *
 * <ol>
 *   <li>Resolves the bean's actual target class via {@link AopUtils#getTargetClass(Object)} so
 *       AOP-proxied beans (e.g., {@code @Transactional}-wrapped) are correctly inspected.
 *   <li>Walks declared methods looking for {@link CarveProducer}, {@link CarveConsumer}, or
 *       {@link CarveAggregationProducer}.
 *   <li>If any are present, hands the bean to {@link CarveAnnotationRegistrar#register(Object)},
 *       which delegates to the same {@code ReflectiveAnnotationScanner} the non-Spring path
 *       uses — keeping the Spring-vs-direct cross-path identity.
 * </ol>
 *
 * <p>The runtime reference is held to support post-registration hooks; v0.1.0 only uses it for
 * the actuator endpoint, but holding it now avoids a follow-up signature change.
 */
public class CarveBeanPostProcessor implements BeanPostProcessor {

    private final CarveRuntime runtime;
    private final CarveAnnotationRegistrar registrar;

    public CarveBeanPostProcessor(CarveRuntime runtime, CarveAnnotationRegistrar registrar) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.registrar = Objects.requireNonNull(registrar, "registrar");
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName)
            throws BeansException {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        if (hasOndeAnnotations(targetClass)) {
            registrar.register(bean);
        }
        return bean;
    }

    /** Visible for test introspection. */
    public CarveRuntime runtime() {
        return runtime;
    }

    /** Visible for test introspection. */
    public CarveAnnotationRegistrar registrar() {
        return registrar;
    }

    private static boolean hasOndeAnnotations(Class<?> clazz) {
        for (Method method : clazz.getDeclaredMethods()) {
            if (method.isAnnotationPresent(CarveProducer.class)
                    || method.isAnnotationPresent(CarveConsumer.class)
                    || method.isAnnotationPresent(CarveAggregationProducer.class)) {
                return true;
            }
        }
        return false;
    }
}
