# ADR-005: One tool registry, exposed to the agent and over MCP

Status: Accepted (local build, not reviewed by a human)

## Context
The model must only reach data through approved, typed, audited capabilities. The same capabilities
should be usable by external MCP clients. Adding a tool should not require touching the orchestrator.

## Decision
- A tool is a Spring bean of type `AgentTool<I, O>` with a `Spec`: id, version, owner, scope, risk,
  data classification, timeout, retries, record cap, `mcpExposed`.
- `ToolRegistry` is the single execution path. Per call it: resolves the tool, checks the caller's
  allow-list, checks the caller's scope, parses arguments strictly (unknown properties fail),
  runs bean validation, executes with a timeout, masks card numbers and emails, flags
  injection-like text, withholds results over `AGENT_MAX_RESULT_BYTES`, wraps output in an
  `untrusted_data` envelope, and writes a `tool_audit` row.
- Only risk `R0` (read-only) and `R1` (deterministic analytics) may register. Anything else fails
  application start.
- The model sees definitions only. Spring AI never executes a tool; the workflow does, one activity
  per call. What the model sees is the playbook allow-list intersected with the user's scopes.
- MCP server: Spring AI MCP, Streamable HTTP at `/mcp`, sync. It publishes the tools with
  `mcpExposed = true` (7 of 10). `transaction.details`, `analytics.compare` and `platform.health`
  are not exposed. Calls run as principal `mcp-client` with a fixed tenant and scopes
  (`agent.mcp.*`) behind a bearer key (`MCP_API_KEY`). An empty key disables MCP.
- MCP client side: `config/mcp-servers.yaml` is a validated registry of trusted external servers.
  The one entry is a disabled example.

## Consequences
- Ten tools, one code path for agent, specialists and MCP. Every call is audited with its source
  (`AGENT`, `SPECIALIST:<name>`, `MCP`).
- Verified: `/mcp` returns 401 without the key and 200 with it; `EndToEndIT` checks the tool list
  and an invalid-argument call.
- MCP uses one shared static key. There is no per-client identity, OAuth, key rotation or rate limit.
- No outbound MCP client exists. The server registry is loaded and listed only; nothing connects.
- Tools are compiled in. There is no runtime plug-in loading.

## Alternatives
- Spring AI `@Tool` methods executed by the framework: less code, no per-call activity, weaker audit.
- A separate MCP server process: clean isolation, duplicates authorization and audit.
- Letting the model write SQL: rejected outright.
