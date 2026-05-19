/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.verify.tsa.TsaClient;
import com.carvetrace.verify.tsa.TsaException;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — minimal seam between {@link TsaScheduler} and the
 * underlying RFC 3161 client.
 *
 * <p>The scheduler depends on this interface (single method) rather than the full
 * {@link TsaClient} so :
 *
 * <ul>
 *   <li>Tests can lambda-stub the source ({@code TsaClient} is {@code final} and can't be
 *       subclassed)
 *   <li>Operators can wrap multiple QTSPs in a custom failover chain without coupling the
 *       scheduler to the TsaClient.Builder API
 * </ul>
 *
 * <p>The default implementation wraps a {@link TsaClient} verbatim — see
 * {@link CarveTimestampingAutoConfiguration#carveTimestampingTsaTokenSource(TsaClient)}.
 */
@FunctionalInterface
public interface TsaTokenSource {

    /**
     * Request an RFC 3161 token covering {@code chainHead}. The implementation is responsible
     * for failover across multiple QTSPs and surfaces a {@link TsaException} when every
     * configured provider failed.
     */
    TsaClient.TsaResult requestToken(byte[] chainHead) throws TsaException;
}
