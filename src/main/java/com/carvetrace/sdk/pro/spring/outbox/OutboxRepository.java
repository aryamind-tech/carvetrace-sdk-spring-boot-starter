/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxRepository extends JpaRepository<OutboxEntry, Long> {

    /** Find PENDING rows in insertion order, capped at {@code pageable.pageSize}. */
    @Query("SELECT e FROM OutboxEntry e WHERE e.status = :status ORDER BY e.createdAt ASC")
    List<OutboxEntry> findByStatus(@Param("status") OutboxEntry.Status status, Pageable pageable);

    /** v0.2.1 — total count of rows in a given status. Used by the
     *  carvetrace_outbox_pending_count gauge. */
    @Query("SELECT COUNT(e) FROM OutboxEntry e WHERE e.status = :status")
    long countByStatus(@Param("status") OutboxEntry.Status status);
}
