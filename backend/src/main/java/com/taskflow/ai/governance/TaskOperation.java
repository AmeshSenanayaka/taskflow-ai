package com.taskflow.ai.governance;

import com.taskflow.enums.TaskPriority;
import com.taskflow.enums.TaskStatus;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One task change the AI asked for, already parsed and validated (Phase 3.5). The AI tools either apply it at once
 * or, when the approval policy says so, store it in a pending action; on approval exactly this operation is applied,
 * without asking the model again.
 *
 * For an UPDATE a null field keeps the task's current value.
 *
 * @param label        the task's title, for messages and the approval card
 * @param clearDueDate UPDATE: remove the due date
 */
public record TaskOperation(Kind kind, UUID taskId, String label, String title, String description,
                            TaskPriority priority, TaskStatus status, LocalDate dueDate, boolean clearDueDate,
                            Integer estimatedMinutes) {

    public enum Kind { CREATE, UPDATE, STATUS, DELETE }

    public static TaskOperation create(String title, String description, TaskPriority priority, LocalDate dueDate,
                                       Integer estimatedMinutes) {
        return new TaskOperation(Kind.CREATE, null, title, title, description, priority, null, dueDate, false,
                estimatedMinutes);
    }

    public static TaskOperation status(UUID taskId, String label, TaskStatus status) {
        return new TaskOperation(Kind.STATUS, taskId, label, null, null, null, status, null, false, null);
    }

    public static TaskOperation delete(UUID taskId, String label) {
        return new TaskOperation(Kind.DELETE, taskId, label, null, null, null, null, null, false, null);
    }

    public TaskOperation withLabel(String newLabel) {
        return new TaskOperation(kind, taskId, newLabel, title, description, priority, status, dueDate, clearDueDate,
                estimatedMinutes);
    }

    /** A short sentence for the user, e.g. {@code Set "Renew passport" to HIGH priority}. */
    public String describe() {
        String task = "\"" + label + "\"";
        return switch (kind) {
            case CREATE -> "Create " + task + (priority == null ? "" : " (" + priority + ")")
                    + (dueDate == null ? "" : ", due " + dueDate);
            case STATUS -> "Mark " + task + " as " + status;
            case DELETE -> "Delete " + task;
            case UPDATE -> {
                List<String> parts = new ArrayList<>();
                if (title != null && !title.equals(label)) {
                    parts.add("rename to \"" + title + "\"");
                }
                if (priority != null) {
                    parts.add("priority " + priority);
                }
                if (status != null) {
                    parts.add("status " + status);
                }
                if (clearDueDate) {
                    parts.add("no due date");
                } else if (dueDate != null) {
                    parts.add("due " + dueDate);
                }
                if (estimatedMinutes != null) {
                    parts.add("estimate " + estimatedMinutes + " min");
                }
                if (description != null) {
                    parts.add("new description");
                }
                yield "Update " + task + (parts.isEmpty() ? "" : ": " + String.join(", ", parts));
            }
        };
    }
}
