/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.Cadence;
import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.ProviderEndpoint;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR Phase 1 — config parsing + validation tests.
 *
 * <p>Two surfaces under test :
 *
 * <ol>
 *   <li>{@link CarveTimestampingProperties} canonical-form constructor : defaults,
 *       {@link #effectiveInterval()} per cadence, sub-hourly override path.
 *   <li>{@link CarveTimestampingPropertiesValidator} : every rule from §1.4 of the work order,
 *       plus the early-fail contract ({@code afterPropertiesSet} throws synchronously when
 *       enabled with bad config).
 * </ol>
 */
class CarveTimestampingPropertiesTest {

    // ----- Defaults + effectiveInterval -----

    @Test
    void defaults_resolve_when_record_built_with_nulls() {
        CarveTimestampingProperties p =
                new CarveTimestampingProperties(true, null, null, null, true, 0.5, false, null, null);
        assertThat(p.cadence()).isEqualTo(Cadence.DAILY);
        assertThat(p.providers()).isEmpty();
        assertThat(p.timeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void effectiveInterval_per_cadence() {
        assertThat(buildWith(Cadence.HOURLY).effectiveInterval())
                .isEqualTo(Duration.ofHours(1));
        assertThat(buildWith(Cadence.DAILY).effectiveInterval()).isEqualTo(Duration.ofDays(1));
        assertThat(buildWith(Cadence.WEEKLY).effectiveInterval()).isEqualTo(Duration.ofDays(7));
        assertThat(buildWith(Cadence.ON_REPORT_ONLY).effectiveInterval())
                .as("on_report_only -> scheduler disabled -> null interval")
                .isNull();
    }

    @Test
    void customInterval_only_used_when_sub_hourly_override_true() {
        Duration fiveMin = Duration.ofMinutes(5);
        CarveTimestampingProperties withOverride =
                new CarveTimestampingProperties(
                        true, Cadence.DAILY, oneProvider(), null, true, 0.5, true, fiveMin, null);
        assertThat(withOverride.effectiveInterval())
                .as("custom interval honoured when sub-hourly override on")
                .isEqualTo(fiveMin);

        CarveTimestampingProperties withoutOverride =
                new CarveTimestampingProperties(
                        true, Cadence.DAILY, oneProvider(), null, true, 0.5, false, fiveMin, null);
        assertThat(withoutOverride.effectiveInterval())
                .as("custom interval IGNORED when sub-hourly override off (cadence wins)")
                .isEqualTo(Duration.ofDays(1));
    }

    // ----- Validation rules -----

    @Test
    void validation_passes_for_well_formed_config() {
        CarveTimestampingProperties p =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        List.of(
                                new ProviderEndpoint("DigiCert", "http://timestamp.digicert.com"),
                                new ProviderEndpoint("Sectigo", "http://timestamp.sectigo.com")),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);
        assertThat(CarveTimestampingPropertiesValidator.validate(p)).isEmpty();
    }

    @Test
    void disabled_config_passes_validation_regardless() {
        // enabled=false short-circuits — operator can keep stale fields without breaking startup
        CarveTimestampingProperties p =
                new CarveTimestampingProperties(
                        false, Cadence.HOURLY, List.of(), Duration.ZERO, true, 99.0, false, null, null);
        // We invoke the validator the same way Spring would.
        new CarveTimestampingPropertiesValidator(p).afterPropertiesSet();
        // no exception
    }

    @Test
    void rejects_zero_or_negative_timeout() {
        var p = buildWithTimeout(Duration.ZERO);
        assertThat(CarveTimestampingPropertiesValidator.validate(p))
                .anyMatch(s -> s.contains("timeout must be a positive Duration"));

        var p2 = buildWithTimeout(Duration.ofSeconds(-1));
        assertThat(CarveTimestampingPropertiesValidator.validate(p2))
                .anyMatch(s -> s.contains("timeout must be a positive Duration"));
    }

    @Test
    void rejects_re_anchor_threshold_out_of_range() {
        var below = buildWithThreshold(-0.1);
        assertThat(CarveTimestampingPropertiesValidator.validate(below))
                .anyMatch(s -> s.contains("re-anchor-threshold must be in [0.0, 1.0]"));

        var above = buildWithThreshold(1.1);
        assertThat(CarveTimestampingPropertiesValidator.validate(above))
                .anyMatch(s -> s.contains("re-anchor-threshold must be in [0.0, 1.0]"));

        var zero = buildWithThreshold(0.0);
        assertThat(CarveTimestampingPropertiesValidator.validate(zero))
                .as("0.0 is in-range")
                .isEmpty();

        var one = buildWithThreshold(1.0);
        assertThat(CarveTimestampingPropertiesValidator.validate(one))
                .as("1.0 is in-range")
                .isEmpty();
    }

    @Test
    void sub_hourly_custom_interval_requires_explicit_override() {
        // 15 minutes without override -> rejected
        var noOverride =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        oneProvider(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        Duration.ofMinutes(15), null);
        assertThat(CarveTimestampingPropertiesValidator.validate(noOverride))
                .anyMatch(s -> s.contains("custom-interval is")
                        && s.contains("sub-hourly-override: true"));

        // 15 minutes WITH override -> accepted
        var withOverride =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        oneProvider(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        true,
                        Duration.ofMinutes(15), null);
        assertThat(CarveTimestampingPropertiesValidator.validate(withOverride)).isEmpty();
    }

    @Test
    void providers_required_unless_on_report_only() {
        var dailyNoProviders =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        List.of(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);
        assertThat(CarveTimestampingPropertiesValidator.validate(dailyNoProviders))
                .anyMatch(s -> s.contains("providers must list at least one"));

        var onReportOnlyNoProviders =
                new CarveTimestampingProperties(
                        true,
                        Cadence.ON_REPORT_ONLY,
                        List.of(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);
        assertThat(CarveTimestampingPropertiesValidator.validate(onReportOnlyNoProviders))
                .as("on_report_only accepts empty providers — CLI flag fills them")
                .isEmpty();
    }

    @Test
    void rejects_blank_provider_name_or_url() {
        var p =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        List.of(
                                new ProviderEndpoint("", "http://x.example"),
                                new ProviderEndpoint("Foo", "")),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);
        var errors = CarveTimestampingPropertiesValidator.validate(p);
        assertThat(errors).anyMatch(s -> s.contains("providers[0].name is blank"));
        assertThat(errors).anyMatch(s -> s.contains("providers[1].url is blank"));
    }

    @Test
    void anchors_dir_with_scheduled_cadence_passes_validation_when_rocksdb_on_classpath() {
        // Pre-commit audit Q1 — rule (5) positive path. With rocksdbjni on the test
        // classpath (always true in this module), a DAILY cadence with anchors-dir set must
        // produce ZERO rule-5 errors. The negative path (rocksdbjni absent) cannot be
        // exercised inline because removing org.rocksdb from the test classpath would
        // require a child ClassLoader exclusion — out of scope ; the rule-5 code path is
        // trivially verifiable by reading the validator source.
        java.nio.file.Path anchorsDir = java.nio.file.Path.of("/tmp/carvetrace-test-anchors");
        CarveTimestampingProperties p =
                new CarveTimestampingProperties(
                        true,
                        Cadence.DAILY,
                        oneProvider(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null,
                        anchorsDir);
        var errors = CarveTimestampingPropertiesValidator.validate(p);
        assertThat(errors)
                .as(
                        "rule (5) must not flag a missing rocksdbjni when the JNI class is"
                                + " actually on the classpath")
                .noneMatch(s -> s.contains("org.rocksdb.RocksDB is NOT on the classpath"));
    }

    @Test
    void on_report_only_cadence_skips_rule5_even_when_anchors_dir_set() {
        // ON_REPORT_ONLY mode means the scheduler does not tick ; an operator can leave a
        // stale anchors-dir set without triggering rule (5). Reproduces the "no-tick = no
        // persistence prerequisite" carve-out.
        java.nio.file.Path anchorsDir = java.nio.file.Path.of("/tmp/carvetrace-test-anchors");
        CarveTimestampingProperties p =
                new CarveTimestampingProperties(
                        true,
                        Cadence.ON_REPORT_ONLY,
                        List.of(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null,
                        anchorsDir);
        assertThat(CarveTimestampingPropertiesValidator.validate(p)).isEmpty();
    }

    @Test
    void early_fail_throws_synchronously_on_validator_afterPropertiesSet() {
        var bad = buildWithTimeout(Duration.ZERO); // enabled + bad timeout
        assertThatThrownBy(
                        () -> new CarveTimestampingPropertiesValidator(bad).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Invalid carvetrace.timestamping.tsa configuration")
                .hasMessageContaining("timeout must be a positive Duration");
    }

    // ----- builders -----

    private static List<ProviderEndpoint> oneProvider() {
        return List.of(new ProviderEndpoint("DigiCert", "http://timestamp.digicert.com"));
    }

    private static CarveTimestampingProperties buildWith(Cadence c) {
        return new CarveTimestampingProperties(
                true, c, oneProvider(), Duration.ofSeconds(10), true, 0.5, false, null, null);
    }

    private static CarveTimestampingProperties buildWithTimeout(Duration t) {
        return new CarveTimestampingProperties(
                true, Cadence.DAILY, oneProvider(), t, true, 0.5, false, null, null);
    }

    private static CarveTimestampingProperties buildWithThreshold(double thr) {
        return new CarveTimestampingProperties(
                true,
                Cadence.DAILY,
                oneProvider(),
                Duration.ofSeconds(10),
                true,
                thr,
                false,
                null, null);
    }
}
