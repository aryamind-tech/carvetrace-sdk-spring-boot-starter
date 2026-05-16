/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import org.springframework.context.ApplicationEvent;

/**
 * Spring application event published when {@code OutboxScheduler} detects a row whose stored MAC
 * does not match the recomputed canonical MAC. Applications hook this for alerting / incident
 * response.
 */
public final class OutboxIntegrityViolationEvent extends ApplicationEvent {

    private final Long entryId;
    private final String producerId;

    public OutboxIntegrityViolationEvent(Object source, Long entryId, String producerId) {
        super(source);
        this.entryId = entryId;
        this.producerId = producerId;
    }

    public Long entryId() {
        return entryId;
    }

    public String producerId() {
        return producerId;
    }
}
