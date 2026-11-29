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
 * Task changes the AI prepared that wait for the user's approval (Phase 3.5). The payload holds the exact operations
 * to apply; approving applies them without asking the model again.
 */
@Entity
@Table(name = "ai_pending_actions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PendingAction {

    public static final String PENDING = "PENDING";
    public static final String EXECUTING = "EXECUTING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String EXPIRED = "EXPIRED";
    public static final String FAILED = "FAILED";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private UUID ownerId;

    @Column(name = "conversation_id", updatable = false)
    private UUID conversationId;

    /** DELETE_TASK or BULK_CHANGE. */
    @Column(name = "operation", nullable = false, updatable = false, length = 20)
    private String operation;

    @Column(name = "summary", nullable = false, updatable = false, length = 1000)
    private String summary;

    @Column(name = "payload", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(name = "status", nullable = false, length = 12)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "result", length = 1000)
    private String result;

    public PendingAction(UUID ownerId, UUID conversationId, String operation, String summary, String payload,
                         Instant now, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.ownerId = ownerId;
        this.conversationId = conversationId;
        this.operation = operation;
        this.summary = summary;
        this.payload = payload;
        this.status = PENDING;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public void finish(String newStatus, String newResult, Instant now) {
        this.status = newStatus;
        this.result = newResult == null || newResult.length() <= 1000 ? newResult : newResult.substring(0, 1000);
        if (this.decidedAt == null) {
            this.decidedAt = now;
        }
    }
}
