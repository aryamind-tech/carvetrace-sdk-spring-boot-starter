/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import com.carvetrace.sdk.pro.spring.outbox.integrity.OutboxIntegrityCalculator;
import com.carvetrace.sdk.pro.spring.outbox.integrity.OutboxIntegrityViolationEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

/**
 * Polls the outbox table for PENDING rows, hands each row to a configured publisher callback,
 * transitions the status (PUBLISHED on success, FAILED after max retries), and increments
 * retry_count with exponential backoff in between.
 *
 * <p>The publisher callback is a {@code BiConsumer<OutboxEntry, OutboxRepository>} that the
 * application supplies — typically a thin wrapper around {@code EventProducer.send()}. v0.1.1
 * keeps the callback abstract so the same scheduler works for plain RocksDB producers and for
 * future bridges/sinks without coupling.
 *
 * <p>Poll interval and retry cap are configured via {@code carvetrace.outbox.*} properties.
 */
public class OutboxScheduler {

    private static final Logger LOG = Logger.getLogger(OutboxScheduler.class.getName());

    private final OutboxRepository repository;
    private final BiConsumer<OutboxEntry, OutboxRepository> publisher;
    private final int batchSize;
    private final int maxRetries;
    private final long retryBackoffMs;
    // v0.2.1 — Micrometer instrumentation. publishedSuccess / publishedFailure counters,
    // duration timer for publishOne, distribution-summary for end-to-end publish lag (ms
    // from createdAt to publishedAt). pending count is a polled gauge.
    private final Counter publishedSuccessCounter;
    private final Counter publishedFailureCounter;
    private final Timer publishDurationTimer;
    private final DistributionSummary publishLagSummary;
    // v0.2.8 — row-integrity wiring. Both fields nullable for v0.1 callers.
    private final OutboxIntegrityCalculator integrity;
    private final ApplicationEventPublisher events;
    private final Counter tamperedCounter;

    public OutboxScheduler(
            OutboxRepository repository,
            BiConsumer<OutboxEntry, OutboxRepository> publisher,
            int batchSize,
            int maxRetries,
            long retryBackoffMs) {
        this(
                repository,
                publisher,
                batchSize,
                maxRetries,
                retryBackoffMs,
                Metrics.globalRegistry,
                null,
                null);
    }

    /** v0.2.1 overload accepting an explicit MeterRegistry. */
    public OutboxScheduler(
            OutboxRepository repository,
            BiConsumer<OutboxEntry, OutboxRepository> publisher,
            int batchSize,
            int maxRetries,
            long retryBackoffMs,
            MeterRegistry meterRegistry) {
        this(repository, publisher, batchSize, maxRetries, retryBackoffMs, meterRegistry, null, null);
    }

    /** v0.2.8 overload accepting the integrity calculator + Spring event publisher. */
    public OutboxScheduler(
            OutboxRepository repository,
            BiConsumer<OutboxEntry, OutboxRepository> publisher,
            int batchSize,
            int maxRetries,
            long retryBackoffMs,
            MeterRegistry meterRegistry,
            OutboxIntegrityCalculator integrity,
            ApplicationEventPublisher events) {
        this.repository = repository;
        this.publisher = publisher;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.retryBackoffMs = retryBackoffMs;
        this.publishedSuccessCounter = Counter.builder("carvetrace_outbox_published_total")
                .description("Outbox entries successfully published")
                .tag("status", "success")
                .register(meterRegistry);
        this.publishedFailureCounter = Counter.builder("carvetrace_outbox_published_total")
                .description("Outbox entries that failed to publish")
                .tag("status", "failure")
                .register(meterRegistry);
        this.publishDurationTimer = Timer.builder("carvetrace_outbox_publish_duration_seconds")
                .description("Latency of a single publishOne attempt")
                .publishPercentileHistogram()
                .register(meterRegistry);
        this.publishLagSummary = DistributionSummary
                .builder("carvetrace_outbox_publish_lag_seconds")
                .description("Lag in seconds between OutboxEntry creation and successful publish")
                .baseUnit("seconds")
                .publishPercentileHistogram()
                .register(meterRegistry);
        Gauge.builder("carvetrace_outbox_pending_count", this, OutboxScheduler::pendingCount)
                .description("Number of pending outbox entries (polled gauge)")
                .register(meterRegistry);
        this.tamperedCounter = Counter.builder("carvetrace_outbox_tampered_total")
                .description("Outbox rows whose stored HMAC did not match the recomputed MAC")
                .register(meterRegistry);
        this.integrity = integrity;
        this.events = events;
    }

