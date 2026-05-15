/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package io.carvetrace.sdk.pro.spring.outbox;

import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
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

    public OutboxScheduler(
            OutboxRepository repository,
            BiConsumer<OutboxEntry, OutboxRepository> publisher,
            int batchSize,
            int maxRetries,
            long retryBackoffMs) {
        this.repository = repository;
        this.publisher = publisher;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.retryBackoffMs = retryBackoffMs;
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
        // Exponential backoff : skip if recent retry too soon ago.
        if (entry.getRetryCount() > 0) {
            long backoff = Math.min(
                    retryBackoffMs * (1L << Math.min(entry.getRetryCount(), 10)),
                    60_000L);
            long sinceCreation = System.currentTimeMillis() - entry.getCreatedAt().toEpochMilli();
            if (sinceCreation < backoff) return;
        }
        try {
            entry.setStatus(OutboxEntry.Status.PUBLISHING);
            repository.save(entry);
            publisher.accept(entry, repository);
            entry.setStatus(OutboxEntry.Status.PUBLISHED);
            entry.setPublishedAt(Instant.now());
            repository.save(entry);
        } catch (Exception e) {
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
