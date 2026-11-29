package com.taskflow.ai.governance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taskflow.ai.conversation.ConversationRef;
import com.taskflow.ai.conversation.ConversationService;
import com.taskflow.ai.dto.ConfirmationResult;
import com.taskflow.ai.dto.PendingConfirmation;
import com.taskflow.entity.PendingAction;
import com.taskflow.exception.TaskNotFoundException;
import com.taskflow.repository.PendingActionRepository;
import com.taskflow.rules.RuleViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Human approval of sensitive AI actions (Phase 3.5). A turn that prepared changes ({@code AgentRunRecorder.deferred})
 * stores them here as one pending action; the user approves or rejects it in the UI.
 * <ul>
 *   <li>Approving applies exactly the stored operations, without asking the model again, in one transaction and
 *       through the task rules (3.2), which are checked again because the tasks may have changed meanwhile. If any
 *       operation is refused, nothing is changed.</li>
 *   <li>Only the owner can decide, only while the action is pending and not expired, and only once: the decision
 *       claims the action in a single conditional update, so a double click or a replayed request cannot apply it
 *       twice.</li>
 *   <li>Every decision and every applied change is written to the audit trail.</li>
 * </ul>
 */
@Slf4j
@Service
public class PendingActionService {

    public static final String DELETE_TASK = "DELETE_TASK";
    public static final String BULK_CHANGE = "BULK_CHANGE";
    private static final TypeReference<List<TaskOperation>> OPERATIONS = new TypeReference<>() {
    };

