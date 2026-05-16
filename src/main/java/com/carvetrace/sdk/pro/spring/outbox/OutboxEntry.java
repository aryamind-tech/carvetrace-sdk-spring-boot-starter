/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * v0.1.1 outbox row. One per (annotated-method-call → event-to-chain) intent. The
 * {@link OutboxScheduler} reads PENDING rows, publishes them to the chain, transitions the
 * status, retries on transient failure with exponential backoff (capped by
 * {@code carvetrace.outbox.max-retries}).
 */
@Entity
@Table(name = "carvetrace_outbox", indexes = {
        @Index(name = "idx_carvetrace_outbox_status_created", columnList = "status,created_at")
})
public class OutboxEntry {

    public enum Status { PENDING, PUBLISHING, PUBLISHED, FAILED, TAMPERED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String producerId;

    @Lob
    private byte[] payload;

    private String eventType;

    @Lob
    private byte[] intendedAfter;

    private Instant createdAt;

    private Instant publishedAt;

    private int retryCount;

    @Enumerated(EnumType.STRING)
    private Status status;

    /**
     * v0.2.8 — HMAC-SHA256 over the canonical preimage
     * {@code id || created_at || payload || event_type || producer_id}. Computed at insert by
     * {@link integrity.OutboxIntegrityCalculator}, re-verified at publication by the scheduler.
     * Rows inserted before v0.2.8 carry the all-zero 32-byte default and are treated as
     * {@code legacy} (skipped by integrity verification — operators run the rotation script to
     * backfill).
     */
    @Lob
    private byte[] integrityMac;

    public OutboxEntry() {}

    public OutboxEntry(String producerId, byte[] payload, String eventType) {
        this.producerId = producerId;
        this.payload = payload;
        this.eventType = eventType;
        this.intendedAfter = new byte[0];
        this.createdAt = Instant.now();
        this.retryCount = 0;
        this.status = Status.PENDING;
    }

    public Long getId() { return id; }
    public String getProducerId() { return producerId; }
    public byte[] getPayload() { return payload; }
    public String getEventType() { return eventType; }
    public byte[] getIntendedAfter() { return intendedAfter; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPublishedAt() { return publishedAt; }
    public int getRetryCount() { return retryCount; }
    public Status getStatus() { return status; }

    public void setId(Long id) { this.id = id; }
    public void setProducerId(String producerId) { this.producerId = producerId; }
    public void setPayload(byte[] payload) { this.payload = payload; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public void setIntendedAfter(byte[] intendedAfter) { this.intendedAfter = intendedAfter; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public void setPublishedAt(Instant publishedAt) { this.publishedAt = publishedAt; }
    public void setRetryCount(int retryCount) { this.retryCount = retryCount; }
    public void setStatus(Status status) { this.status = status; }

    public byte[] getIntegrityMac() { return integrityMac; }
    public void setIntegrityMac(byte[] integrityMac) { this.integrityMac = integrityMac; }
}
