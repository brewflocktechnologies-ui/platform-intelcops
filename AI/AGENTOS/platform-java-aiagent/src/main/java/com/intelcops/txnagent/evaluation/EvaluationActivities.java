package com.intelcops.txnagent.evaluation;

import com.intelcops.txnagent.workflows.Dto.InvestigationInput;
import io.temporal.activity.ActivityInterface;

@ActivityInterface
public interface EvaluationActivities {
    InvestigationInput prepare(String runId, String caseId);

    void score(String runId, String caseId, String investigationId, long latencyMs);

    void finish(String runId);
}
