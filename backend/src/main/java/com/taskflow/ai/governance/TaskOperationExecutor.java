package com.taskflow.ai.governance;

import com.taskflow.dto.request.CreateTaskRequest;
import com.taskflow.dto.request.UpdateTaskRequest;
import com.taskflow.dto.response.TaskResponse;
import com.taskflow.service.TaskService;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Applies a {@link TaskOperation} through {@link TaskService}, so every change, immediate or approved, passes the
 * same task rules (Phase 3.2) for the same owner.
 */
@Component
public class TaskOperationExecutor {

    private final TaskService taskService;

    public TaskOperationExecutor(TaskService taskService) {
        this.taskService = taskService;
    }

    /** @return the task after the change, or null for a delete */
    public TaskResponse apply(UUID ownerId, TaskOperation operation) {
        return switch (operation.kind()) {
            case CREATE -> taskService.create(ownerId, new CreateTaskRequest(operation.title(),
                    operation.description(), operation.priority(), operation.dueDate(), operation.estimatedMinutes()));
            case STATUS -> taskService.updateStatus(ownerId, operation.taskId(), operation.status());
            case DELETE -> {
                taskService.delete(ownerId, operation.taskId());
                yield null;
            }
            // The merge with the current values runs inside TaskService.patch, in one transaction on a locked row,
            // so a concurrent edit of another field is not overwritten with a stale value.
            case UPDATE -> taskService.patch(ownerId, operation.taskId(), current -> new UpdateTaskRequest(
                    operation.title() == null ? current.title() : operation.title(),
                    operation.description() == null ? current.description() : operation.description(),
                    operation.priority() == null ? current.priority() : operation.priority(),
                    operation.status() == null ? current.status() : operation.status(),
                    operation.clearDueDate() ? null
                            : operation.dueDate() == null ? current.dueDate() : operation.dueDate(),
                    operation.estimatedMinutes() == null ? current.estimatedMinutes() : operation.estimatedMinutes()));
        };
    }
}
