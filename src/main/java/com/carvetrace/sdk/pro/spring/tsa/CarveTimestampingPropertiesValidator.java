/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.InitializingBean;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — startup-time validator for
 * {@link CarveTimestampingProperties}. Bad configs cause the application to refuse to start
 * instead of failing on the first scheduler tick (per operator-decision Q-precision §2 :
 * "ConfigValidator early-fail").
 *
 * <p>Spring instantiates this bean alongside the properties record ; its
 * {@link #afterPropertiesSet()} hook runs during context refresh, before any scheduler bean is
 * activated. Throwing {@link IllegalStateException} from there aborts startup with a clear
 * error message naming the offending config key + the rule it violated.
 *
 * <p>Rules enforced :
 * <ol>
 *   <li>{@code timeout} must be positive
 *   <li>{@code re-anchor-threshold} must be in [0.0, 1.0]
 *   <li>{@code custom-interval} requires {@code sub-hourly-override: true} when shorter than 1h
 *       (quota-burn guard — operators must explicitly accept the cost implication)
 *   <li>If {@link CarveTimestampingProperties.Cadence#ON_REPORT_ONLY} is set, {@code providers}
 *       may be empty (anchors come from the CLI flag) ; otherwise at least one provider is
 *       required
 *   <li>If {@code anchors-dir} is set AND cadence is not {@code ON_REPORT_ONLY}, the
 *       {@code org.rocksdb.RocksDB} class MUST be on the classpath. Otherwise the autoconfig
 *       silently falls back to {@link TsaAnchorStore#NO_OP}, which would discard PAID RFC 3161
 *       tokens — see pre-commit audit Q1 / TD-001 in {@code carvetrace/TECHNICAL_DEBT.md}.
 * </ol>
 */
public class CarveTimestampingPropertiesValidator implements InitializingBean {

    private final CarveTimestampingProperties props;

    public CarveTimestampingPropertiesValidator(CarveTimestampingProperties props) {
        this.props = props;
    }

    @Override
    public void afterPropertiesSet() {
        if (!props.enabled()) {
            // Scheduler subsystem off ; no further validation needed.
            return;
        }
        List<String> errors = new ArrayList<>();
        validate(props, errors);
        if (!errors.isEmpty()) {
            throw new IllegalStateException(
                    "Invalid carvetrace.timestamping.tsa configuration :\n  - "
                            + String.join("\n  - ", errors));
        }
    }

    /** Visible for tests so the validator can be called without a Spring context. */
    public static List<String> validate(CarveTimestampingProperties props) {
        List<String> errors = new ArrayList<>();
        validate(props, errors);
        return errors;
    }

    private static void validate(CarveTimestampingProperties props, List<String> errors) {
        // (1) timeout positive
        if (props.timeout() == null
                || props.timeout().isZero()
                || props.timeout().isNegative()) {
            errors.add(
                    "carvetrace.timestamping.tsa.timeout must be a positive Duration ; got "
                            + props.timeout());
        }
        // (2) re-anchor-threshold in [0, 1]
        if (props.reAnchorThreshold() < 0.0 || props.reAnchorThreshold() > 1.0) {
            errors.add(
                    "carvetrace.timestamping.tsa.re-anchor-threshold must be in [0.0, 1.0] ; got "
                            + props.reAnchorThreshold());
        }
        // (3) sub-hourly custom interval requires explicit override
        if (props.customInterval() != null) {
            if (props.customInterval().isZero() || props.customInterval().isNegative()) {
                errors.add(
                        "carvetrace.timestamping.tsa.custom-interval must be a positive Duration ; "
                                + "got "
                                + props.customInterval());
            } else if (props.customInterval().compareTo(Duration.ofHours(1)) < 0
                    && !props.subHourlyOverride()) {
                errors.add(
                        "carvetrace.timestamping.tsa.custom-interval is "
                                + props.customInterval()
                                + " (< 1h) which would burn QTSP quota rapidly. Set "
                                + "carvetrace.timestamping.tsa.sub-hourly-override: true to "
                                + "explicitly opt in.");
            }
        }
        // (4) providers required unless on_report_only (where the CLI flag can supply them)
        if (props.cadence() != CarveTimestampingProperties.Cadence.ON_REPORT_ONLY
                && (props.providers() == null || props.providers().isEmpty())) {
            errors.add(
                    "carvetrace.timestamping.tsa.providers must list at least one RFC 3161 endpoint "
                            + "when cadence is "
                            + props.cadence()
                            + ". Use cadence: on_report_only if you intend to supply providers "
                            + "via the CLI --tsa-provider-url flag only.");
        }
        // Per-provider sanity : name + url non-blank
        if (props.providers() != null) {
            for (int i = 0; i < props.providers().size(); i++) {
                var p = props.providers().get(i);
                if (p.name() == null || p.name().isBlank()) {
                    errors.add(
                            "carvetrace.timestamping.tsa.providers[" + i + "].name is blank");
                }
                if (p.url() == null || p.url().isBlank()) {
                    errors.add(
                            "carvetrace.timestamping.tsa.providers[" + i + "].url is blank");
                }
            }
        }
        // (5) Persistence prerequisite — pre-commit audit Q1.
        // When the scheduler is going to tick (cadence != ON_REPORT_ONLY) AND the operator has
        // declared an anchors-dir, the autoconfig only wires a real persistent store if
        // org.rocksdb.RocksDB is on the classpath. Detect the missing-jar case here and
        // fail-fast with an actionable message instead of letting Spring fall back to
        // TsaAnchorStore.NO_OP, which silently DROPS paid RFC 3161 tokens at every tick.
        if (props.cadence() != CarveTimestampingProperties.Cadence.ON_REPORT_ONLY
                && props.anchorsDir() != null) {
            try {
                Class.forName(
                        "org.rocksdb.RocksDB",
                        false,
                        CarveTimestampingPropertiesValidator.class.getClassLoader());
            } catch (ClassNotFoundException missing) {
                errors.add(
                        "carvetrace.timestamping.tsa.cadence is "
                                + props.cadence()
                                + " AND carvetrace.timestamping.tsa.anchors-dir is set ("
                                + props.anchorsDir()
                                + "), but org.rocksdb.RocksDB is NOT on the classpath."
                                + " Background ticks would silently DROP paid RFC 3161 tokens."
                                + " Add to your pom.xml :\n"
                                + "    <dependency>\n"
                                + "      <groupId>org.rocksdb</groupId>\n"
                                + "      <artifactId>rocksdbjni</artifactId>\n"
                                + "      <version>9.7.3</version>\n"
                                + "    </dependency>\n"
                                + "  or set carvetrace.timestamping.tsa.cadence: on_report_only"
                                + " if you intend to mint anchors only from the CLI without"
                                + " persistence. See TECHNICAL_DEBT.md TD-001 in the carvetrace"
                                + " repo for the rationale.");
            }
        }
    }
}
