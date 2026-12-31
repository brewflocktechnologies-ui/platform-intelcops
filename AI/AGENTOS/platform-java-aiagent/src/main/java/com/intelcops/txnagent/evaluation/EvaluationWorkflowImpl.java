package com.intelcops.txnagent.evaluation;

import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import com.intelcops.txnagent.workflows.InvestigationWorkflow;
import com.intelcops.txnagent.workflows.TemporalConfig;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityOptions;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

import java.time.Duration;
import java.util.List;

/** Runs every golden case as a real investigation (child workflow) on the evaluation queue, then scores it. */
public class EvaluationWorkflowImpl implements EvaluationWorkflow {
    private final EvaluationActivities acts = Workflow.newActivityStub(EvaluationActivities.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(60)).build());

    @Override
    public void run(String runId, List<String> caseIds) {
        for (String caseId : caseIds) {
            long start = Workflow.currentTimeMillis();
            InvestigationInput in = acts.prepare(runId, caseId);
            try {
                Workflow.newChildWorkflowStub(InvestigationWorkflow.class, ChildWorkflowOptions.newBuilder()
                        .setWorkflowId("investigation-" + in.investigationId()).setTaskQueue(TemporalConfig.EVALUATION)
                        .setWorkflowExecutionTimeout(Duration.ofMinutes(10)).build()).investigate(in);
            } catch (RuntimeException e) {
                // A failed child is a failed case, not a failed run: scoring reads whatever state was persisted.
            }
            acts.score(runId, caseId, in.investigationId(), Workflow.currentTimeMillis() - start);
        }
        acts.finish(runId);
    }
}
