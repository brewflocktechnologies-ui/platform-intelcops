package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.config.UserContext;

import java.util.List;

/** Serializable workflow/activity contracts. Plain data only, so Temporal history stays replayable. */
public final class Dto {
    private Dto() {}

    /** Costs are integer micro-dollars so the workflow can enforce the cost budget deterministically. */
    public record Budget(int maxToolCalls, int maxIterations, int maxParallelTasks, long maxRuntimeSeconds, int maxTokens,
                         long maxCostMicros, long inputMicrosPerMtok, long outputMicrosPerMtok) {
        public long costMicros(long promptTokens, long completionTokens) {
            return (promptTokens * inputMicrosPerMtok + completionTokens * outputMicrosPerMtok) / 1_000_000;
        }
    }

    public record InvestigationInput(String investigationId, UserContext user, String sessionId, String mode, String question,
                                     List<String> transactionRefs, String trigger, boolean requireApproval, Budget budget) {}

    public record ToolCall(String id, String name, String arguments) {}

    /** role: system | user | assistant | tool */
    public record Msg(String role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName) {
        public static Msg of(String role, String content) { return new Msg(role, content, null, null, null); }
    }

    public record Plan(boolean refused, String refusalCode, String refusalMessage, String playbookId, String playbookVersion,
                       String playbookReason, List<String> tools, List<String> specialists, int maxSteps, int maxToolCalls,
                       int timeoutSeconds, List<Msg> messages) {}

    /**
     * The delegation contract. A specialist gets exactly this and nothing more: it cannot widen its tools or
     * data scope, cannot delegate further (depth is fixed at 1) and must return a typed SpecialistResult.
     */
    public record DelegationContract(String taskId, String investigationId, String specialist, String objective,
                                     List<String> approvedTransactionRefs, String approvedQuestion, List<String> allowedTools,
                                     UserContext dataScope, int maxToolCalls, int deadlineSeconds, String expectedResult,
                                     String evidenceRequirements) {}

    /** status: OK | PARTIAL | FAILED | TIMEOUT */
    public record SpecialistResult(String taskId, String specialist, String status, String summary, List<String> findings,
                                   List<String> evidenceRefs, List<String> transactionRefs, int toolCalls, String error) {}

    public record LlmStep(Msg assistant, int promptTokens, int completionTokens, String model) {}

    public record ToolOutcome(String status, String content, List<String> flags) {}

    public record Report(String summary, List<String> confirmedFacts, List<String> hypotheses, List<String> unknowns,
                         List<String> recommendations, List<String> evidenceRefs, List<String> transactionRefs,
                         List<String> warnings) {}

    public record Stats(int toolCalls, int llmCalls, int promptTokens, int completionTokens, String model, String stopReason) {}

    public record Completion(String investigationId, UserContext user, String sessionId, String question, String mode, String status,
                             String outcome, Report report, Stats stats, String evidence, List<SpecialistResult> specialists) {}
}
