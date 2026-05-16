/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * v0.2.x — operator-facing REST endpoint for the outbox-integrity surface. Wired by
 * {@link CarveOutboxIntegrityAutoConfiguration} only when Spring MVC is on the runtime classpath
 * ({@code @ConditionalOnClass(RestController.class)}).
 *
 * <p>The endpoint is read-only and does not perform any RBAC enforcement at this layer —
 * applications using Spring Security pair it with their own {@code @PreAuthorize} or filter rules.
 */
@RestController
@RequestMapping("/api/v1/outbox")
public class OutboxIntegrityController {

    private final OutboxIntegrityQueryService service;

    public OutboxIntegrityController(OutboxIntegrityQueryService service) {
        this.service = service;
    }

    @GetMapping("/integrity")
    public OutboxIntegrityStats integrity() {
        return service.snapshot();
    }
}
