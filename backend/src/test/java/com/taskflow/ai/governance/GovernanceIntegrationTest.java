package com.taskflow.ai.governance;

import com.jayway.jsonpath.JsonPath;
import com.taskflow.ai.AbstractAiIntegrationTest;
import com.taskflow.ai.ScriptedChatModel;
import com.taskflow.ai.conversation.ConversationRef;
import com.taskflow.ai.conversation.ConversationService;
import com.taskflow.entity.Task;
import com.taskflow.enums.TaskPriority;
import com.taskflow.repository.TaskRepository;
import com.taskflow.service.UserAccountService;
import com.taskflow.support.TestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.taskflow.support.TestUsers.alice;
import static com.taskflow.support.TestUsers.bob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Phase 3.5 over HTTP with PostgreSQL and the scripted model: approvals and the audit trail. */
class GovernanceIntegrationTest extends AbstractAiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ScriptedChatModel model;
    @Autowired
    private TaskRepository taskRepository;
    @Autowired
    private UserAccountService userAccounts;
    @Autowired
    private ConversationService conversations;
    @Autowired
    private PendingActionService pendingActions;
    @Autowired
    private JdbcTemplate jdbc;

    private UUID aliceId;

    @BeforeEach
    void reset() {
        model.reset();
        taskRepository.deleteAll();
        aliceId = userAccounts.resolve(TestUsers.ALICE_SUBJECT, "alice").id();
        userAccounts.resolve(TestUsers.BOB_SUBJECT, "bob");
    }

    @Test
    void aBulkChangeWaitsForApprovalAndIsAppliedExactlyOnceWhenApproved() throws Exception {
        List<Task> tasks = List.of(task("Fix production login bug"), task("Renew passport"),
                task("Prepare sprint review"), task("Reply to customer emails"));
        String conversation = newConversation();
        StringBuilder changes = new StringBuilder();
        for (Task task : tasks) {
            changes.append(changes.isEmpty() ? "" : ",")
                    .append("{\"taskId\":\"").append(task.getId()).append("\",\"priority\":\"HIGH\"}");
        }
        model.invokeAgent("TaskAgent", "Set all four tasks to HIGH")
                .toolCall("updateTasks", "{\"changes\":[" + changes + "]}")
                .text("All four changes wait for your approval.")
                .done("Prepared the bulk change.");

        MvcResult result = mockMvc.perform(post("/api/ai/supervisor/chat").with(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"%s\",\"message\":\"Set all four tasks to high\"}"
                                .formatted(conversation)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataChanged").value(false))
                .andExpect(jsonPath("$.pendingConfirmation.operation").value("BULK_CHANGE"))
                .andExpect(jsonPath("$.pendingConfirmation.changes", hasSize(4)))
                .andExpect(jsonPath("$.guardrails", hasItem("APPROVAL_REQUIRED")))
                .andReturn();
        String confirmationId = JsonPath.read(result.getResponse().getContentAsString(),
                "$.pendingConfirmation.confirmationId");
        assertThat(taskRepository.findAll()).allMatch(task -> task.getPriority() == TaskPriority.LOW);

        // Another user can neither see nor decide it.
        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", confirmationId).with(bob()))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", confirmationId).with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.dataChanged").value(true))
                .andExpect(jsonPath("$.conversationId").value(conversation));
        assertThat(taskRepository.findAll()).allMatch(task -> task.getPriority() == TaskPriority.HIGH);

        // A double click or a replayed request cannot apply it again.
        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", confirmationId).with(alice()))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/ai/audit").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].type", hasItem("CHANGE")))
                .andExpect(jsonPath("$[?(@.type == 'APPROVAL')].outcome", hasItem("APPROVED")))
                .andExpect(jsonPath("$[?(@.type == 'TOOL')].name", hasItem("updateTasks")));
        mockMvc.perform(get("/api/ai/audit").with(bob()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].conversationId", not(hasItem(conversation))));
    }

    @Test
    void rejectingChangesNothing() throws Exception {
        Task task = task("Old draft notes");
        String id = pendingActions.create(ref(), List.of(TaskOperation.delete(task.getId(), task.getTitle())))
                .confirmationId();

        mockMvc.perform(post("/api/ai/confirmations/{id}/reject", id).with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.dataChanged").value(false));

        assertThat(taskRepository.findById(task.getId())).isPresent();
        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", id).with(alice()))
                .andExpect(status().isConflict());
    }

    @Test
    void anExpiredApprovalIsRefused() throws Exception {
        Task task = task("Old draft notes");
        String id = pendingActions.create(ref(), List.of(TaskOperation.delete(task.getId(), task.getTitle())))
                .confirmationId();
        jdbc.update("UPDATE ai_pending_actions SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), UUID.fromString(id));

        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", id).with(alice()))
                .andExpect(status().isGone());
        assertThat(taskRepository.findById(task.getId())).isPresent();
    }

    @Test
    void rulesAreCheckedAgainOnApprovalAndAFailureChangesNothing() throws Exception {
        Task first = task("Renew passport");
        Task second = task("Prepare sprint review");
        String id = pendingActions.create(ref(), List.of(
                new TaskOperation(TaskOperation.Kind.UPDATE, first.getId(), first.getTitle(), null, null,
                        TaskPriority.HIGH, null, null, false, null),
                // A due date in the past breaks TASK_DUE_DATE_NOT_IN_PAST (Phase 3.2).
                new TaskOperation(TaskOperation.Kind.UPDATE, second.getId(), second.getTitle(), null, null,
                        null, null, LocalDate.parse("2020-01-01"), false, null))).confirmationId();

        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", id).with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.dataChanged").value(false));

        // All or nothing: the valid first change was rolled back too.
        assertThat(taskRepository.findById(first.getId())).get()
                .satisfies(task -> assertThat(task.getPriority()).isEqualTo(TaskPriority.LOW));
    }

    @Test
    void anUnknownConfirmationIsNotFound() throws Exception {
        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", UUID.randomUUID()).with(alice()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/ai/confirmations/{id}/approve", "not-an-id").with(alice()))
                .andExpect(status().isNotFound());
    }

    private ConversationRef ref() {
        return conversations.create(aliceId);
    }

    private Task task(String title) {
        return taskRepository.save(new Task(aliceId, title, null, TaskPriority.LOW, null, Instant.now()));
    }

    private String newConversation() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/ai/conversations").with(alice()))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.conversationId");
    }
}
