package com.intelcops.txnagent.tools;

import com.intelcops.txnagent.config.UserContext;

import java.time.Duration;
import java.util.function.BiFunction;

/**
 * One registered capability. To add a tool, declare a bean of this type (see CoreTools): the registry, the agent,
 * the MCP server and the dashboard pick it up without any change to the orchestrator.
 */
public record AgentTool<I, O>(Spec spec, Class<I> inputType, Class<O> outputType, BiFunction<I, UserContext, O> handler) {

    /**
     * @param risk R0 read-only, R1 deterministic analytics. R2/R3 are rejected at registration.
     * @param maxRetries applied by the Temporal activity retry policy; safe because every tool is idempotent.
     */
    public record Spec(String id, String version, String owner, String description, String scope, String risk,
                       String dataClassification, Duration timeout, int maxRetries, int maxRecords, boolean audited,
                       boolean idempotent, boolean mcpExposed) {
        /** Function names on the wire may not contain dots. */
        public String wireName() { return id.replace('.', '_'); }
    }

    public static <I, O> AgentTool<I, O> readOnly(String id, String description, String scope, String risk, boolean mcpExposed,
                                                 Class<I> in, Class<O> out, BiFunction<I, UserContext, O> handler) {
        return new AgentTool<>(new Spec(id, "1.0.0", "transaction-intelligence", description, scope, risk, "CONFIDENTIAL",
                Duration.ofSeconds(10), 2, 50, true, true, mcpExposed), in, out, handler);
    }
}
