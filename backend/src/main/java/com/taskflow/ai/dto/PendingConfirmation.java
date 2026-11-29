package com.taskflow.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

/**
 * Task changes the AI prepared that need the user's approval (Phase 3.5). Approve or reject with
 * {@code POST /api/ai/confirmations/{confirmationId}/approve|reject}.
 */
@Schema(description = "Changes that wait for the user's approval")
public record PendingConfirmation(
        String confirmationId,
        @Schema(allowableValues = {"DELETE_TASK", "BULK_CHANGE"}) String operation,
        @Schema(example = "4 task changes") String summary,
        @Schema(description = "One line per change, e.g. Set \"Renew passport\" to HIGH priority") List<String> changes,
        @Schema(description = "DELETE_TASK: the task to delete") String taskId,
        @Schema(description = "DELETE_TASK: its title") String taskTitle,
        Instant expiresAt
) {
}
