package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.workflows.Dto.*;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.CanceledFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.CancellationScope;
import io.temporal.workflow.Promise;
import io.temporal.workflow.Workflow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Durable, bounded orchestrator. Deterministic: no clocks, randomness or I/O here, only activity calls.
 * Plan -> (approval) -> specialist delegation -> bounded tool-calling loop -> evidence review -> report.
 */
public class InvestigationWorkflowImpl implements InvestigationWorkflow {
    static final String REPORT_TOOL = "report_submit";
    private static final Duration APPROVAL_WAIT = Duration.ofMinutes(30);

    private final InvestigationActivities quick = Workflow.newActivityStub(InvestigationActivities.class, ActivityOptions.newBuilder()
            .setStartToCloseTimeout(Duration.ofSeconds(30))
            .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(4).setInitialInterval(Duration.ofSeconds(1))
                    .setBackoffCoefficient(2).setMaximumInterval(Duration.ofSeconds(10)).build()).build());
    // Model calls: longer timeout, few retries, and policy refusals (kill switch, budget) are never retried.
    private final InvestigationActivities llm = Workflow.newActivityStub(InvestigationActivities.class, ActivityOptions.newBuilder()
            .setStartToCloseTimeout(Duration.ofSeconds(150))
            .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).setInitialInterval(Duration.ofSeconds(2))
                    .setBackoffCoefficient(2).setDoNotRetry("POLICY").build()).build());

    private String stage = "QUEUED";
    private Boolean approved;
    private String decidedBy;

    @Override
    public void decide(boolean approved, String by) {
        this.approved = approved;
        this.decidedBy = by;
    }

    @Override
    public String stage() { return stage; }

    @Override
    public String investigate(InvestigationInput in) {
        String id = in.investigationId();
        long started = Workflow.currentTimeMillis();
        List<SpecialistResult> specialists = new ArrayList<>();
        StringBuilder evidence = new StringBuilder();
        int toolCalls = 0, llmCalls = 0, promptTokens = 0, completionTokens = 0;
        String model = null, stop = "COMPLETED";
        Report report = null;
        try {
            stage = "PLANNING";
            quick.setStatus(id, "RUNNING");
            Plan plan = quick.plan(in);
            if (plan.refused())
                return quick.complete(new Completion(id, in.user(), in.sessionId(), in.question(), in.mode(), "REFUSED", plan.refusalCode(),
                        new Report(plan.refusalMessage(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(plan.refusalCode())),
                        new Stats(0, 0, 0, 0, null, plan.refusalCode()), "", List.of()));

            if (in.requireApproval()) {
                stage = "AWAITING_APPROVAL";
                quick.setStatus(id, "AWAITING_APPROVAL");
                quick.emit(id, "approval_requested", "{\"timeoutMinutes\":" + APPROVAL_WAIT.toMinutes() + "}");
                boolean decided = Workflow.await(APPROVAL_WAIT, () -> approved != null);
                if (!decided || !approved)
                    return quick.complete(new Completion(id, in.user(), in.sessionId(), in.question(), in.mode(), "REJECTED",
                            decided ? "REJECTED_BY_" + decidedBy : "APPROVAL_TIMEOUT",
                            new Report(decided ? "The investigation was rejected by " + decidedBy : "No approval was given in time",
                                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()),
                            new Stats(0, 0, 0, 0, null, "NOT_APPROVED"), "", List.of()));
                quick.setStatus(id, "RUNNING");
                quick.emit(id, "approved", "{\"by\":\"" + decidedBy + "\"}");
            }

            int maxToolCalls = Math.min(in.budget().maxToolCalls(), plan.maxToolCalls());
            int maxSteps = Math.min(in.budget().maxIterations(), plan.maxSteps());
            long deadline = started + 1000L * Math.min(in.budget().maxRuntimeSeconds(), plan.timeoutSeconds());

            // ---- Bounded delegation (orchestrator-worker). Depth 1: specialists cannot delegate. -----------------------
            stage = "DELEGATING";
            Workflow.getVersion("delegation-phases", Workflow.DEFAULT_VERSION, 1);
            List<String> refs = new ArrayList<>(in.transactionRefs());
            List<String> pending = new ArrayList<>(plan.specialists());
            pending.remove("evidence-review"); // runs inside complete(), after the report exists
            if (pending.remove("transaction-research")) {
                SpecialistResult research = delegate(in, plan, "transaction-research", refs);
                specialists.add(research);
                research.transactionRefs().stream().filter(r -> !refs.contains(r)).limit(3L - Math.min(3, refs.size())).forEach(refs::add);
            }
            for (int i = 0; i < pending.size(); i += in.budget().maxParallelTasks()) {
                List<Promise<SpecialistResult>> batch = new ArrayList<>();
                for (String s : pending.subList(i, Math.min(pending.size(), i + in.budget().maxParallelTasks())))
                    batch.add(Async.function(this::delegate, in, plan, s, refs));
                for (Promise<SpecialistResult> p : batch) specialists.add(p.get());
            }
            List<Msg> messages = new ArrayList<>(plan.messages());
            StringBuilder brief = new StringBuilder("Specialist findings (deterministic, gathered with approved tools):\n");
            for (SpecialistResult r : specialists) {
                brief.append("- [").append(r.specialist()).append(" / ").append(r.status()).append("] ").append(r.summary()).append('\n');
                r.findings().forEach(f -> brief.append("    * ").append(f).append('\n'));
                evidence.append(r.summary()).append('\n').append(String.join("\n", r.findings())).append('\n')
                        .append(String.join(" ", r.evidenceRefs())).append(' ').append(String.join(" ", r.transactionRefs())).append('\n');
            }
            if (!refs.isEmpty()) brief.append("Transactions in scope: ").append(String.join(", ", refs)).append('\n');
            brief.append("Verify what you need with tools, then call ").append(REPORT_TOOL).append('.');
            messages.add(Msg.of("user", brief.toString()));

            // ---- Bounded tool-calling loop ------------------------------------------------------------------------------
            stage = "INVESTIGATING";
            for (int step = 0; report == null; step++) {
                boolean overCost = in.budget().costMicros(promptTokens, completionTokens) >= in.budget().maxCostMicros();
                boolean outOfBudget = step >= maxSteps || toolCalls >= maxToolCalls || Workflow.currentTimeMillis() > deadline
                        || promptTokens + completionTokens >= in.budget().maxTokens() || overCost;
                if (outOfBudget && "COMPLETED".equals(stop)) {
                    stop = step >= maxSteps ? "MAX_ITERATIONS" : toolCalls >= maxToolCalls ? "MAX_TOOL_CALLS"
                            : Workflow.currentTimeMillis() > deadline ? "MAX_RUNTIME" : overCost ? "MAX_COST" : "MAX_TOKENS";
                    quick.emit(id, "budget_exhausted", "{\"reason\":\"" + stop + "\"}");
                    messages.add(Msg.of("user", "The investigation budget is exhausted (" + stop + "). Do not call any other tool. Call "
                            + REPORT_TOOL + " now with what is established, and list everything unverified under unknowns."));
                } else if (outOfBudget) break; // the model was already asked for a final report and still did not give one
                LlmStep s = llm.llmStep(id, messages, plan.tools(), outOfBudget);
                llmCalls++;
                promptTokens += s.promptTokens();
                completionTokens += s.completionTokens();
                model = s.model();
                messages.add(s.assistant());
                List<ToolCall> calls = s.assistant().toolCalls() == null ? List.of() : s.assistant().toolCalls();
                if (calls.isEmpty()) { // plain-text answer: accept it as the summary
                    report = new Report(s.assistant().content(), List.of(), List.of(), List.of("The model answered without a structured report"),
                            List.of(), List.of(), refs, List.of("UNSTRUCTURED_ANSWER"));
                    break;
                }
                for (ToolCall call : calls) {
                    ToolOutcome out;
                    if (REPORT_TOOL.equals(call.name())) {
                        report = quick.parseReport(call.arguments(), refs);
                        out = new ToolOutcome("OK", "{\"accepted\":true}", List.of());
                    } else if (outOfBudget || toolCalls >= maxToolCalls) {
                        out = new ToolOutcome("DENIED", "{\"error\":\"DENIED\",\"message\":\"Tool-call budget exhausted\"}", List.of());
                    } else {
                        toolCalls++;
                        out = quick.executeTool(in, plan.tools(), call);
                        if ("OK".equals(out.status())) evidence.append(out.content()).append('\n');
                    }
                    messages.add(new Msg("tool", out.content(), null, call.id(), call.name()));
                }
            }
            if (report == null) {
                report = new Report("The investigation stopped (" + stop + ") before the model produced a report. Specialist findings are listed as facts.",
                        specialists.stream().flatMap(r -> r.findings().stream()).limit(20).toList(), List.of(),
                        List.of("No model-authored conclusion is available"), List.of("Re-run with a larger budget or a narrower question"),
                        specialists.stream().flatMap(r -> r.evidenceRefs().stream()).distinct().limit(30).toList(), refs, List.of("PARTIAL_" + stop));
            }
            stage = "REVIEWING";
            String status = quick.complete(new Completion(id, in.user(), in.sessionId(), in.question(), in.mode(), "COMPLETED", stop, report,
                    new Stats(toolCalls, llmCalls, promptTokens, completionTokens, model, stop), evidence.toString(), specialists));
            stage = status;
            return status;
        } catch (CanceledFailure e) {
            // Cancellation was requested: record the final state in a scope that is itself not cancelled.
            int tc = toolCalls, lc = llmCalls, pt = promptTokens, ct = completionTokens;
            String m = model;
            CancellationScope scope = Workflow.newDetachedCancellationScope(() -> quick.complete(new Completion(id, in.user(), in.sessionId(),
                    in.question(), in.mode(), "CANCELLED", "CANCELLED", new Report("The investigation was cancelled.", List.of(), List.of(), List.of(), List.of(),
                    List.of(), in.transactionRefs(), List.of("CANCELLED")), new Stats(tc, lc, pt, ct, m, "CANCELLED"), "", specialists)));
            scope.run();
            stage = "CANCELLED";
            throw e;
        } catch (ActivityFailure e) {
            String cause = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
            String reason = cause != null && cause.contains("KILL_SWITCH") ? "KILL_SWITCH"
                    : cause != null && cause.contains("BUDGET_EXHAUSTED") ? "BUDGET_EXHAUSTED" : "ACTIVITY_FAILED";
            stage = "FAILED";
            return quick.complete(new Completion(id, in.user(), in.sessionId(), in.question(), in.mode(), "FAILED", reason,
                    new Report("The investigation could not be completed: " + reason + ".", specialists.stream().flatMap(r -> r.findings().stream()).limit(20).toList(),
                            List.of(), List.of("The investigation ended early; conclusions are incomplete"), List.of(), List.of(), in.transactionRefs(), List.of(reason)),
                    new Stats(toolCalls, llmCalls, promptTokens, completionTokens, model, reason), evidence.toString(), specialists));
        }
    }

    private SpecialistResult delegate(InvestigationInput in, Plan plan, String specialist, List<String> refs) {
        String taskId = in.investigationId() + ":" + specialist;
        DelegationContract contract = new DelegationContract(taskId, in.investigationId(), specialist,
                "Gather " + specialist + " evidence for: " + in.question(), List.copyOf(refs), in.question(), plan.tools(), in.user(),
                6, 20, "SpecialistResult", "Cite transaction ids and event ids for every finding");
        try {
            return quick.runSpecialist(contract);
        } catch (ActivityFailure e) { // partial failure: the investigation continues without this specialist
            return new SpecialistResult(taskId, specialist, "FAILED", "Specialist did not complete", List.of(), List.of(), List.of(), 0,
                    String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
        }
    }
}
