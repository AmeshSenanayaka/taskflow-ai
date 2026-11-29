package com.taskflow.ai.memory;

import com.taskflow.ai.conversation.ConversationService;
import com.taskflow.ai.governance.AuditService;
import com.taskflow.ai.governance.PendingActionService;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Instant;

/** Applies {@code taskflow.ai.memory.retention} on a schedule (Phase 3.4). */
public class ConversationRetentionJob {

    private final ConversationService conversations;
    private final AuditService audit;
    private final PendingActionService pendingActions;
    private final Clock clock;

    public ConversationRetentionJob(ConversationService conversations, AuditService audit,
                                    PendingActionService pendingActions, Clock clock) {
        this.conversations = conversations;
        this.audit = audit;
        this.pendingActions = pendingActions;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "${taskflow.ai.memory.cleanup-interval:PT1H}")
    public void deleteInactiveConversations() {
        Instant now = Instant.now(clock);
        conversations.deleteInactive(now);
        // Phase 3.5: the audit trail and decided approvals have their own retention.
        audit.deleteExpired(now);
        pendingActions.deleteExpired(now);
    }
}
