/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of CarveTrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.pro.spring;

import com.carvetrace.sdk.pro.runtime.CarveAnnotationRegistrar;
import com.carvetrace.sdk.pro.runtime.CarveMetrics;
import com.carvetrace.sdk.pro.runtime.CarveMetrics.ConsumerStats;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;

/**
 * Spring Boot Actuator endpoint exposing {@link CarveMetrics} snapshots (D47.4.1, prompt
 * 09.11.0a). Registered by {@link CarveAutoConfiguration} only when actuator types are on the
 * classpath.
 *
 * <p>HTTP exposure depends on the application's actuator config, e.g.:
 *
 * <pre>{@code
 * management:
 *   endpoints:
 *     web:
 *       exposure:
 *         include: carvetrace,health,info,prometheus
 * }</pre>
 *
 * <p>The endpoint returns a map keyed by registered consumer id with per-consumer
 * {@link ConsumerStats} (invocations + errors). Aggregate counts roll up the per-id snapshots.
 *
 * <p><b>Adapted from prompt template.</b> The prompt sketch assumed top-level accessors like
 * {@code CarveMetrics.eventsEmittedCount()} which do not exist on the v0.1.0 surface; the actual
 * {@code CarveMetrics} only exposes per-id snapshot accessors. The endpoint therefore aggregates
 * across the registrar's known consumer ids.
 */
@Endpoint(id = "carvetrace")
public class CarveMetricsActuatorEndpoint {

    private final CarveRuntime runtime;
    private final CarveAnnotationRegistrar registrar;

    public CarveMetricsActuatorEndpoint(CarveRuntime runtime, CarveAnnotationRegistrar registrar) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.registrar = Objects.requireNonNull(registrar, "registrar");
    }

    @ReadOperation
    public Map<String, Object> metrics() {
        CarveMetrics m = runtime.metrics();
        Set<String> consumerIds = registrar.registeredConsumerIds();

        long totalConsumerInvocations = 0L;
        long totalConsumerErrors = 0L;
        Map<String, Map<String, Long>> perConsumer = new HashMap<>();
        for (String id : consumerIds) {
            ConsumerStats s = m.snapshotConsumer(id);
            totalConsumerInvocations += s.invocations();
            totalConsumerErrors += s.errors();
            Map<String, Long> details = new HashMap<>();
            details.put("invocations", s.invocations());
            details.put("errors", s.errors());
            perConsumer.put(id, details);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("registered_consumers", consumerIds.size());
        result.put("consumer_invocations_total", totalConsumerInvocations);
        result.put("consumer_errors_total", totalConsumerErrors);
        result.put("per_consumer", perConsumer);
        return Map.copyOf(result);
    }
}
