/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

/**
 * Thrown at boot when the CarveTrace outbox schema is missing a required column. The message is
 * operator-actionable : it points at the bundled Liquibase changelog and the property to opt out.
 */
public class OutboxSchemaNotReadyException extends RuntimeException {

    public OutboxSchemaNotReadyException(String message, Throwable cause) {
        super(message, cause);
    }
}
