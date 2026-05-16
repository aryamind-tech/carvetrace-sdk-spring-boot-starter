/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method whose return value should be persisted to the {@code carvetrace_outbox} table in
 * the SAME database transaction the method is participating in. The {@link OutboxScheduler}
 * picks the row up asynchronously and publishes it to the producer's RocksDB chain via
 * {@code EventProducer}.
 *
 * <p>The outbox pattern guarantees : the application's business write (DB row) and the chain
 * write are consistent. If the DB transaction rolls back, the outbox row never lands ; the chain
 * never sees the event. If the DB commits, the chain WILL receive the event eventually (next
 * scheduler tick), with retry on transient failure.
 *
 * <p>v0.1.1 contract : the annotated method MUST return a {@code byte[]} (the event payload). A
 * future release will support {@code @PII}-annotated POJOs that the aspect serialises.
 *
 * <p>Activated by {@code carvetrace.outbox.enabled=true} in {@code application.yml}.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface CarveOutboxProducer {
    /** Producer id for the chain write ; defaults to the empty string (i.e., the default producer). */
    String producerId() default "";

    /** Optional event-type label for the F-STORE-QUERY-1 type index. Empty = no type tag. */
    String eventType() default "";

    /** Reserved : when true, the scheduler MUST NOT publish the same payload twice (matched by
     *  the row's primary key). v0.1.1 honours the row's status state machine which already
     *  achieves this — the flag is preserved for future SHA-256-based dedup. */
    boolean idempotent() default true;
}
