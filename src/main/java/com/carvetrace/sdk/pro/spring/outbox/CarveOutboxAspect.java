/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import com.carvetrace.sdk.pro.spring.outbox.integrity.OutboxIntegrityCalculator;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spring AOP aspect that intercepts {@link CarveOutboxProducer}-annotated method calls.
 *
 * <p>Pipeline :
 *
 * <ol>
 *   <li>Invokes the annotated method via {@link ProceedingJoinPoint#proceed()}.
 *   <li>Reads the return value as a {@code byte[]} (the event payload).
 *   <li>Persists an {@link OutboxEntry} via the configured {@link OutboxRepository} in the
 *       SAME transaction the caller is already in (propagation REQUIRED).
 *   <li>Returns the original method's result to the caller.
 * </ol>
 *
 * <p>If the method does NOT return {@code byte[]}, the aspect throws — v0.1.1 only supports
 * byte payloads (the application must serialise to bytes before returning).
 *
 * <p>If the surrounding transaction rolls back, the persisted OutboxEntry is also rolled back,
 * preserving the dual-write atomicity guarantee.
 */
@Aspect
public class CarveOutboxAspect {

    private final OutboxRepository repository;
    private final OutboxIntegrityCalculator integrity;

    public CarveOutboxAspect(OutboxRepository repository) {
        this(repository, null);
    }

    /** v0.2.8 — overload that wires the row-integrity calculator. {@code null} disables MAC stamping. */
    public CarveOutboxAspect(OutboxRepository repository, OutboxIntegrityCalculator integrity) {
        this.repository = repository;
        this.integrity = integrity;
    }

    @Around("@annotation(com.carvetrace.sdk.pro.spring.outbox.CarveOutboxProducer)")
    @Transactional(propagation = Propagation.REQUIRED)
    public Object intercept(ProceedingJoinPoint pjp) throws Throwable {
        Object result = pjp.proceed();
        if (!(result instanceof byte[] payload)) {
            throw new IllegalStateException(
                    "@CarveOutboxProducer-annotated method " + pjp.getSignature()
                            + " MUST return byte[] (the event payload) ; got "
                            + (result == null ? "null" : result.getClass().getName()));
        }
        MethodSignature ms = (MethodSignature) pjp.getSignature();
        CarveOutboxProducer ann = ms.getMethod().getAnnotation(CarveOutboxProducer.class);
        OutboxEntry entry = new OutboxEntry(
                ann.producerId() == null || ann.producerId().isEmpty() ? "default" : ann.producerId(),
                payload,
                ann.eventType());
        // First save : id is assigned by IDENTITY ; we need it inside the MAC preimage.
        repository.save(entry);
        if (integrity != null) {
            entry.setIntegrityMac(integrity.compute(entry));
            repository.save(entry);
        }
        return result;
    }
}
