package com.intelcops.txnagent.agent;

import com.intelcops.txnagent.config.AppProperties;
import com.intelcops.txnagent.config.UserContext;
import com.intelcops.txnagent.persistence.InvestigationStore;
import com.intelcops.txnagent.workflows.Dto.Budget;
import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import com.intelcops.txnagent.workflows.InvestigationWorkflow;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Starts, cancels and signals investigations. Each investigation is one durable Temporal workflow. */
@Service
public class InvestigationService {
    private static final Pattern TXN = Pattern.compile("TXN-\\d{4}-\\d{6}");

    public record Started(String investigationId, boolean duplicate) {}

    private final WorkflowClient client;
    private final InvestigationStore store;
    private final AppProperties props;

    public InvestigationService(WorkflowClient client, InvestigationStore store, AppProperties props) {
        this.client = client;
        this.store = store;
        this.props = props;
    }

    public Budget budget() {
        var l = props.limits();
        return new Budget(l.maxToolCalls(), l.maxIterations(), l.maxParallelTasks(), l.maxRuntime().toSeconds(), l.maxTokens(),
                micros(l.maxCostUsd()), micros(props.llm().inputCostPerMtok()), micros(props.llm().outputCostPerMtok()));
    }

    private static long micros(BigDecimal usd) { return usd.movePointRight(6).longValue(); }

    public static String workflowId(String investigationId) { return "investigation-" + investigationId; }

    /** Builds the workflow input and persists the request row. Duplicate idempotency keys return the original investigation. */
    public Optional<String> register(InvestigationInput in, String idempotencyKey, String queue) {
        return store.createIfAbsent(in, idempotencyKey, workflowId(in.investigationId()), queue);
    }

    public InvestigationInput input(UserContext user, String question, List<String> refs, String sessionId, String mode, String trigger, boolean requireApproval) {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        if (refs != null) refs.stream().filter(r -> r != null && TXN.matcher(r).matches()).forEach(all::add);
        Matcher m = TXN.matcher(question == null ? "" : question);
        while (m.find()) all.add(m.group());
        return new InvestigationInput(UUID.randomUUID().toString(), user, sessionId == null || sessionId.isBlank() ? UUID.randomUUID().toString() : sessionId,
                mode, question == null ? "" : question.strip(), all.stream().limit(5).toList(), trigger, requireApproval, budget());
    }

    public Started start(UserContext user, String question, List<String> refs, String sessionId, String idempotencyKey, String mode,
                         String trigger, boolean requireApproval, String queue) {
        InvestigationInput in = input(user, question, refs, sessionId, mode, trigger, requireApproval);
        Optional<String> existing = register(in, idempotencyKey == null || idempotencyKey.isBlank() ? in.investigationId() : idempotencyKey, queue);
        if (existing.isPresent()) return new Started(existing.get(), true);
        try {
            WorkflowClient.start(client.newWorkflowStub(InvestigationWorkflow.class, options(in, queue))::investigate, in);
        } catch (RuntimeException e) {
            store.complete(in.investigationId(), "FAILED", "WORKFLOW_ENGINE_UNAVAILABLE", "{\"summary\":\"The workflow engine could not be reached. Nothing was executed.\","
                    + "\"confirmedFacts\":[],\"hypotheses\":[],\"unknowns\":[],\"recommendations\":[],\"evidenceRefs\":[],\"transactionRefs\":[],\"warnings\":[\"WORKFLOW_ENGINE_UNAVAILABLE\"]}",
                    0, 0, 0, 0, BigDecimal.ZERO, props.llm().model(), props.llm().modelVersion(), props.llm().promptVersion(), 0, "{}");
            throw new IllegalStateException("Workflow engine unavailable: " + e.getMessage(), e);
        }
        return new Started(in.investigationId(), false);
    }

    public WorkflowOptions options(InvestigationInput in, String queue) {
        return WorkflowOptions.newBuilder().setWorkflowId(workflowId(in.investigationId())).setTaskQueue(queue)
                .setWorkflowIdReusePolicy(WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                // Hard ceiling on the whole execution, including an approval wait and activity retries.
                .setWorkflowExecutionTimeout(props.limits().maxRuntime().multipliedBy(3).plus(Duration.ofMinutes(in.requireApproval() ? 35 : 5))).build();
    }

    public void cancel(String investigationId) { client.newUntypedWorkflowStub(workflowId(investigationId)).cancel(); }

    public void decide(String investigationId, boolean approved, String by) {
        client.newWorkflowStub(InvestigationWorkflow.class, workflowId(investigationId)).decide(approved, by);
    }

    public String stage(String investigationId) {
        return client.newWorkflowStub(InvestigationWorkflow.class, workflowId(investigationId)).stage();
    }
}
