package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import io.temporal.workflow.QueryMethod;
import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

@WorkflowInterface
public interface InvestigationWorkflow {
    /** @return the final investigation status */
    @WorkflowMethod
    String investigate(InvestigationInput input);

    @SignalMethod
    void decide(boolean approved, String by);

    @QueryMethod
    String stage();
}