    private final PendingActionRepository repository;
    private final TaskOperationExecutor executor;
    private final ConversationService conversations;
    private final AuditService audit;
    private final GovernanceProperties properties;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public PendingActionService(PendingActionRepository repository, TaskOperationExecutor executor,
                                ConversationService conversations, AuditService audit,
                                GovernanceProperties properties, ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager, Clock clock) {
        this.repository = repository;
        this.executor = executor;
        this.conversations = conversations;
        this.audit = audit;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Stores the changes a turn prepared; null when there are none. */
    public PendingConfirmation create(ConversationRef conversation, List<TaskOperation> operations) {
        if (operations == null || operations.isEmpty()) {
            return null;
        }
        boolean singleDelete = operations.size() == 1 && operations.get(0).kind() == TaskOperation.Kind.DELETE;
        String operation = singleDelete ? DELETE_TASK : BULK_CHANGE;
        String summary = singleDelete ? operations.get(0).describe()
                : operations.size() + " task change" + (operations.size() == 1 ? "" : "s");
        Instant now = Instant.now(clock);
        PendingAction action = transactions.execute(status -> repository.save(new PendingAction(
                conversation.ownerId(), conversation.id(), operation, summary, write(operations), now,
                now.plus(properties.approvalTtl()))));
        audit.record(conversation.ownerId(), conversation.id(), AuditService.APPROVAL, operation, "PENDING",
                String.join("; ", operations.stream().map(TaskOperation::describe).toList()));
        log.info("approval.pending id={} operation={} changes={}", action.getId(), operation, operations.size());
        return confirmation(action, operations);
    }

    /** Applies the prepared changes, all or nothing. */
    public ConfirmationResult approve(UUID ownerId, String confirmationId) {
        PendingAction action = claim(ownerId, confirmationId, PendingAction.EXECUTING);
        List<TaskOperation> operations = read(action.getPayload());
        String status;
        String message;
        try {
            transactions.executeWithoutResult(tx -> operations.forEach(operation -> executor.apply(ownerId, operation)));
            status = PendingAction.APPROVED;
            message = "Done: " + String.join("; ", operations.stream().map(TaskOperation::describe).toList()) + ".";
            operations.forEach(operation -> audit.record(ownerId, action.getConversationId(), AuditService.CHANGE,
                    operation.kind().name(), "SUCCESS", operation.describe()));
        } catch (RuleViolationException | TaskNotFoundException ex) {
            status = PendingAction.FAILED;
            message = "Nothing was changed: " + ex.getMessage();
        } catch (RuntimeException ex) {
            log.error("approval.apply-failed id={} error={}", action.getId(), ex.toString(), ex);
            status = PendingAction.FAILED;
            message = "Nothing was changed: the changes could not be applied because of an internal problem.";
        }
        return finish(ownerId, action, status, message);
    }

    /** Discards the prepared changes. */
    public ConfirmationResult reject(UUID ownerId, String confirmationId) {
        PendingAction action = claim(ownerId, confirmationId, PendingAction.REJECTED);
        return finish(ownerId, action, PendingAction.REJECTED, "Rejected: nothing was changed.");
    }

    /** Retention: removes decided or expired actions older than the audit retention. */
    public int deleteExpired(Instant now) {
        Integer deleted = transactions.execute(status ->
                repository.deleteCreatedBefore(now.minus(properties.auditRetention())));
        return deleted == null ? 0 : deleted;
    }

    private PendingAction claim(UUID ownerId, String confirmationId, String to) {
        UUID id = parse(confirmationId);
        Instant now = Instant.now(clock);
        Integer claimed = transactions.execute(status -> repository.claim(id, ownerId, to, now));
        if (claimed != null && claimed == 1) {
            return repository.findByIdAndOwnerId(id, ownerId).orElseThrow(ConfirmationException::notFound);
        }
        PendingAction action = repository.findByIdAndOwnerId(id, ownerId).orElseThrow(ConfirmationException::notFound);
        if (PendingAction.PENDING.equals(action.getStatus()) || PendingAction.EXPIRED.equals(action.getStatus())) {
            if (PendingAction.PENDING.equals(action.getStatus())) {
                transactions.executeWithoutResult(tx -> repository.findById(id)
                        .ifPresent(expired -> expired.finish(PendingAction.EXPIRED, null, now)));
                audit.record(ownerId, action.getConversationId(), AuditService.APPROVAL, action.getOperation(),
                        PendingAction.EXPIRED, action.getSummary());
            }
            throw ConfirmationException.expired();
        }
        throw ConfirmationException.alreadyDecided();
    }

    private ConfirmationResult finish(UUID ownerId, PendingAction action, String status, String message) {
        Instant now = Instant.now(clock);
        transactions.executeWithoutResult(tx -> repository.findById(action.getId())
                .ifPresent(stored -> stored.finish(status, message, now)));
        audit.record(ownerId, action.getConversationId(), AuditService.APPROVAL, action.getOperation(), status, message);
        if (action.getConversationId() != null) {
            try {
                conversations.recordNote(ownerId, action.getConversationId(), message);
            } catch (RuntimeException ex) {
                log.warn("approval.transcript-failed error={}", ex.toString());
            }
        }
        log.info("approval.decided id={} status={}", action.getId(), status);
        return new ConfirmationResult(action.getConversationId() == null ? null : action.getConversationId().toString(),
                message, PendingAction.APPROVED.equals(status), status);
    }

    private PendingConfirmation confirmation(PendingAction action, List<TaskOperation> operations) {
        boolean delete = DELETE_TASK.equals(action.getOperation());
        TaskOperation first = operations.get(0);
        return new PendingConfirmation(action.getId().toString(), action.getOperation(), action.getSummary(),
                operations.stream().map(TaskOperation::describe).toList(),
                delete ? first.taskId().toString() : null, delete ? first.label() : null, action.getExpiresAt());
    }

    private String write(List<TaskOperation> operations) {
        try {
            return objectMapper.writeValueAsString(operations);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot store the prepared changes", ex);
        }
    }

    private List<TaskOperation> read(String payload) {
        try {
            return objectMapper.readValue(payload, OPERATIONS);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored changes cannot be read", ex);
        }
    }

    private static UUID parse(String id) {
        try {
            return UUID.fromString(String.valueOf(id).trim());
        } catch (IllegalArgumentException ex) {
            throw ConfirmationException.notFound();
        }
    }
}
