package com.taskflow.ai.tool;

import com.taskflow.ai.exception.ToolExecutionException;
import com.taskflow.ai.guardrail.GuardrailCodes;
import com.taskflow.ai.guardrail.GuardrailProperties;
import com.taskflow.ai.guardrail.UntrustedTaskData;
import com.taskflow.ai.governance.GovernanceProperties;
import com.taskflow.ai.governance.TaskOperation;
import com.taskflow.ai.governance.TaskOperationExecutor;
import com.taskflow.ai.orchestration.AgentRunRecorder;
import com.taskflow.dto.response.PageResponse;
import com.taskflow.dto.response.TaskResponse;
import com.taskflow.enums.TaskPriority;
import com.taskflow.enums.TaskStatus;
import com.taskflow.exception.TaskNotFoundException;
import com.taskflow.rules.RuleViolationException;
import com.taskflow.security.CurrentUserProvider;
import com.taskflow.service.PreferencesService;
import com.taskflow.service.TaskService;
import com.taskflow.specification.TaskFilter;
import com.taskflow.specification.TaskSort;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Read/write tools of the {@code TaskAgent}.
 * <p>
 * Phase 3.0 (trusted identity): no tool takes a user id. The model supplies task ids and field values only;
 * the owner is always the authenticated caller, read from {@link CurrentUserProvider}. A task id that belongs
 * to another user is reported as "not found", exactly like an id that does not exist.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskTools {

    private final TaskService taskService;
    private final PreferencesService preferencesService;
    private final CurrentUserProvider currentUser;
    private final GuardrailProperties guardrails;
    private final GovernanceProperties governance;
    private final TaskOperationExecutor executor;

    @Tool("""
        Get today's date in the user's configured timezone, as YYYY-MM-DD, together with that timezone.
        Call this before resolving relative words such as today, tomorrow, next Monday or this week
        into absolute dates. Never guess the current date.
        """)
    public TodayResponse getToday() {
        return guarded("getToday", () -> {
            UUID userId = currentUser.userId();
            return new TodayResponse(
                    preferencesService.today(userId).toString(),
                    preferencesService.getZoneId(userId).getId());
        });
    }

    /** Tool result for {@link #getToday()}. */
    public record TodayResponse(String today, String timezone) {
    }

    @MutatesTasks
    @Tool("Create a new task with a title, description, priority, due date and an optional estimate in minutes")
    public WriteResult createTask(
            @P("Task title") String title,
            @P(value = "Task description", required = false) String description,
            @P(value = "Priority: LOW, MEDIUM or HIGH (defaults to MEDIUM)", required = false) String priority,
            @P(value = "Due date in YYYY-MM-DD format, or null", required = false) String dueDate,
            @P(value = "Estimated minutes of work, 1-1440, or null if unknown", required = false) Integer estimatedMinutes
    ) {
        return guarded("createTask", () -> {
            if (title == null || title.isBlank()) {
                throw new ToolExecutionException("A task title is required. Ask the user what the task is called.");
            }
            return gate(TaskOperation.create(title.trim(), description,
                    parseEnum(TaskPriority.class, priority, TaskPriority.MEDIUM), parseDate(dueDate),
                    checkEstimate(estimatedMinutes)), false);
        });
    }

    @Tool("Get a task by its unique ID")
    public TaskLookup getTaskById(
            @P("Unique task ID") UUID taskId
    ) {
        return guarded("getTaskById", () -> {
            if (taskId == null) {
                throw new ToolExecutionException("A task id is required. Use listTasks to find the task first.");
            }
            TaskResponse task = taskService.getById(currentUser.userId(), taskId);
            return new TaskLookup(task, UntrustedTaskData.notice(task));
        });
    }

    /** Tool result for {@link #getTaskById}; {@code notice} is set when the task's text looks like instructions. */
    public record TaskLookup(TaskResponse task, String notice) {
    }

    /** Tool result for {@link #listTasks}; {@code notice} is set when task text in the page looks like instructions. */
    public record TaskList(List<TaskResponse> tasks, int page, int totalPages, long totalElements, boolean last,
                           String notice) {
    }

    @MutatesTasks
    @Tool("""
        Update an existing task. Only the fields you pass are changed; every other field keeps its current value.
        Use getTaskById or listTasks first to obtain the task id. Pass an empty string for dueDate to clear it.
        """)
    public WriteResult updateTask(
            @P("Unique task ID") UUID taskId,
            @P(value = "New title, or null to keep the current one", required = false) String title,
            @P(value = "New description, or null to keep the current one", required = false) String description,
            @P(value = "New priority: LOW, MEDIUM or HIGH, or null to keep the current one", required = false) String priority,
            @P(value = "New status: TODO, IN_PROGRESS or COMPLETED, or null to keep the current one", required = false) String status,
            @P(value = "New due date in YYYY-MM-DD format, null to keep the current one, or an empty string to clear it",
                    required = false) String dueDate,
            @P(value = "New estimate in minutes (1-1440), or null to keep the current one", required = false)
            Integer estimatedMinutes
    ) {
        return guarded("updateTask", () -> {
            if (taskId == null) {
                throw new ToolExecutionException("A task id is required. Use listTasks to find the task first.");
            }
            // Every argument is validated before anything is written: a value the tool cannot apply must be
            // reported to the model, never replaced by the current value and answered with "success".
            if (title != null && title.isBlank()) {
                throw new ToolExecutionException("The new title cannot be blank. Pass null to keep the current title.");
            }
            TaskPriority newPriority = parseOptionalEnum(TaskPriority.class, priority, "priority", "LOW, MEDIUM or HIGH");
            TaskStatus newStatus = parseOptionalEnum(TaskStatus.class, status, "status", "TODO, IN_PROGRESS or COMPLETED");
            boolean clearDueDate = dueDate != null && dueDate.isBlank();
            LocalDate newDueDate = clearDueDate ? null : parseDate(dueDate);
            Integer newEstimate = checkEstimate(estimatedMinutes);
            return gate(new TaskOperation(TaskOperation.Kind.UPDATE, taskId, labelOf(taskId),
                    title == null ? null : title.trim(), description, newPriority, newStatus, newDueDate, clearDueDate,
                    newEstimate), false);
        });
    }

    @MutatesTasks
    @Tool("Change only the status of a task: TODO, IN_PROGRESS or COMPLETED. Marking COMPLETED records the completion time.")
    public WriteResult updateTaskStatus(
            @P("Unique task ID") UUID taskId,
            @P("New status: TODO, IN_PROGRESS or COMPLETED") String status
    ) {
        return guarded("updateTaskStatus", () -> {
            if (taskId == null) {
                throw new ToolExecutionException("A task id is required. Use listTasks to find the task first.");
            }
            TaskStatus newStatus = parseEnum(TaskStatus.class, status, null);
            if (newStatus == null) {
                throw new ToolExecutionException("Invalid status '" + status + "'. Use TODO, IN_PROGRESS or COMPLETED.");
            }
            return gate(TaskOperation.status(taskId, labelOf(taskId), newStatus), false);
        });
    }

    @MutatesTasks
    @Tool("""
        Delete a task permanently. Deleting always waits for the user's approval: the tool returns
        AWAITING_APPROVAL and nothing is deleted until the user approves.
        """)
    public WriteResult deleteTask(@P("Unique task ID (a UUID from listTasks or getTaskById, never a title)") UUID taskId) {
        return guarded("deleteTask", () -> {
            if (taskId == null) {
                throw new ToolExecutionException("A task id is required. Use listTasks to find the task first.");
            }
            return gate(TaskOperation.delete(taskId, labelOf(taskId)), false);
        });
    }

    @MutatesTasks
    @Tool("""
        Change several tasks in one call: each change has taskId and any of priority (LOW, MEDIUM, HIGH),
        status (TODO, IN_PROGRESS, COMPLETED) and dueDate (YYYY-MM-DD, empty to clear). Use this instead of calling
        updateTask repeatedly whenever one request changes more than one task. When more changes are requested than
        one message may make without approval, all of them wait for the user's approval (AWAITING_APPROVAL).
        """)
    public BulkWriteResult updateTasks(@P("The changes, one entry per task") List<TaskUpdate> changes) {
        return guarded("updateTasks", () -> {
            if (changes == null || changes.isEmpty()) {
                throw new ToolExecutionException("No changes given. Pass one entry per task to change.");
            }
            List<TaskOperation> operations = changes.stream().map(this::toOperation).toList();
            // A bulk request above the threshold is approved as a whole, not applied partly.
            boolean approveAll = governance.enabled() && operations.size() > governance.approvalThreshold();
            // Each change is reported on its own: a change refused by a rule must not hide the ones already made
            // (and must not be reported as "nothing was changed" when earlier changes of the bulk were saved).
            List<WriteResult> results = operations.stream().map(operation -> attempt(operation, approveAll)).toList();
            return new BulkWriteResult(results, bulkMessage(results));
        });
    }

    /** One change of a bulk: its result, or FAILED with the reason the model would have received. */
    private WriteResult attempt(TaskOperation operation, boolean approveAll) {
        try {
            return guarded("updateTasks", () -> gate(operation, approveAll));
        } catch (ToolExecutionException ex) {
            return WriteResult.failed(operation.describe(), ex.getMessage());
        }
    }

    private static String bulkMessage(List<WriteResult> results) {
        long done = results.stream().filter(result -> WriteResult.DONE.equals(result.status())).count();
        long waiting = results.stream().filter(result -> WriteResult.AWAITING_APPROVAL.equals(result.status())).count();
        long failed = results.stream().filter(result -> WriteResult.FAILED.equals(result.status())).count();
        if (waiting == 0 && failed == 0) {
            return "All changes were made.";
        }
        List<String> parts = new java.util.ArrayList<>();
        parts.add(done + " of " + results.size() + " changes were made");
        if (waiting > 0) {
            parts.add(waiting + " wait for the user's approval (do not retry them; tell the user to approve them)");
        }
        if (failed > 0) {
            parts.add(failed + " failed and changed nothing (see each result's message)");
        }
        return String.join("; ", parts) + ". Tell the user exactly which changes were made and which were not.";
    }

    /**
     * One entry of {@link #updateTasks}: the task id, and priority (LOW, MEDIUM, HIGH), status (TODO, IN_PROGRESS,
     * COMPLETED) and/or dueDate (YYYY-MM-DD). Null fields keep the current value; an empty dueDate clears it.
     */
    public record TaskUpdate(String taskId, String priority, String status, String dueDate) {
    }

    /**
     * Result of a write tool. {@code DONE}: the change was made ({@code task} is the result, null for a delete).
     * {@code AWAITING_APPROVAL}: nothing was changed yet; the user approves or rejects it in the UI.
     */
    public record WriteResult(String status, TaskResponse task, String message) {
        public static final String DONE = "DONE";
        public static final String AWAITING_APPROVAL = "AWAITING_APPROVAL";
        /** Only in a bulk result: this change was refused and changed nothing; the others are reported separately. */
        public static final String FAILED = "FAILED";

        static WriteResult done(TaskResponse task, String description) {
            return new WriteResult(DONE, task, description);
        }

        static WriteResult awaitingApproval(String description) {
            return new WriteResult(AWAITING_APPROVAL, null, "Not done yet: \"" + description.replace("\"", "'")
                    + "\" waits for the user's approval. The user sees an Approve button. Do not retry this change; "
                    + "tell the user what will change and that they need to approve it. Never say it was done.");
        }

        static WriteResult failed(String description, String reason) {
            return new WriteResult(FAILED, null, "Not done: \"" + description.replace("\"", "'") + "\". " + reason);
        }

        static WriteResult alreadyAwaitingApproval(String description) {
            return new WriteResult(AWAITING_APPROVAL, null, "Already prepared: \"" + description.replace("\"", "'")
                    + "\" is already waiting for the user's approval and was not added again. Do not call this tool "
                    + "again for it; tell the user to approve it with the Approve button.");
        }
    }

    public record BulkWriteResult(List<WriteResult> results, String message) {
    }

    /**
     * Phase 3.5 approval policy, then the Phase 3.3 write limit, then the change itself through the same executor an
     * approval uses. A change waits for approval when it is a delete, when this message already made
     * {@code approval-threshold} changes, or when an earlier change of this message already waits (so changes are
     * applied in the order asked).
     */
    private WriteResult gate(TaskOperation operation, boolean forceApproval) {
        if (AgentRunRecorder.isDeferred(operation)) {
            // Asked again in the same message: it already waits once; the approval must list it once.
            return WriteResult.alreadyAwaitingApproval(operation.describe());
        }
        if (forceApproval || requiresApproval(operation)) {
            if (AgentRunRecorder.deferredCount() >= governance.maxPendingChanges()) {
                throw new ToolExecutionException("Too many changes for one message: at most "
                        + governance.maxPendingChanges() + " can wait for approval. Nothing more was prepared.");
            }
            if (!AgentRunRecorder.defer(operation)) {
                throw new ToolExecutionException("This change needs the user's approval, which cannot be asked for "
                        + "here. Nothing was changed.");
            }
            AgentRunRecorder.recordGuardrail(GuardrailCodes.APPROVAL_REQUIRED);
            return WriteResult.awaitingApproval(operation.describe());
        }
        checkWriteLimit();
        TaskResponse task = executor.apply(currentUser.userId(), operation);
        String description = operation.kind() == TaskOperation.Kind.CREATE || task == null
                ? operation.describe() : operation.withLabel(task.title()).describe();
        AgentRunRecorder.recordWrite(description);
        return WriteResult.done(task, description);
    }

    private boolean requiresApproval(TaskOperation operation) {
        if (!governance.enabled()) {
            return false;
        }
        if (operation.kind() == TaskOperation.Kind.DELETE || AgentRunRecorder.deferredCount() > 0) {
            return true;
        }
        int writes = AgentRunRecorder.writesSoFar();
        return writes >= 0 && writes >= governance.approvalThreshold();
    }

    private TaskOperation toOperation(TaskUpdate change) {
        if (change == null || change.taskId() == null || change.taskId().isBlank()) {
            throw new ToolExecutionException("Every change needs a taskId. Use listTasks to find the tasks first.");
        }
        UUID taskId;
        try {
            taskId = UUID.fromString(change.taskId().trim());
        } catch (IllegalArgumentException ex) {
            throw new ToolExecutionException("'" + change.taskId() + "' is not a task id. Use listTasks to find it.");
        }
        TaskPriority newPriority = parseOptionalEnum(TaskPriority.class, change.priority(), "priority", "LOW, MEDIUM or HIGH");
        TaskStatus newStatus = parseOptionalEnum(TaskStatus.class, change.status(), "status", "TODO, IN_PROGRESS or COMPLETED");
        boolean clearDueDate = change.dueDate() != null && change.dueDate().isBlank();
        LocalDate newDueDate = clearDueDate ? null : parseDate(change.dueDate());
        if (newPriority == null && newStatus == null && newDueDate == null && !clearDueDate) {
            throw new ToolExecutionException("The change for task " + taskId + " changes nothing. "
                    + "Give a priority, status or dueDate.");
        }
        return new TaskOperation(TaskOperation.Kind.UPDATE, taskId, labelOf(taskId), null, null,
                newPriority, newStatus, newDueDate, clearDueDate, null);
    }

    /** The task's title; also checks the task exists and is the caller's (not found otherwise). */
    private String labelOf(UUID taskId) {
        return taskService.getById(currentUser.userId(), taskId).title();
    }


    @Tool("""
        Search and list tasks using filters, sorting, and pagination.
        Use this tool to find tasks by status, priority,
        due date, date range, or keyword.
        Use ISO dates (YYYY-MM-DD).
        Page numbering starts at 0.
        """)
    public TaskList listTasks(
            @P("Task statuses, e.g. TODO, IN_PROGRESS, COMPLETED. Null for all statuses")
            List<TaskStatus> statuses,

            @P(value = "Task priority: LOW, MEDIUM or HIGH. Null for all priorities", required = false)
            TaskPriority priority,

            @P("Exact due date in YYYY-MM-DD format, or null")
            String dueDate,

            @P("Due date range start in YYYY-MM-DD format, or null")
            String dueDateFrom,

            @P("Due date range end in YYYY-MM-DD format, or null")
            String dueDateTo,

            @P("Search keyword, or null")
            String search,

            @P(value = "Sort field: DUE_DATE, PRIORITY, CREATED_AT or UPDATED_AT (default CREATED_AT)", required = false)
            String sortBy,

            @P(value = "Sort direction: ASC or DESC (default DESC)", required = false)
            String direction,

            @P("Page number, starting from 0")
            int page,

            @P("Page size, maximum 50")
            int size
    ) {
        return guarded("listTasks", () -> {
            TaskFilter filter = new TaskFilter(
                    statuses,
                    priority,
                    parseDate(dueDate),
                    parseDate(dueDateFrom),
                    parseDate(dueDateTo),
                    search
            );
            TaskSort sort = createTaskSort(sortBy, direction);
            PageResponse<TaskResponse> result = taskService.list(
                    currentUser.userId(),
                    filter,
                    sort,
                    Math.max(0, page),
                    Math.clamp(size, 1, 50)
            );
            return new TaskList(result.content(), result.page(), result.totalPages(), result.totalElements(),
                    result.last(), UntrustedTaskData.notice(result.content()));
        });
    }

    /**
     * Phase 3.3 write guardrail: one assistant message may change at most {@code maxWritesPerRequest} tasks, so a
     * confused or manipulated agent cannot bulk-edit everything. Checked before writing; only writes that succeeded
     * count ({@link AgentRunRecorder#recordWrite()}), so writes rejected by a rule do not use up the limit.
     */
    private void checkWriteLimit() {
        int writes = AgentRunRecorder.writesSoFar();
        if (writes >= 0 && writes >= guardrails.maxWritesPerRequest()) {
            AgentRunRecorder.recordGuardrail(GuardrailCodes.TOOL_WRITE_LIMIT);
            throw new ToolExecutionException("Limit reached: this message already changed "
                    + guardrails.maxWritesPerRequest() + " tasks, the most one message may change. Nothing more was "
                    + "changed. Tell the user which changes were made and ask them to send the remaining ones in a "
                    + "new message.");
        }
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw new ToolExecutionException("Invalid date '" + value + "'. Dates must be absolute and in yyyy-MM-dd "
                    + "format; call getToday and resolve words like 'tomorrow' against that date first.");
        }
    }

    /**
     * Runs a tool and converts every failure into a message the model can act on.
     * <p>
     * LangChain4j returns the exception message to the model as the tool result, so expected problems (unknown task,
     * bad date, validation) are phrased as instructions, while anything unexpected is logged with the stack trace and
     * replaced by a generic message so no SQL, hostnames or internal details reach the model or the user.
     */
    private <T> T guarded(String toolName, Supplier<T> action) {
        try {
            return action.get();
        } catch (ToolExecutionException ex) {
            log.info("Tool {} rejected the request: {}", toolName, ex.getMessage());
            throw ex;
        } catch (TaskNotFoundException ex) {
            log.info("Tool {}: {}", toolName, ex.getMessage());
            throw new ToolExecutionException(ex.getMessage() + ". Use listTasks to find the correct task id.", ex);
        } catch (ConstraintViolationException ex) {
            String problems = ex.getConstraintViolations().stream()
                    .map(ConstraintViolation::getMessage)
                    .sorted()
                    .collect(Collectors.joining("; "));
            log.info("Tool {} failed validation: {}", toolName, problems);
            throw new ToolExecutionException("Validation failed: " + problems + ". Fix the arguments and try again.", ex);
        } catch (RuleViolationException ex) {
            // A business rule (Phase 3.2) refused the change: tell the model exactly why, so it can explain or adjust.
            log.info("Tool {} refused by rules: {}", toolName, ex.getMessage());
            AgentRunRecorder.recordRefusal(ex.getMessage());
            throw new ToolExecutionException("Not allowed: " + ex.getMessage() + " Nothing was changed.", ex);
        } catch (AuthenticationException ex) {
            // Fail closed: without a caller there is no owner to scope the data to, so nothing is read or written.
            log.error("Tool {} ran without an authenticated user", toolName, ex);
            throw new ToolExecutionException("This request has no signed-in user, so no task data can be accessed. "
                    + "Tell the user to sign in again.", ex);
        } catch (IllegalArgumentException ex) {
            log.info("Tool {} received a bad argument: {}", toolName, ex.getMessage());
            throw new ToolExecutionException("Invalid argument: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            log.error("Tool {} failed unexpectedly", toolName, ex);
            throw new ToolExecutionException("The " + toolName + " tool failed because of an internal problem. "
                    + "Tell the user and suggest trying again later.", ex);
        }
    }

    /**
     * Maps the model's free-text sort arguments onto {@link TaskSort}. Anything missing or unrecognised
     * falls back to the API default (newest first) instead of failing the tool call.
     */
    private TaskSort createTaskSort(String sortBy, String direction) {
        TaskSort.Field field = parseEnum(TaskSort.Field.class, sortBy, TaskSort.Field.CREATED_AT);
        TaskSort.Direction dir = parseEnum(TaskSort.Direction.class, direction, TaskSort.Direction.DESC);
        return new TaskSort(field, dir);
    }

    /** The REST API checks the range with Bean Validation; a tool call does not pass through it, so check here. */
    private static Integer checkEstimate(Integer minutes) {
        if (minutes != null && (minutes < 1 || minutes > 1440)) {
            throw new ToolExecutionException("Invalid estimate " + minutes + ". Use 1 to 1440 minutes, or null if "
                    + "unknown. Nothing was changed.");
        }
        return minutes;
    }

    /** Null or blank means "not passed" (returns null); an unknown value is an error, not a silent no-op. */
    private static <E extends Enum<E>> E parseOptionalEnum(Class<E> type, String value, String label, String allowed) {
        if (value == null || value.isBlank()) {
            return null;
        }
        E parsed = parseEnum(type, value, null);
        if (parsed == null) {
            throw new ToolExecutionException("Invalid " + label + " '" + value + "'. Use " + allowed
                    + ". Nothing was changed.");
        }
        return parsed;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, E fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase().replace('-', '_').replace(' ', '_'));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
