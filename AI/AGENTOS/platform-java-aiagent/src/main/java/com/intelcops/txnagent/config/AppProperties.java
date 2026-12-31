package com.intelcops.txnagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/** All externalised agent configuration. Every server-side limit the agent is bound by lives here. */
@ConfigurationProperties("agent")
public record AppProperties(Llm llm, Limits limits, Guardrails guardrails, List<User> users, Mcp mcp, Temporal temporal,
                            Paths paths, Memory memory) {

    public record Llm(String gateway, String model, String modelVersion, String promptVersion, Duration timeout,
                      int maxRetries, int maxTokens, BigDecimal inputCostPerMtok, BigDecimal outputCostPerMtok) {}

    public record Limits(int maxToolCalls, int maxIterations, int maxDelegationDepth, int maxParallelTasks,
                         Duration maxRuntime, int maxTokens, BigDecimal maxCostUsd, int maxResultBytes, int maxRecords,
                         BigDecimal totalBudgetUsd) {}

    public record Guardrails(int maxInputChars, int rateLimitPerMinute) {}

    public record User(String username, String password, String tenant, Set<String> scopes) {}

    public record Mcp(String apiKey, String tenant, Set<String> scopes, String serversFile) {}

    public record Temporal(String target, String namespace) {}

    public record Paths(String playbooks, String knowledge, String golden) {}

    public record Memory(Duration sessionTtl, int sessionMaxMessages) {}
}
