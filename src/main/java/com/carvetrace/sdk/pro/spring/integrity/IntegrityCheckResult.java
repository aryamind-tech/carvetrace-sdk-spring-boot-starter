/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import com.carvetrace.protocol.event.EventHash;
import java.time.Duration;
import java.time.Instant;

/**
 * Outcome of a single {@code ChainIntegrityChecker.check(...)} invocation. Returned by the
 * checker, consumed by the scheduler, the REST controller, and the CLI.
 */
public record IntegrityCheckResult(
        Status outcome,
        long eventsChecked,
        long firstDivergenceSeq,
        String divergenceReason,
        Duration duration,
        Instant checkedAt,
        long multiPartyEventsChecked,
        boolean multiPartyAllValid,
        String multiPartyFailureReason,
        long tipSeq,
        EventHash tipHash) {

    public enum Status {
        PASS,
        FAIL,
        ERROR
    }

    public static IntegrityCheckResult pass(long eventsChecked, Duration duration, Instant at) {
        return new IntegrityCheckResult(
                Status.PASS, eventsChecked, -1L, null, duration, at, 0L, true, null, -1L, null);
    }

    public static IntegrityCheckResult fail(
            long eventsChecked,
            long firstDivergenceSeq,
            String reason,
            Duration duration,
            Instant at) {
        return new IntegrityCheckResult(
                Status.FAIL,
                eventsChecked,
                firstDivergenceSeq,
                reason,
                duration,
                at,
                0L,
                true,
                null,
                -1L,
                null);
    }

    public static IntegrityCheckResult error(String reason, Duration duration, Instant at) {
        return new IntegrityCheckResult(
                Status.ERROR, 0L, -1L, reason, duration, at, 0L, true, null, -1L, null);
    }

    /** Re-derive the same result with multi-party stats attached. */
    public IntegrityCheckResult withMultiParty(long checked, boolean allValid, String failureReason) {
        return new IntegrityCheckResult(
                allValid ? outcome : Status.FAIL,
                eventsChecked,
                firstDivergenceSeq,
                divergenceReason,
                duration,
                checkedAt,
                checked,
                allValid,
                failureReason,
                tipSeq,
                tipHash);
    }

    /** v0.2.x — re-derive the same result with tip-of-chain coordinates attached. */
    public IntegrityCheckResult withTip(long tipSeq, EventHash tipHash) {
        return new IntegrityCheckResult(
                outcome,
                eventsChecked,
                firstDivergenceSeq,
                divergenceReason,
                duration,
                checkedAt,
                multiPartyEventsChecked,
                multiPartyAllValid,
                multiPartyFailureReason,
                tipSeq,
                tipHash);
    }
}
