package com.taskflow.ai.orchestration;

import com.taskflow.ai.dto.AgentCallInfo;
import com.taskflow.ai.dto.DailyPlan;
import com.taskflow.ai.dto.ToolCallInfo;
import com.taskflow.ai.governance.ExecutionBudget;
import com.taskflow.ai.governance.ExecutionBudgetExceededException;
import com.taskflow.ai.governance.TaskOperation;
import com.taskflow.ai.tool.MutatesTasks;
import com.taskflow.ai.tool.TaskTools;
import com.taskflow.dto.response.TaskResponse;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.observability.AfterAgentToolExecution;
import dev.langchain4j.agentic.observability.AgentInvocationError;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentRequest;
import dev.langchain4j.agentic.observability.AgentResponse;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.tool.ToolExecution;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A LangChain4j {@link AgentListener} that records, per HTTP request, which agents the supervisor invoked,
 * how long each took, which tools they called and how many tokens were used. The record lives in a
 * {@link ThreadLocal} opened by {@code MultiAgentService} for the duration of one request; the supervisor
 * runs sub-agents synchronously on the calling thread, so the thread-local is sufficient.
 * <p>
 * Everything recorded here is also logged at INFO so a developer can follow a request in the console:
 * {@code agent.invoked name=PlanningAgent durationMs=1830 tools=[getPlanningContext, findTasks]}.
 */
@Slf4j
public class AgentRunRecorder implements AgentListener {

    /**
     * Tool names whose successful execution means task data changed and the UI should refresh: every
     * {@code @Tool} method of {@link TaskTools} marked {@link MutatesTasks}.
     */
    private static final Set<String> MUTATING_TOOLS = mutatingToolNames(TaskTools.class);

