package com.taskflow.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * One entry of the append-only AI audit trail (Phase 3.5): an agent call, a tool call, a policy decision (guardrail,
 * budget, approval) or a whole request. Never updated; removed only by the retention job.
 */
@Entity
@Table(name = "ai_audit_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuditEvent {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Insertion order, assigned by the database (BIGSERIAL). */
    @Column(name = "seq", insertable = false, updatable = false)
    private Long seq;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private UUID ownerId;

    @Column(name = "conversation_id", updatable = false)
    private UUID conversationId;

    @Column(name = "request_id", updatable = false, length = 64)
    private String requestId;

    @Column(name = "type", nullable = false, updatable = false, length = 20)
    private String type;

    @Column(name = "name", nullable = false, updatable = false, length = 80)
    private String name;

    @Column(name = "outcome", nullable = false, updatable = false, length = 20)
    private String outcome;

    @Column(name = "detail", updatable = false, length = 1000)
    private String detail;

    @Column(name = "duration_ms", updatable = false)
    private Long durationMs;

    @Column(name = "tokens", updatable = false)
    private Integer tokens;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public AuditEvent(UUID ownerId, UUID conversationId, String requestId, String type, String name, String outcome,
                      String detail, Long durationMs, Integer tokens, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.ownerId = ownerId;
        this.conversationId = conversationId;
        this.requestId = requestId;
        this.type = type;
        this.name = name.length() <= 80 ? name : name.substring(0, 80);
        this.outcome = outcome;
        this.detail = detail == null || detail.length() <= 1000 ? detail : detail.substring(0, 1000);
        this.durationMs = durationMs;
        this.tokens = tokens;
        this.createdAt = createdAt;
    }
}
