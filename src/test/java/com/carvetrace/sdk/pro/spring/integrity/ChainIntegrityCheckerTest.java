/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.chain.HashComputer;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

class ChainIntegrityCheckerTest {

    private static final byte[] EMPTY_SCHEMA = new byte[EventHash.LENGTH];
    private static final byte[] PRODUCER_KEY_FP =
            new byte[HashComputer.PRODUCER_KEY_FINGERPRINT_LENGTH];
    private static final byte[] EMPTY_SIG = new byte[0];

    private static final ApplicationEventPublisher NO_OP_PUBLISHER =
            new ApplicationEventPublisher() {
                @Override
                public void publishEvent(ApplicationEvent event) {}

                @Override
                public void publishEvent(Object event) {}
            };

    private static List<CarveEvent> buildChain(int n) {
        List<CarveEvent> chain = new ArrayList<>(n);
        EventHash parent = EventHash.GENESIS;
        for (int i = 0; i < n; i++) {
            byte[] payload = ("event-" + i).getBytes();
            EventHash hash =
                    HashComputer.computeHash(
                            parent, i, EMPTY_SCHEMA, PRODUCER_KEY_FP, payload, List.of());
            chain.add(
                    new CarveEvent(
                            hash,
                            parent,
                            i,
                            EMPTY_SCHEMA,
                            PRODUCER_KEY_FP,
                            payload,
                            EMPTY_SIG,
                            List.of()));
            parent = hash;
        }
        return chain;
    }

    private static CarveEvent tamperPayload(CarveEvent ev, byte[] newPayload) {
        return new CarveEvent(
                ev.hash(),
                ev.parentHash(),
                ev.hlc(),
                ev.schemaHash(),
                ev.producerKeyFingerprint(),
                newPayload,
                ev.producerSignature(),
                ev.intendedAfter());
    }

    @Test
    void passOnValidChain() {
        List<CarveEvent> chain = buildChain(100);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, mr, NO_OP_PUBLISHER);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.eventsChecked()).isEqualTo(100L);
        assertThat(r.firstDivergenceSeq()).isEqualTo(-1L);
        assertThat(mr.find("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "pass")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(mr.find("carvetrace_chain_integrity_events_checked_total")
                        .counter()
                        .count())
                .isEqualTo(100.0);
    }

    @Test
    void failWithFirstDivergenceSeqOnTamper() {
        List<CarveEvent> chain = new ArrayList<>(buildChain(20));
        chain.set(7, tamperPayload(chain.get(7), "TAMPERED".getBytes()));
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        AtomicReference<Object> publishedRef = new AtomicReference<>();
        ApplicationEventPublisher publisher =
                new ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(ApplicationEvent event) {
                        publishedRef.set(event);
                    }

                    @Override
                    public void publishEvent(Object event) {
                        publishedRef.set(event);
                    }
                };
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, mr, publisher);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.FAIL);
        assertThat(r.firstDivergenceSeq()).isEqualTo(7L);
        assertThat(r.divergenceReason()).contains("hash mismatch");
        assertThat(mr.find("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "fail")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(publishedRef.get()).isInstanceOf(ChainIntegrityDivergenceEvent.class);
        ChainIntegrityDivergenceEvent ev = (ChainIntegrityDivergenceEvent) publishedRef.get();
        assertThat(ev.result().firstDivergenceSeq()).isEqualTo(7L);
    }

    @Test
    void rangeCheckHonoursWindow() {
        List<CarveEvent> chain = buildChain(50);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, mr, NO_OP_PUBLISHER);
        EventHash expected = chain.get(9).hash();
        IntegrityCheckResult r = checker.checkRange(10, 20, expected);
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.eventsChecked()).isEqualTo(10L);
    }

    @Test
    void errorWhenFromSeqExceedsChainLength() {
        List<CarveEvent> chain = buildChain(3);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, mr, NO_OP_PUBLISHER);
        IntegrityCheckResult r = checker.checkRange(10, 20, EventHash.GENESIS);
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.ERROR);
        assertThat(mr.find("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "error")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void supplierExceptionSurfacesAsError() {
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> {
                            throw new IllegalStateException("RocksDB closed");
                        },
                        mr,
                        NO_OP_PUBLISHER);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.ERROR);
        assertThat(r.divergenceReason()).contains("RocksDB closed");
    }

    @Test
    void emptyChainPasses() {
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        Iterator<CarveEvent> empty = List.<CarveEvent>of().iterator();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(() -> empty, mr, NO_OP_PUBLISHER);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.eventsChecked()).isEqualTo(0L);
    }
}
