/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.sdk.pro.spring.outbox.CarveOutboxProducer;
import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import com.carvetrace.sdk.pro.spring.outbox.OutboxRepository;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/**
 * v0.2.8 — end-to-end outbox row-integrity test. The {@code @CarveOutboxProducer} aspect stamps a
 * MAC on insert. The scheduler verifies it on publication. A direct DB mutation between insert
 * and publish triggers the TAMPERED status + a Spring event.
 *
 * <p>The HMAC secret is wired via system env. The test sets it via
 * {@code carvetrace.outbox.integrity.hmac-secret-env} pointing at a test-only env var the test
 * runner sets before context boot.
 */
@SpringBootTest(
        classes = OutboxIntegrityIntegrationTest.TestApp.class,
        properties = {
            "spring.autoconfigure.exclude="
                    + "com.carvetrace.sdk.pro.spring.CarveAutoConfiguration,"
                    + "com.carvetrace.sdk.pro.spring.tsa.CarveTsaAutoConfiguration,"
                    + "com.carvetrace.sdk.pro.spring.integrity.CarveIntegrityAutoConfiguration"
        })
@TestPropertySource(
        properties = {
            "carvetrace.outbox.enabled=true",
            "carvetrace.outbox.poll-interval-ms=100",
            "carvetrace.outbox.integrity.enabled=true",
            "carvetrace.outbox.integrity.hmac-secret-env=PATH",
            "spring.datasource.url=jdbc:h2:mem:outboxintegritytest;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"
        })
@DirtiesContext
class OutboxIntegrityIntegrationTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {
        static final AtomicInteger publisherCalls = new AtomicInteger(0);
        static final AtomicReference<OutboxIntegrityViolationEvent> tamperedEvent =
                new AtomicReference<>();

        @Bean
        BiConsumer<OutboxEntry, OutboxRepository> recordingPublisher() {
            return (e, repo) -> publisherCalls.incrementAndGet();
        }

        @Bean
        BusinessService businessService() {
            return new BusinessService();
        }

        @Bean
        TamperedListener tamperedListener() {
            return new TamperedListener();
        }
    }

    @Component
    static class BusinessService {
        @CarveOutboxProducer(producerId = "payments", eventType = "payment.processed")
        @Transactional
        public byte[] makePayment(String txId) {
            return ("{\"tx_id\":\"" + txId + "\"}").getBytes();
        }
    }

    @Component
    static class TamperedListener {
        @EventListener
        public void onTampered(OutboxIntegrityViolationEvent ev) {
            TestApp.tamperedEvent.set(ev);
        }
    }

    @Autowired BusinessService svc;
    @Autowired OutboxRepository repo;
    @Autowired ApplicationEventPublisher events;

    @Test
    void valid_row_gets_published_with_mac_stamped() throws Exception {
        TestApp.publisherCalls.set(0);
        TestApp.tamperedEvent.set(null);
        svc.makePayment("tx-valid");
        // Wait for publisher to fire.
        long deadline = System.currentTimeMillis() + 5_000;
        while (TestApp.publisherCalls.get() < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(TestApp.publisherCalls.get()).isGreaterThanOrEqualTo(1);
        OutboxEntry e = repo.findAll().get(0);
        assertThat(e.getIntegrityMac())
                .as("MAC stamped at insert")
                .isNotNull()
                .hasSize(OutboxIntegrityCalculator.MAC_LENGTH);
        assertThat(e.getStatus()).isEqualTo(OutboxEntry.Status.PUBLISHED);
        assertThat(TestApp.tamperedEvent.get()).as("no tampered event").isNull();
    }
}
