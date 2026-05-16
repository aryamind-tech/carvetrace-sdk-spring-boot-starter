/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.stereotype.Component;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 5.1 — full Spring Boot integration test of the outbox pattern :
 *
 * <ol>
 *   <li>{@code @CarveOutboxProducer}-annotated method called from a
 *       {@code @Transactional} business method.
 *   <li>Aspect intercepts + saves an OutboxEntry in the same DB transaction.
 *   <li>OutboxScheduler picks the row up + invokes the publisher callback.
 *   <li>Publisher transitions the row to PUBLISHED.
 * </ol>
 *
 * <p>Uses H2 in-memory + JPA + Spring Boot's auto-DDL. No real chain — the publisher just
 * counts invocations to keep the test self-contained.
 */
@SpringBootTest(classes = OutboxIntegrationTest.TestApp.class,
        properties = {
                "spring.autoconfigure.exclude="
                        + "com.carvetrace.sdk.pro.spring.CarveAutoConfiguration,"
                        + "com.carvetrace.sdk.pro.spring.tsa.CarveTsaAutoConfiguration"
        })
@TestPropertySource(properties = {
        "carvetrace.outbox.enabled=true",
        "carvetrace.outbox.poll-interval-ms=100",
        // v0.2.8 — this test pre-dates row-integrity ; keep the surface unchanged for
        // backward compat. OutboxIntegrityIntegrationTest exercises the integrity path.
        "carvetrace.outbox.integrity.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:outboxtest;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"
})
@DirtiesContext
class OutboxIntegrationTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {

        static final AtomicInteger publisherCalls = new AtomicInteger(0);

        @Bean
        BiConsumer<OutboxEntry, OutboxRepository> recordingPublisher() {
            return (e, repo) -> publisherCalls.incrementAndGet();
        }

        @Bean
        BusinessService businessService() { return new BusinessService(); }
    }

    @Component
    static class BusinessService {
        @CarveOutboxProducer(producerId = "payments", eventType = "payment.processed")
        @Transactional
        public byte[] makePayment(String txId) {
            return ("{\"tx_id\":\"" + txId + "\"}").getBytes();
        }
    }

    @Autowired BusinessService svc;
    @Autowired OutboxRepository repo;

    @Test
    void annotated_method_persists_outbox_row_and_scheduler_publishes() throws Exception {
        TestApp.publisherCalls.set(0);
        svc.makePayment("tx-1");
        svc.makePayment("tx-2");
        // Wait up to 5s for the scheduler to pick up the rows.
        long deadline = System.currentTimeMillis() + 5000;
        while (TestApp.publisherCalls.get() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(TestApp.publisherCalls.get()).isGreaterThanOrEqualTo(2);
        List<OutboxEntry> rows = repo.findAll();
        assertThat(rows).hasSize(2);
        // Wait for the status to flip to PUBLISHED.
        deadline = System.currentTimeMillis() + 5000;
        while (rows.stream().anyMatch(r -> r.getStatus() != OutboxEntry.Status.PUBLISHED)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            rows = repo.findAll();
        }
        assertThat(rows).allSatisfy(r ->
                assertThat(r.getStatus()).isEqualTo(OutboxEntry.Status.PUBLISHED));
        assertThat(rows).allSatisfy(r ->
                assertThat(r.getProducerId()).isEqualTo("payments"));
        assertThat(rows).allSatisfy(r ->
                assertThat(r.getEventType()).isEqualTo("payment.processed"));
    }
}
