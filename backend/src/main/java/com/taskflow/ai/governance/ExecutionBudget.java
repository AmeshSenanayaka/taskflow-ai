package com.taskflow.ai.governance;

import java.time.Duration;

/** What one user message may spend (Phase 3.5). Checked before every model call. */
public record ExecutionBudget(int maxLlmCalls, int maxTokens, Duration maxDuration) {

    /** @return why the next model call would exceed the budget, or null if it may run */
    public String exceededBy(int llmCalls, int tokens, Duration elapsed) {
        if (llmCalls >= maxLlmCalls) {
            return maxLlmCalls + " model calls";
        }
        if (tokens >= maxTokens) {
            return maxTokens + " tokens";
        }
        if (elapsed.compareTo(maxDuration) >= 0) {
            return maxDuration.toSeconds() + " seconds";
        }
        return null;
    }
}
