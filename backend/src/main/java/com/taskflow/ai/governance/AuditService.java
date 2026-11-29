package com.taskflow.ai.governance;

import com.taskflow.ai.dto.AgentCallInfo;
import com.taskflow.ai.dto.AuditEventResponse;
import com.taskflow.ai.guardrail.GuardrailCodes;
import com.taskflow.ai.orchestration.AgentRunRecorder;
import com.taskflow.entity.AuditEvent;
import com.taskflow.repository.AuditEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The append-only AI audit trail (Phase 3.5). Every assistant turn writes one REQUEST event plus an event per agent
 * call, tool call and policy decision; approvals write APPROVAL and CHANGE events. Writing is best effort: a failure
 * is logged and never changes the answer the user gets.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class AuditService {

    public static final String REQUEST = "REQUEST";
    public static final String AGENT = "AGENT";
    public static final String TOOL = "TOOL";
    public static final String GUARDRAIL = "GUARDRAIL";
    public static final String BUDGET = "BUDGET";
    public static final String APPROVAL = "APPROVAL";
    public static final String CHANGE = "CHANGE";

    /** Most events returned by {@link #list}. */
    static final int LIST_LIMIT = 200;

    private final AuditEventRepository repository;
    private final GovernanceProperties properties;
    private final Clock clock;

    public AuditService(AuditEventRepository repository, GovernanceProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Records one assistant turn from what {@link AgentRunRecorder} saw.
     *
     * @param channel "supervisor" or "agent"
     * @param outcome SUCCESS, REFUSED (input guardrail), FALLBACK, STOPPED (budget) or FAILED (model error)
     */
    @Transactional
    public void recordTurn(UUID ownerId, UUID conversationId, String requestId, String channel, String outcome,
                           AgentRunRecorder.Run run, long durationMs) {
        try {
            Instant now = Instant.now(clock);
            List<AuditEvent> events = new ArrayList<>();
            Integer tokens = run.tokenUsage() == null ? null : run.tokenUsage().totalTokenCount();
            events.add(event(ownerId, conversationId, requestId, REQUEST, channel, outcome,
                    "llmCalls=" + run.llmCalls() + ", writes=" + Math.max(0, run.writes()), durationMs, tokens, now));
            for (AgentCallInfo agent : run.agents()) {
                events.add(event(ownerId, conversationId, requestId, AGENT, agent.name(),
                        agent.success() ? "SUCCESS" : "FAILED", null, agent.durationMs(), null, now));
            }
            for (AgentRunRecorder.ToolAudit tool : run.toolAudits()) {
                events.add(event(ownerId, conversationId, requestId, TOOL, tool.name(),
                        tool.success() ? "SUCCESS" : "FAILED",
                        tool.agent() + " " + AuditRedactor.redact(tool.arguments()
                                + (tool.error() == null ? "" : " -> " + tool.error()), properties.auditDetailLength()),
                        tool.durationMs(), null, now));
            }
            for (String code : run.guardrails()) {
                String type = GuardrailCodes.BUDGET_EXCEEDED.equals(code) ? BUDGET : GUARDRAIL;
                events.add(event(ownerId, conversationId, requestId, type, code, "ACTED", null, null, null, now));
            }
            repository.saveAll(events);
        } catch (RuntimeException ex) {
            log.error("audit.write-failed error={}", ex.toString(), ex);
        }
    }

    /** Records one event outside a turn (approvals, approved changes). */
    @Transactional
    public void record(UUID ownerId, UUID conversationId, String type, String name, String outcome, String detail) {
        try {
            repository.save(event(ownerId, conversationId, null, type, name, outcome,
                    AuditRedactor.redact(detail, properties.auditDetailLength()), null, null, Instant.now(clock)));
        } catch (RuntimeException ex) {
            log.error("audit.write-failed error={}", ex.toString(), ex);
        }
    }

    /** The caller's most recent audit events, newest first. */
    public List<AuditEventResponse> list(UUID ownerId, int limit) {
        int size = Math.clamp(limit, 1, LIST_LIMIT);
        return repository.findByOwnerIdOrderBySeqDesc(ownerId, PageRequest.of(0, size)).stream()
                .map(AuditService::response)
                .toList();
    }

    /** The caller's audit events of one conversation, in order (evaluations and tests). */
    public List<AuditEventResponse> forConversation(UUID ownerId, UUID conversationId) {
        return repository.findByOwnerIdAndConversationIdOrderBySeqAsc(ownerId, conversationId).stream()
                .map(AuditService::response)
                .toList();
    }

    /** Retention: deletes audit events older than {@code taskflow.ai.governance.audit-retention}. */
    @Transactional
    public int deleteExpired(Instant now) {
        int deleted = repository.deleteOlderThan(now.minus(properties.auditRetention()));
        if (deleted > 0) {
            log.info("audit.retention deleted={} retention={}", deleted, properties.auditRetention());
        }
        return deleted;
    }

    private static AuditEvent event(UUID ownerId, UUID conversationId, String requestId, String type, String name,
                                    String outcome, String detail, Long durationMs, Integer tokens, Instant now) {
        return new AuditEvent(ownerId, conversationId, requestId, type, name, outcome, detail, durationMs, tokens, now);
    }

    private static AuditEventResponse response(AuditEvent event) {
        return new AuditEventResponse(event.getCreatedAt(), event.getType(), event.getName(), event.getOutcome(),
                event.getDetail(), event.getDurationMs(), event.getTokens(),
                event.getConversationId() == null ? null : event.getConversationId().toString(), event.getRequestId());
    }
}
