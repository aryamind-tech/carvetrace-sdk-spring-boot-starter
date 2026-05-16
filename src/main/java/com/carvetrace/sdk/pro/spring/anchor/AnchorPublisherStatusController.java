/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.anchor;

import com.carvetrace.sdk.pro.anchor.publisher.CompositeAnchorPublisher;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * v0.2.10 — operator-facing REST endpoint reporting per-publisher health. Mirrors the v0.2.4
 * chain-integrity surface ; wired conditionally on Spring MVC.
 *
 * <p>{@code GET /api/v1/anchors/publisher-status} returns the list of configured publishers
 * with their cumulative success / failure / timeout totals and last-success / last-failure
 * wall-clock timestamps.
 */
@RestController
@RequestMapping("/api/v1/anchors")
public class AnchorPublisherStatusController {

    private final CompositeAnchorPublisher composite;

    public AnchorPublisherStatusController(CompositeAnchorPublisher composite) {
        this.composite = composite;
    }

    @GetMapping("/publisher-status")
    public List<CompositeAnchorPublisher.PublisherStatus> status() {
        return composite.statuses();
    }
}
