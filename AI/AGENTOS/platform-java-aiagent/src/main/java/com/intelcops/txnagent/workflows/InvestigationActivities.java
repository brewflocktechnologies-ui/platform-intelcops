package com.intelcops.txnagent.workflows;

import com.intelcops.txnagent.workflows.Dto.*;
import io.temporal.activity.ActivityInterface;

import java.util.List;

/** Every side effect of an investigation (database, model gateway, tools) happens in one of these activities. */
@ActivityInterface
public interface InvestigationActivities {
    /** Request validation, guardrails, playbook selection, tool discovery, memory and knowledge retrieval. */
    Plan plan(InvestigationInput input);

    SpecialistResult runSpecialist(DelegationContract contract);

    LlmStep llmStep(String investigationId, List<Msg> messages, List<String> tools, boolean reportOnly);

    ToolOutcome executeTool(InvestigationInput input, List<String> allowedTools, ToolCall call);

    /** Lenient parse of the model's report_submit arguments. */
    Report parseReport(String argumentsJson, List<String> transactionRefs);

    void emit(String investigationId, String type, String payloadJson);

    void setStatus(String investigationId, String status);

    /** Evidence review, output validation, persistence, scoring and memory proposal. Idempotent. */
    String complete(Completion completion);
}
