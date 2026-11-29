package com.taskflow.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** The outcome of approving or rejecting prepared changes; shaped like a chat reply for the assistant UI. */
@Schema(description = "The outcome of an approval decision")
public record ConfirmationResult(
        String conversationId,
        String message,
        boolean dataChanged,
        @Schema(allowableValues = {"APPROVED", "REJECTED", "FAILED"}) String status
) {
}
