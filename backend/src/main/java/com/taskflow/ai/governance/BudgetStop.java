package com.taskflow.ai.governance;

import java.util.List;

/** The answer of a message that reached its execution budget (Phase 3.5): honest about what was and was not done. */
public final class BudgetStop {

    private BudgetStop() {
    }

    /**
     * @param limit    the limit that was reached, e.g. "30 model calls"
     * @param applied  descriptions of the changes made before stopping
     * @param waiting  changes prepared for approval before stopping
     */
    public static String message(String limit, List<String> applied, int waiting) {
        StringBuilder text = new StringBuilder("I stopped here because this message reached its execution budget (")
                .append(limit).append("), so I may not have finished everything you asked.");
        if (applied.isEmpty()) {
            text.append("\n\nNothing was changed before stopping.");
        } else {
            text.append("\n\nDone before stopping:");
            applied.forEach(change -> text.append("\n- ").append(change));
        }
        if (waiting > 0) {
            text.append("\n\n").append(waiting).append(waiting == 1 ? " change waits" : " changes wait")
                    .append(" for your approval.");
        }
        return text.append("\n\nPlease send what is left as a new message.").toString();
    }
}
