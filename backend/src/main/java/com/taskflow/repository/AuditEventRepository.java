package com.taskflow.repository;

import com.taskflow.entity.AuditEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    List<AuditEvent> findByOwnerIdOrderBySeqDesc(UUID ownerId, Pageable page);

    List<AuditEvent> findByOwnerIdAndConversationIdOrderBySeqAsc(UUID ownerId, UUID conversationId);

    @Modifying
    @Query(value = "DELETE FROM ai_audit_events WHERE created_at < :cutoff", nativeQuery = true)
    int deleteOlderThan(@Param("cutoff") Instant cutoff);
}
