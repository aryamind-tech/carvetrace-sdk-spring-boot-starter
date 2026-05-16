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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;

class IntegrityStateStorePersistenceTest {

    private static final byte[] SCHEMA = new byte[EventHash.LENGTH];
    private static final byte[] FP = new byte[HashComputer.PRODUCER_KEY_FINGERPRINT_LENGTH];

    private static final ApplicationEventPublisher NO_OP =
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
                    HashComputer.computeHash(parent, i, SCHEMA, FP, payload, List.of());
            chain.add(
                    new CarveEvent(hash, parent, i, SCHEMA, FP, payload, new byte[0], List.of()));
            parent = hash;
        }
        return chain;
    }

    @Test
    void in_memory_store_round_trips_state() {
        IntegrityStateStore store = new InMemoryIntegrityStateStore();
        assertThat(store.load()).isEmpty();
        EventHash h = new EventHash(new byte[32]);
        store.save(new IntegrityStateStore.State(42L, h, Instant.parse("2026-05-16T14:00:00Z")));
        Optional<IntegrityStateStore.State> r = store.load();
        assertThat(r).isPresent();
        assertThat(r.get().lastCheckedSeq()).isEqualTo(42L);
        assertThat(r.get().lastCheckedHash()).isEqualTo(h);
        store.clear();
        assertThat(store.load()).isEmpty();
    }

    @Test
    void successful_check_populates_tip_seq_and_hash() {
        List<CarveEvent> chain = buildChain(5);
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, new SimpleMeterRegistry(), NO_OP);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.tipSeq()).isEqualTo(4L);
        assertThat(r.tipHash()).isEqualTo(chain.get(4).hash());
    }

    @Test
    void empty_chain_check_leaves_tip_null() {
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> List.<CarveEvent>of().iterator(),
                        new SimpleMeterRegistry(),
                        NO_OP);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.tipHash()).isNull();
    }

    @Test
    void scheduler_persists_state_after_successful_tick() {
        List<CarveEvent> chain = buildChain(3);
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, new SimpleMeterRegistry(), NO_OP);
        IntegrityStateStore store = new InMemoryIntegrityStateStore();
        ConfigurableApplicationContext ctx = org.mockito.Mockito.mock(ConfigurableApplicationContext.class);
        ChainIntegrityScheduler scheduler =
                new ChainIntegrityScheduler(
                        checker, CarveIntegrityProperties.defaults(), ctx, store);
        scheduler.runOnce();
        Optional<IntegrityStateStore.State> persisted = store.load();
        assertThat(persisted).isPresent();
        assertThat(persisted.get().lastCheckedSeq()).isEqualTo(2L);
        assertThat(persisted.get().lastCheckedHash()).isEqualTo(chain.get(2).hash());
    }

    @Test
    void scheduler_uses_persisted_state_for_incremental_check_when_full_check_disabled() {
        List<CarveEvent> chain = buildChain(5);
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, new SimpleMeterRegistry(), NO_OP);
        IntegrityStateStore store = new InMemoryIntegrityStateStore();
        // Persist a watermark at seq=2 BEFORE the first tick.
        store.save(
                new IntegrityStateStore.State(
                        2L, chain.get(2).hash(), Instant.parse("2026-05-16T10:00:00Z")));
        ConfigurableApplicationContext ctx = org.mockito.Mockito.mock(ConfigurableApplicationContext.class);
        // full-check-on-startup=false so the scheduler reads the persisted watermark.
        CarveIntegrityProperties props =
                new CarveIntegrityProperties(true, 600_000L, false, false);
        ChainIntegrityScheduler scheduler = new ChainIntegrityScheduler(checker, props, ctx, store);
        // Skip full-check-on-startup logic ; mark firstTick consumed.
        scheduler.primeStateForTest(
                new IntegrityStateStore.State(
                        2L, chain.get(2).hash(), Instant.parse("2026-05-16T10:00:00Z")));
        IntegrityCheckResult r = scheduler.runOnce();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        // Incremental walked only events 3 and 4.
        assertThat(r.eventsChecked()).isEqualTo(2L);
        // Tip now sits at seq=4.
        assertThat(r.tipSeq()).isEqualTo(4L);
        assertThat(r.tipHash()).isEqualTo(chain.get(4).hash());
        // State store reflects the new watermark.
        assertThat(store.load().orElseThrow().lastCheckedSeq()).isEqualTo(4L);
    }

    @Test
    void full_check_on_startup_overrides_persisted_state() {
        List<CarveEvent> chain = buildChain(4);
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, new SimpleMeterRegistry(), NO_OP);
        IntegrityStateStore store = new InMemoryIntegrityStateStore();
        store.save(
                new IntegrityStateStore.State(
                        1L, chain.get(1).hash(), Instant.parse("2026-05-16T10:00:00Z")));
        ConfigurableApplicationContext ctx = org.mockito.Mockito.mock(ConfigurableApplicationContext.class);
        // Default props : full-check-on-startup=true.
        ChainIntegrityScheduler scheduler =
                new ChainIntegrityScheduler(
                        checker, CarveIntegrityProperties.defaults(), ctx, store);
        IntegrityCheckResult r = scheduler.runOnce();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        // Full check walked all 4 events, NOT just the 2 past the watermark.
        assertThat(r.eventsChecked()).isEqualTo(4L);
        assertThat(r.tipSeq()).isEqualTo(3L);
    }

    @Test
    void failed_check_does_not_persist_watermark() {
        List<CarveEvent> chain = new ArrayList<>(buildChain(3));
        // Tamper seq=1's payload to break the cascade.
        CarveEvent tampered =
                new CarveEvent(
                        chain.get(1).hash(),
                        chain.get(1).parentHash(),
                        chain.get(1).hlc(),
                        chain.get(1).schemaHash(),
                        chain.get(1).producerKeyFingerprint(),
                        "TAMPERED".getBytes(),
                        chain.get(1).producerSignature(),
                        chain.get(1).intendedAfter());
        chain.set(1, tampered);
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, new SimpleMeterRegistry(), NO_OP);
        IntegrityStateStore store = new InMemoryIntegrityStateStore();
        ConfigurableApplicationContext ctx = org.mockito.Mockito.mock(ConfigurableApplicationContext.class);
        ChainIntegrityScheduler scheduler =
                new ChainIntegrityScheduler(
                        checker, CarveIntegrityProperties.defaults(), ctx, store);
        IntegrityCheckResult r = scheduler.runOnce();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.FAIL);
        // No watermark saved — store remains empty so the next boot re-walks from genesis.
        assertThat(store.load()).isEmpty();
    }
}
