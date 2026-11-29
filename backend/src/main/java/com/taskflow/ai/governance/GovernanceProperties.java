package com.taskflow.ai.governance;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Phase 3.5 runtime AI governance.
 *
 * @param enabled              budgets and approvals (the audit trail is always written)
 * @param maxLlmCalls          model calls one message may make (planner, agents, tool rounds, reprompts)
 * @param maxTokens            tokens one message may use (input + output, as reported by the provider)
 * @param maxDuration          wall-clock time one message may take before its next model call is refused
 * @param approvalThreshold    task changes one message may make without approval; further changes wait
 * @param approvalTtl          how long a prepared change can be approved
 * @param maxPendingChanges    changes one pending action may hold
 * @param auditRetention       audit events older than this are deleted by the retention job
 * @param auditDetailLength    longest detail (redacted tool arguments) kept per audit event
 */
@Validated
@ConfigurationProperties(prefix = "taskflow.ai.governance")
public record GovernanceProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("30") @Min(1) @Max(500) int maxLlmCalls,
        @DefaultValue("50000") @Min(100) int maxTokens,
        @DefaultValue("90s") Duration maxDuration,
        @DefaultValue("3") @Min(0) @Max(100) int approvalThreshold,
        @DefaultValue("5m") Duration approvalTtl,
        @DefaultValue("50") @Min(1) @Max(500) int maxPendingChanges,
        @DefaultValue("90d") Duration auditRetention,
        @DefaultValue("500") @Min(50) @Max(1000) int auditDetailLength
) {

    /** The defaults above, for tests. */
    public static GovernanceProperties defaults() {
        return new GovernanceProperties(true, 30, 50_000, Duration.ofSeconds(90), 3, Duration.ofMinutes(5), 50,
                Duration.ofDays(90), 500);
    }

    /** The per-message budget, or null when governance is disabled. */
    public ExecutionBudget budget() {
        return enabled ? new ExecutionBudget(maxLlmCalls, maxTokens, maxDuration) : null;
    }
}
