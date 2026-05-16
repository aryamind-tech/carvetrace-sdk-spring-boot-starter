/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring.lifecycle;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.CarveEvent;
import java.util.List;

/**
 * Test-only factory that builds minimal {@link CarveEvent} instances suitable for driving the
 * {@link com.carvetrace.sdk.pro.consumer.ConsumerDispatcher} during the F-14 closure integration
 * tests (prompt 09.07.1). The dispatcher does not validate the schema-hash, fingerprint, or
 * signature on inbound events — that is the verifier's job — so synthetic byte fillers suffice
 * for exercising the error-reporter / metrics seam.
 */
final class SyntheticEvents {

    private SyntheticEvents() {}

    /**
     * Build a single-party {@link CarveEvent} with the supplied {@code payload} and zero-filled
     * crypto fields. Hash and parent hash are {@link EventHash#GENESIS} so the event is
     * self-consistent for the dispatcher's purposes.
     */
    static CarveEvent buildPayloadOnly(byte[] payload) {
        byte[] zeroes32 = new byte[EventHash.LENGTH];
        return new CarveEvent(
                EventHash.GENESIS,
                EventHash.GENESIS,
                /* hlc */ 0L,
                /* schemaHash */ zeroes32,
                /* producerKeyFingerprint */ zeroes32,
                payload,
                /* producerSignature */ new byte[0],
                /* intendedAfter */ List.of());
    }
}
