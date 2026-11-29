package com.taskflow.ai.governance;

/**
 * Thrown before a model call that would exceed the message's {@link ExecutionBudget}. It ends the turn: the
 * application service turns it into a safe answer that says what was already done.
 */
public class ExecutionBudgetExceededException extends RuntimeException {

    private final String limit;

    public ExecutionBudgetExceededException(String limit) {
        super("Execution budget reached: " + limit);
        this.limit = limit;
    }

    /** e.g. "30 model calls" */
    public String limit() {
        return limit;
    }
}
