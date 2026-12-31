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

@WorkflowInterface
public interface EvaluationWorkflow {
    @WorkflowMethod
    void run(String runId, List<String> caseIds);
}

