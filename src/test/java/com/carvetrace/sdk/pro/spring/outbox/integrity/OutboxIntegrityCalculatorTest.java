/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OutboxIntegrityCalculatorTest {

    private static final byte[] SECRET = "test-secret-32-bytes-minimum-for-hmac".getBytes();

    private static OutboxEntry entry(long id, byte[] payload, String eventType) {
        OutboxEntry e = new OutboxEntry("payments", payload, eventType);
        e.setId(id);
        e.setCreatedAt(Instant.parse("2026-05-16T14:00:00Z"));
        return e;
    }

    @Test
    void stable_for_identical_input() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        OutboxEntry a = entry(1L, "x".getBytes(), "payment.completed");
        OutboxEntry b = entry(1L, "x".getBytes(), "payment.completed");
        assertThat(c.compute(a)).isEqualTo(c.compute(b));
    }

    @Test
    void changes_when_payload_changes() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        byte[] m1 = c.compute(entry(1L, "x".getBytes(), "t"));
        byte[] m2 = c.compute(entry(1L, "y".getBytes(), "t"));
        assertThat(m1).isNotEqualTo(m2);
    }

    @Test
    void changes_when_created_at_changes() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        OutboxEntry a = entry(1L, "x".getBytes(), "t");
        OutboxEntry b = entry(1L, "x".getBytes(), "t");
        b.setCreatedAt(Instant.parse("2026-05-16T14:00:01Z"));
        assertThat(c.compute(a)).isNotEqualTo(c.compute(b));
    }

    @Test
    void changes_when_id_changes() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        byte[] m1 = c.compute(entry(1L, "x".getBytes(), "t"));
        byte[] m2 = c.compute(entry(2L, "x".getBytes(), "t"));
        assertThat(m1).isNotEqualTo(m2);
    }

    @Test
    void verify_round_trip_passes() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        OutboxEntry e = entry(7L, "z".getBytes(), "t");
        e.setIntegrityMac(c.compute(e));
        assertThat(c.verify(e)).isTrue();
    }

    @Test
    void verify_fails_after_payload_mutation() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        OutboxEntry e = entry(7L, "z".getBytes(), "t");
        e.setIntegrityMac(c.compute(e));
        e.setPayload("tampered".getBytes());
        assertThat(c.verify(e)).isFalse();
    }

    @Test
    void verify_fails_on_null_or_short_mac() {
        OutboxIntegrityCalculator c = new OutboxIntegrityCalculator(SECRET);
        OutboxEntry e = entry(7L, "z".getBytes(), "t");
        assertThat(c.verify(e)).isFalse(); // null mac
        e.setIntegrityMac(new byte[16]);
        assertThat(c.verify(e)).isFalse(); // wrong length
    }

    @Test
    void all_zero_mac_is_legacy() {
        OutboxEntry e = entry(7L, "z".getBytes(), "t");
        e.setIntegrityMac(new byte[OutboxIntegrityCalculator.MAC_LENGTH]);
        assertThat(OutboxIntegrityCalculator.isLegacy(e)).isTrue();
    }

    @Test
    void different_secret_produces_different_mac() {
        OutboxIntegrityCalculator c1 = new OutboxIntegrityCalculator(SECRET);
        OutboxIntegrityCalculator c2 =
                new OutboxIntegrityCalculator("another-secret-32-bytes-required-yes".getBytes());
        OutboxEntry e = entry(1L, "x".getBytes(), "t");
        assertThat(c1.compute(e)).isNotEqualTo(c2.compute(e));
    }

    @Test
    void secret_too_short_rejected() {
        assertThatThrownBy(() -> new OutboxIntegrityCalculator(new byte[15]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 16 bytes");
    }
}