    /** v0.2.1 — gauge support for pending count. */
    long pendingCount() {
        try {
            return repository.countByStatus(OutboxEntry.Status.PENDING);
        } catch (Exception e) {
            return -1L;
        }
    }

    /**
     * One scheduler tick. {@link Scheduled} triggers this — interval is configured via
     * {@code carvetrace.outbox.poll-interval-ms} (default 100 ms).
     */
    @Scheduled(fixedDelayString = "${carvetrace.outbox.poll-interval-ms:100}")
    public void publishPending() {
        List<OutboxEntry> pending;
        try {
            pending = repository.findByStatus(
                    OutboxEntry.Status.PENDING, PageRequest.of(0, batchSize));
        } catch (Exception e) {
            LOG.log(Level.WARNING, "outbox poll failed: " + e.getMessage());
            return;
        }
        for (OutboxEntry entry : pending) {
            publishOne(entry);
        }
    }

    @Transactional
    protected void publishOne(OutboxEntry entry) {
        // v0.2.8 — verify the row-integrity MAC before doing anything else. Legacy rows
        // (all-zero MAC from the migration) are skipped so existing data continues to flow ;
        // every row written by the v0.2.8 aspect carries a real MAC.
        if (integrity != null && !OutboxIntegrityCalculator.isLegacy(entry)) {
            if (!integrity.verify(entry)) {
                entry.setStatus(OutboxEntry.Status.TAMPERED);
                repository.save(entry);
                tamperedCounter.increment();
                LOG.severe(
                        "OUTBOX ROW INTEGRITY VIOLATION entry="
                                + entry.getId()
                                + " producer="
                                + entry.getProducerId()
                                + " — marking TAMPERED, will NOT publish");
                if (events != null) {
                    events.publishEvent(
                            new OutboxIntegrityViolationEvent(
                                    this, entry.getId(), entry.getProducerId()));
                }
                return;
            }
        }
        // Exponential backoff : skip if recent retry too soon ago.
        if (entry.getRetryCount() > 0) {
            long backoff = Math.min(
                    retryBackoffMs * (1L << Math.min(entry.getRetryCount(), 10)),
                    60_000L);
            long sinceCreation = System.currentTimeMillis() - entry.getCreatedAt().toEpochMilli();
            if (sinceCreation < backoff) return;
        }
        Timer.Sample sample = Timer.start();
        try {
            entry.setStatus(OutboxEntry.Status.PUBLISHING);
            repository.save(entry);
            publisher.accept(entry, repository);
            Instant publishedAt = Instant.now();
            entry.setStatus(OutboxEntry.Status.PUBLISHED);
            entry.setPublishedAt(publishedAt);
            repository.save(entry);
            sample.stop(publishDurationTimer);
            publishedSuccessCounter.increment();
            long lagSeconds = (publishedAt.toEpochMilli() - entry.getCreatedAt().toEpochMilli()) / 1000L;
            publishLagSummary.record(Math.max(0L, lagSeconds));
        } catch (Exception e) {
            sample.stop(publishDurationTimer);
            publishedFailureCounter.increment();
            entry.setRetryCount(entry.getRetryCount() + 1);
            if (entry.getRetryCount() >= maxRetries) {
                entry.setStatus(OutboxEntry.Status.FAILED);
                LOG.log(Level.WARNING,
                        "outbox entry " + entry.getId() + " FAILED after "
                                + entry.getRetryCount() + " retries: " + e.getMessage());
            } else {
                entry.setStatus(OutboxEntry.Status.PENDING);
            }
            repository.save(entry);
        }
    }
}
