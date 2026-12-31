package com.intelcops.txnagent.playbook;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

/** A versioned, approved investigation procedure. Loaded from YAML; the model can pick one but never edit it. */
public record Playbook(
        @NotBlank @Pattern(regexp = "[a-z0-9-]+") String id,
        @NotBlank String version,
        @NotBlank String description,
        boolean enabled,
        @NotEmpty List<String> intents,
        List<String> triggers,
        @NotBlank String objective,
        @NotEmpty List<String> requiredEvidence,
        @NotEmpty List<String> allowedTools,
        List<String> specialists,
        @NotNull @Valid Limits limits,
        @NotEmpty List<String> successConditions,
        List<String> failureConditions,
        List<String> escalationConditions,
        @NotBlank @Pattern(regexp = "R[01]", message = "only R0 and R1 playbooks are supported") String riskLevel,
        @NotBlank String outputSchema) {

    public record Limits(@Min(1) @Max(20) int maxSteps, @Min(1) @Max(30) int maxToolCalls, @Min(5) @Max(900) int timeoutSeconds) {}

    public record Selection(Playbook playbook, String reason) {}
}
