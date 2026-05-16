/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Computes and verifies the HMAC-SHA256 over the canonical preimage of an {@link OutboxEntry}.
 *
 * <p>Canonical preimage layout :
 *
 * <pre>
 * "carvetrace_outbox_v1\n"
 * || u64_be(id)               (0 if not yet assigned)
 * || u64_be(createdAt_millis)
 * || u32_be(payload.length) || payload
 * || u32_be(eventType_utf8.length) || eventType_utf8
 * || u32_be(producerId_utf8.length) || producerId_utf8
 * </pre>
 *
 * <p>The status, retry_count, and published_at fields are intentionally NOT in the preimage : they
 * mutate during the row's lifetime (PENDING → PUBLISHING → PUBLISHED) and would invalidate the
 * MAC. The integrity check protects "what the producer intended to publish" — the payload, the
 * type, the producer identity, the row identity, and the creation time.
 *
 * <p>Constant-time comparison via {@link MessageDigest#isEqual(byte[], byte[])}.
 */
public final class OutboxIntegrityCalculator {

    static final byte[] PREFIX = "carvetrace_outbox_v1\n".getBytes(StandardCharsets.UTF_8);
    public static final int MAC_LENGTH = 32;
    private static final byte[] ZERO_MAC = new byte[MAC_LENGTH];

    private final byte[] secret;

    public OutboxIntegrityCalculator(byte[] secret) {
        if (secret == null || secret.length < 16) {
            throw new IllegalArgumentException(
                    "outbox HMAC secret must be at least 16 bytes (32+ recommended)");
        }
        this.secret = secret.clone();
    }

    /** Compute the canonical HMAC for {@code entry}. Does not mutate the entry. */
    public byte[] compute(OutboxEntry entry) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(canonicalPreimage(entry));
            return mac.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC computation failed: " + e.getMessage(), e);
        }
    }

    /** Verify the entry's stored MAC matches the recomputed canonical MAC. */
    public boolean verify(OutboxEntry entry) {
        byte[] stored = entry.getIntegrityMac();
        if (stored == null || stored.length != MAC_LENGTH) return false;
        return MessageDigest.isEqual(stored, compute(entry));
    }

    /** True if the row's MAC is the all-zero sentinel left by the v0.2.8 migration on legacy rows. */
    public static boolean isLegacy(OutboxEntry entry) {
        byte[] mac = entry.getIntegrityMac();
        return mac == null || mac.length != MAC_LENGTH || Arrays.equals(mac, ZERO_MAC);
    }

    static byte[] canonicalPreimage(OutboxEntry entry) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(PREFIX);
            long id = entry.getId() == null ? 0L : entry.getId();
            out.write(longBe(id));
            long createdMs =
                    entry.getCreatedAt() == null ? 0L : entry.getCreatedAt().toEpochMilli();
            out.write(longBe(createdMs));
            byte[] payload = entry.getPayload() == null ? new byte[0] : entry.getPayload();
            out.write(intBe(payload.length));
            out.write(payload);
            byte[] eventType =
                    entry.getEventType() == null
                            ? new byte[0]
                            : entry.getEventType().getBytes(StandardCharsets.UTF_8);
            out.write(intBe(eventType.length));
            out.write(eventType);
            byte[] producerId =
                    entry.getProducerId() == null
                            ? new byte[0]
                            : entry.getProducerId().getBytes(StandardCharsets.UTF_8);
            out.write(intBe(producerId.length));
            out.write(producerId);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("preimage build failed: " + e.getMessage(), e);
        }
    }

    private static byte[] longBe(long v) {
        return ByteBuffer.allocate(8).putLong(v).array();
    }

    private static byte[] intBe(int v) {
        return ByteBuffer.allocate(4).putInt(v).array();
    }
}
