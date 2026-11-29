package com.taskflow.ai.governance;

import com.taskflow.enums.TaskPriority;
import com.taskflow.enums.TaskStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Budgets, redaction and the user-facing descriptions of task operations. */
class GovernanceUnitTest {

    @Test
    void theBudgetRefusesTheCallThatWouldExceedIt() {
        ExecutionBudget budget = new ExecutionBudget(30, 50_000, Duration.ofSeconds(90));

        assertThat(budget.exceededBy(29, 10_000, Duration.ofSeconds(5))).isNull();
        assertThat(budget.exceededBy(30, 10_000, Duration.ofSeconds(5))).isEqualTo("30 model calls");
        assertThat(budget.exceededBy(3, 50_000, Duration.ofSeconds(5))).isEqualTo("50000 tokens");
        assertThat(budget.exceededBy(3, 100, Duration.ofSeconds(91))).isEqualTo("90 seconds");
    }

    @Test
    void auditDetailsMaskDescriptionsAndAreTruncated() {
        String args = "{\"title\":\"Call the bank\",\"description\":\"account 1234, PIN \\\"0000\\\"\"}";

        assertThat(AuditRedactor.redact(args, 500))
                .contains("\"title\":\"Call the bank\"")
                .contains("\"description\":\"[redacted]\"")
                .doesNotContain("1234");
        assertThat(AuditRedactor.redact("x".repeat(800), 500)).hasSize(500);
    }

    @Test
    void operationsDescribeThemselvesForTheApprovalCard() {
        UUID id = UUID.randomUUID();

        assertThat(TaskOperation.delete(id, "Old draft").describe()).isEqualTo("Delete \"Old draft\"");
        assertThat(TaskOperation.status(id, "Renew passport", TaskStatus.COMPLETED).describe())
                .isEqualTo("Mark \"Renew passport\" as COMPLETED");
        assertThat(new TaskOperation(TaskOperation.Kind.UPDATE, id, "Renew passport", null, null, TaskPriority.HIGH,
                null, LocalDate.parse("2026-12-01"), false, null).describe())
                .isEqualTo("Update \"Renew passport\": priority HIGH, due 2026-12-01");
    }

    @Test
    void aStoppedMessageSaysWhatWasDoneAndWhatWaits() {
        String text = BudgetStop.message("30 model calls", List.of("Mark \"A\" as COMPLETED"), 2);

        assertThat(text).contains("execution budget (30 model calls)")
                .contains("- Mark \"A\" as COMPLETED")
                .contains("2 changes wait for your approval");
        assertThat(BudgetStop.message("90 seconds", List.of(), 0)).contains("Nothing was changed");
    }
}
