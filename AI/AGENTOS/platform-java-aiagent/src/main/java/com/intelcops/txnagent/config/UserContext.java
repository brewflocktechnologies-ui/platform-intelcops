package com.intelcops.txnagent.config;

import java.util.Set;

/** Who is acting. Travels with every tool call and workflow so authorization is re-checked server-side. */
public record UserContext(String userId, String tenantId, Set<String> scopes) {
    public boolean has(String scope) { return scopes != null && scopes.contains(scope); }
}
