/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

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
        Instant checkedAt) {

    public enum Status {
        PASS,
        FAIL,
        ERROR
    }

    public static IntegrityCheckResult pass(long eventsChecked, Duration duration, Instant at) {
        return new IntegrityCheckResult(Status.PASS, eventsChecked, -1L, null, duration, at);
    }

    public static IntegrityCheckResult fail(
            long eventsChecked, long firstDivergenceSeq, String reason, Duration duration, Instant at) {
        return new IntegrityCheckResult(
                Status.FAIL, eventsChecked, firstDivergenceSeq, reason, duration, at);
    }

    public static IntegrityCheckResult error(String reason, Duration duration, Instant at) {
        return new IntegrityCheckResult(Status.ERROR, 0L, -1L, reason, duration, at);
    }
}