    static Set<String> mutatingToolNames(Class<?> toolClass) {
        return Arrays.stream(toolClass.getMethods())
                .filter(method -> method.isAnnotationPresent(Tool.class) && method.isAnnotationPresent(MutatesTasks.class))
                .map(method -> {
                    String declared = method.getAnnotation(Tool.class).name();
                    return declared.isBlank() ? method.getName() : declared;
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    private static final ThreadLocal<Run> CURRENT = new ThreadLocal<>();

    /** Mutable per-request record. */
    public static final class Run {
        private final List<AgentCallInfo> agents = new ArrayList<>();
        private final List<ToolCallInfo> toolCalls = new ArrayList<>();
        private final Map<String, Long> startedAt = new HashMap<>();
        private TokenUsage tokenUsage;
        private int llmCalls;
        /** Latest text answer per sub-agent, in the order the answers were produced. */
        private final Map<String, String> agentOutputs = new LinkedHashMap<>();
        private boolean dataChanged;
        /** Phase 3.2: the last plan PlanningAgent submitted and the rules accepted, and the submissions so far. */
        private DailyPlan plan;
        private int planAttempts;
        /** Phase 3.3: task changes made in this request, and the guardrails that acted, in order. */
        private int writes;
        /** Phase 3.3: what the supervisor asked each sub-agent; quoting it is not inventing (output checks). */
        private final List<String> agentRequests = new ArrayList<>();
        /** Phase 3.3: the user's tasks as the output checks last loaded them; cleared by every write. */
        private List<TaskResponse> taskSnapshot;
        private final java.util.LinkedHashSet<String> guardrails = new java.util.LinkedHashSet<>();
        /** The user's message passed the entry-point input check, so agent-level input guardrails skip it. */
        private boolean inputChecked;
        /** An agent's answer failed the output guardrail and the agent was asked to repair it. */
        private boolean repairPending;
        /** The rejected answer of the pending repair: the one LangChain4j keeps in chat memory. */
        private String pendingDraft;
        /** Rejected answer -> repaired answer, for every repair of this request that succeeded. */
        private final Map<String, String> repairs = new LinkedHashMap<>();
        /** Phase 3.5: the message's execution budget (null: none), and when the message started. */
        private ExecutionBudget budget;
        private final long startedNanos = System.nanoTime();
        /** Phase 3.5: task changes applied in this request, described for the user, in order. */
        private final List<String> applied = new ArrayList<>();
        /** Phase 3.5: task changes held back for the user's approval, in order. */
        private final List<TaskOperation> deferred = new ArrayList<>();
        /** Phase 3.5: every tool call with its arguments, for the audit trail. */
        private final List<ToolAudit> toolAudits = new ArrayList<>();
        /** Why the task rules refused a change in this request, in order (shown by the safe fallback). */
        private final List<String> refusals = new ArrayList<>();

        public int writes() {
            return writes;
        }

        public List<String> applied() {
            return List.copyOf(applied);
        }

        public List<TaskOperation> deferred() {
            return List.copyOf(deferred);
        }

        public List<ToolAudit> toolAudits() {
            return List.copyOf(toolAudits);
        }

        public List<String> refusals() {
            return List.copyOf(refusals);
        }

        public List<String> guardrails() {
            return List.copyOf(guardrails);
        }

        public DailyPlan plan() {
            return plan;
        }

        public List<AgentCallInfo> agents() {
            return List.copyOf(agents);
        }

        public List<ToolCallInfo> toolCalls() {
            return List.copyOf(toolCalls);
        }

        public TokenUsage tokenUsage() {
            return tokenUsage;
        }

        public int llmCalls() {
            return llmCalls;
        }

        public boolean dataChanged() {
            return dataChanged;
        }
    }

    /** Records a plan that passed the plan rules; the response returns the last one. */
    public static void recordPlan(DailyPlan plan) {
        Run run = CURRENT.get();
        if (run != null) {
            run.plan = plan;
        }
    }

    /**
     * Records why the task rules refused a change (for example a past due date or a duplicate title). The reason is
     * the rule's own message, written for the user, so the safe fallback can still say what went wrong.
     */
    public static void recordRefusal(String reason) {
        Run run = CURRENT.get();
        if (run != null && reason != null && !reason.isBlank() && !run.refusals.contains(reason)) {
            run.refusals.add(reason);
        }
    }

    /** The rule refusals of the current request, in order; empty when no request is recorded. */
    public static List<String> refusals() {
        Run run = CURRENT.get();
        return run == null ? List.of() : List.copyOf(run.refusals);
    }

    /** Task changes made so far in the current request, or -1 when no request is recorded (no write limit then). */
    public static int writesSoFar() {
        Run run = CURRENT.get();
        return run == null ? -1 : run.writes;
    }

    /** Counts a task change that succeeded; rejected or failed writes do not use up the write limit. */
    public static void recordWrite() {
        recordWrite(null);
    }

    /**
     * Counts a task change that succeeded and marks the request as having changed data (Phase 3.5: only real writes
     * count, so a change held for approval does not report {@code dataChanged}).
     *
     * @param description what was changed, for a stopped message's report, or null
     */
    public static void recordWrite(String description) {
        Run run = CURRENT.get();
        if (run != null) {
            run.writes++;
            run.dataChanged = true;
            run.taskSnapshot = null;
            if (description != null) {
                run.applied.add(description);
            }
        }
    }

    /**
     * Holds a task change for the user's approval (Phase 3.5).
     *
     * @return false when no request is recorded (nowhere to hold it)
     */
    public static boolean defer(TaskOperation operation) {
        Run run = CURRENT.get();
        if (run == null) {
            return false;
        }
        run.deferred.add(operation);
        return true;
    }

    /**
     * Whether this exact change already waits for approval in the current request. A model that calls the same
     * tool again (or a planner that asks the agent again) must not add the same change to the approval twice.
     */
    public static boolean isDeferred(TaskOperation operation) {
        Run run = CURRENT.get();
        return run != null && run.deferred.contains(operation);
    }

    /** Changes held for approval in the current request so far. */
    public static int deferredCount() {
        Run run = CURRENT.get();
        return run == null ? 0 : run.deferred.size();
    }

    /** Starts recording for the current thread with an execution budget (Phase 3.5). Pair with {@link #close()}. */
    public static Run open(ExecutionBudget budget) {
        Run run = open();
        run.budget = budget;
        return run;
    }

    /**
     * Called before every model call of the current request: refuses the call when the message's budget is spent.
     *
     * @throws ExecutionBudgetExceededException when the budget is spent
     */
    static void beforeLlmCall() {
        Run run = CURRENT.get();
        if (run == null || run.budget == null) {
            return;
        }
        int tokens = run.tokenUsage == null || run.tokenUsage.totalTokenCount() == null ? 0 : run.tokenUsage.totalTokenCount();
        String limit = run.budget.exceededBy(run.llmCalls, tokens,
                Duration.ofNanos(System.nanoTime() - run.startedNanos));
        if (limit != null) {
            log.warn("budget.exceeded limit={} llmCalls={} tokens={}", limit, run.llmCalls, tokens);
            throw new ExecutionBudgetExceededException(limit);
        }
    }

    /**
     * A tool call as the audit trail records it.
     *
     * @param error the error message the model received when the call failed, else null
     */
    public record ToolAudit(String agent, String name, String arguments, boolean success, long durationMs,
                            String error) {
    }

    /**
     * The user's tasks for the output checks, loaded once per request and again only after a write, so checking
     * every agent's answer and the final answer does not reload every task each time.
     */
    public static List<TaskResponse> tasksForChecks(Supplier<List<TaskResponse>> loader) {
        Run run = CURRENT.get();
        if (run == null) {
            return loader.get();
        }
        if (run.taskSnapshot == null) {
            run.taskSnapshot = loader.get();
        }
        return run.taskSnapshot;
    }

    /** Records what a sub-agent was asked (called by {@link #beforeAgentInvocation}). */
    public static void recordAgentRequest(String request) {
        Run run = CURRENT.get();
        if (run != null && request != null && !request.isBlank()) {
            run.agentRequests.add(request);
        }
    }

    /** What the sub-agents were asked in the current request, in order. */
    public static List<String> agentRequests() {
        Run run = CURRENT.get();
        return run == null ? List.of() : List.copyOf(run.agentRequests);
    }

    /** Records that a guardrail acted in the current request (each code once). */
    public static void recordGuardrail(String code) {
        Run run = CURRENT.get();
        if (run != null) {
            run.guardrails.add(code);
        }
    }

    /** The plan accepted so far in the current request, or null. */
    public static DailyPlan currentPlan() {
        Run run = CURRENT.get();
        return run == null ? null : run.plan;
    }

    /** Marks that the entry point already checked the user's message (supervisor path, Phase 3.3). */
    public static void markInputChecked() {
        Run run = CURRENT.get();
        if (run != null) {
            run.inputChecked = true;
        }
    }

    public static boolean inputChecked() {
        Run run = CURRENT.get();
        return run != null && run.inputChecked;
    }

    /**
     * Marks that an agent was asked to repair an answer that failed the output guardrail.
     *
     * @param draft the rejected answer; the first one of a repair is the one LangChain4j stored in chat memory
     */
    public static void markRepairPending(String draft) {
        Run run = CURRENT.get();
        if (run != null) {
            if (!run.repairPending) {
                run.pendingDraft = draft;
            }
            run.repairPending = true;
        }
    }

    /**
     * Completes a pending repair with the answer that passed the checks.
     *
     * @return whether a repair was pending
     */
    public static boolean completeRepair(String repaired) {
        Run run = CURRENT.get();
        if (run == null || !run.repairPending) {
            return false;
        }
        run.repairs.put(run.pendingDraft, repaired);
        run.repairPending = false;
        run.pendingDraft = null;
        return true;
    }

    /**
     * Rejected answer to repaired answer, for the repairs of the current request. LangChain4j keeps the rejected
     * answer in chat memory and never stores the repaired one; {@code ConversationMemory} uses this to fix that.
     */
    public static Map<String, String> repairs() {
        Run run = CURRENT.get();
        return run == null ? Map.of() : Map.copyOf(run.repairs);
    }

    /** Counts a plan submission in the current request and returns its number (1 for the first). */
    public static int nextPlanAttempt() {
        Run run = CURRENT.get();
        return run == null ? 1 : ++run.planAttempts;
    }

    /** Starts recording for the current thread. Always pair with {@link #close()} in a finally block. */
    public static Run open() {
        Run run = new Run();
        CURRENT.set(run);
        return run;
    }

    public static void close() {
        CURRENT.remove();
    }

    /** Called by {@link TokenAccountingChatModel} after every LLM call of the current request. */
    static void recordLlmCall(TokenUsage usage) {
        Run run = CURRENT.get();
        if (run != null) {
            run.llmCalls++;
            if (usage != null) {
                run.tokenUsage = run.tokenUsage == null ? usage : run.tokenUsage.add(usage);
            }
        }
    }

    /**
     * The text answers of the sub-agents that completed in the current request, in order. An agent the planner
     * called more than once contributes its latest answer only, so a retried agent is not repeated to the user.
     */
    static List<String> agentAnswers() {
        Run run = CURRENT.get();
        return run == null ? List.of() : List.copyOf(run.agentOutputs.values());
    }

    @Override
    public boolean inheritedBySubagents() {
        // Sub-agents (TaskAgent, PriorityAgent, ...) report their tool executions through the same listener.
        return true;
    }

    @Override
    public void beforeAgentInvocation(AgentRequest request) {
        Run run = CURRENT.get();
        if (run != null) {
            run.startedAt.put(request.agentId(), System.nanoTime());
            if (request.inputs() != null) {
                request.inputs().values().forEach(value -> {
                    if (value instanceof String text) {
                        recordAgentRequest(text);
                    }
                });
            }
        }
    }

    @Override
    public void afterAgentInvocation(AgentResponse response) {
        Run run = CURRENT.get();
        if (run == null) {
            return;
        }
        Long started = run.startedAt.remove(response.agentId());
        long durationMs = started == null ? 0 : (System.nanoTime() - started) / 1_000_000;
        boolean subAgent = response.agent().parent() != null;
        if (subAgent) {
            // The supervisor's own completion is not a "hop" the user cares about; only sub-agents are listed.
            run.agents.add(new AgentCallInfo(response.agentName(), durationMs, true));
            if (response.output() instanceof String text && !text.isBlank()) {
                // remove + put moves a repeated agent to the end, keeping "order of the latest answers".
                run.agentOutputs.remove(response.agentName());
                run.agentOutputs.put(response.agentName(), text);
            }
        }
        log.info("agent.invoked name={} durationMs={} subAgent={}", response.agentName(), durationMs, subAgent);
    }

    @Override
    public void onAgentInvocationError(AgentInvocationError error) {
        Run run = CURRENT.get();
        if (run != null) {
            Long started = run.startedAt.remove(error.agentId());
            long durationMs = started == null ? 0 : (System.nanoTime() - started) / 1_000_000;
            if (error.agent().parent() != null) {
                run.agents.add(new AgentCallInfo(error.agentName(), durationMs, false));
            }
        }
        log.warn("agent.failed name={} error={}", error.agentName(), String.valueOf(error.error()));
    }

    @Override
    public void afterAgentToolExecution(AfterAgentToolExecution event) {
        ToolExecution execution = event.toolExecution();
        String name = execution.request().name();
        boolean success = !execution.hasFailed();
        long durationMs = execution.duration() == null ? 0 : execution.duration().toMillis();
        Run run = CURRENT.get();
        if (run != null) {
            run.toolCalls.add(new ToolCallInfo(name, durationMs, success));
            // Phase 3.5: dataChanged is set by the tools when a write really happened (recordWrite), not by a
            // successful call of a mutating tool: a change held for approval succeeds but changes nothing.
            run.toolAudits.add(new ToolAudit(event.agentInstance().name(), name, execution.request().arguments(),
                    success, durationMs, success ? null : execution.result()));
        }
        if (success) {
            log.info("tool.executed agent={} tool={} durationMs={} success=true",
                    event.agentInstance().name(), name, durationMs);
        } else {
            log.info("tool.executed agent={} tool={} durationMs={} success=false error={}",
                    event.agentInstance().name(), name, durationMs, execution.result());
        }
    }
}
