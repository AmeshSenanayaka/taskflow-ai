package com.taskflow.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "One entry of the AI audit trail (Phase 3.5)")
public record AuditEventResponse(
        Instant createdAt,
        @Schema(allowableValues = {"REQUEST", "AGENT", "TOOL", "GUARDRAIL", "BUDGET", "APPROVAL", "CHANGE"}) String type,
        @Schema(example = "updateTask") String name,
        @Schema(example = "SUCCESS") String outcome,
        @Schema(description = "Redacted, truncated details such as tool arguments") String detail,
        Long durationMs,
        Integer tokens,
        String conversationId,
        String requestId
) {
}
