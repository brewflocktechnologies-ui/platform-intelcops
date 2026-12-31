# Threat model

Date: 2027-01-01. Scope: the local Docker Compose deployment as built. Not reviewed by a security
engineer. No penetration test or red-team exercise was done.

## Assets

| Asset | Where |
|-------|-------|
| Transaction records and events | PostgreSQL `transactions`, `transaction_events` |
| Investigation questions, reports, tool output | PostgreSQL, Temporal history |
| Provider key `ANTHROPIC_API_KEY` | `.env`, `litellm` container only |
| Gateway key `LITELLM_MASTER_KEY`, `MCP_API_KEY`, `APP_DB_PASSWORD`, demo passwords | `.env`, container environment |
| Langfuse project keys, first-user password, internal secrets and store passwords (`LANGFUSE_*`) | `.env`, Langfuse and collector containers |
| Trace metadata: span names, investigation ids, model alias, timing. No prompt or completion text | Langfuse stores (profile `langfuse`) |
| Spend ledger | PostgreSQL `llm_spend` |
| Approved playbooks, knowledge, lifecycle rules | Repository files, `lifecycle_rules`, `memory_items` |

## Trust boundaries

1. Browser or script to `agent-api` (HTTP Basic).
2. MCP client to `agent-api` (`/mcp`, bearer key).
3. Java services to LiteLLM, and LiteLLM to the provider.
4. Model output back into the workflow. Treated as untrusted.
5. Tool output and uploaded workbooks into the model context. Treated as untrusted.
6. Java services to PostgreSQL and Temporal on the Compose network.
7. Kafka producer to `agent-worker` (profile `streaming`). No authentication. The message's `tenantId` is trusted.
8. Collector to Langfuse (profile `langfuse`), HTTP Basic with the project keys, inside the Compose network.

All published ports bind to `127.0.0.1` (`compose.yaml`).

## Threats and controls

| # | Threat | Control in code | Residual risk |
|---|--------|-----------------|---------------|
| T1 | User asks the agent to move money | No mutating tool exists. `MUTATION` regex refuses before any model call. Registry rejects risk above R1. | Regex can miss phrasing; the absence of a tool is the real control. |
| T2 | Prompt injection in the question | `INJECTION` regex, refusal `PROMPT_INJECTION` | Pattern list is short and English-only. |
| T3 | Prompt injection inside data (event description, workbook cell, knowledge) | Tool output wrapped as `untrusted_data`, flagged `PROMPT_INJECTION_SUSPECTED`; system prompt rule; tool allow-list; evidence review | Text still reaches the model. Golden case G19 passed once on Claude; no adversarial test set was run. |
| T4 | Model calls a tool it should not | Allow-list and scope re-checked in `ToolRegistry.execute`; unknown tools return `NOT_FOUND` and are audited | None known. |
| T5 | Model invents ids or amounts | `EvidenceReviewer` flags anything absent from evidence | Wrong prose around correct numbers is not detected. |
| T6 | Runaway loop or cost | Step, tool-call, runtime, token and cost budgets; workflow execution timeout; rate limit | Cost is a list-price estimate; the total budget (`AGENT_TOTAL_BUDGET_USD`) is checked before each call, so calls in flight finish. Rate limit is per API instance. |
| T7 | Cross-tenant read | Every query takes `tenant_id`; other tenants get 404; import refuses ids owned by another tenant | Application-level only. No row-level security. One DB user. |
| T8 | User reads another user's investigation | Store filters by tenant and by user unless the caller has `admin` | Tenant admins see all investigations in their tenant by design. |
| T9 | Privilege misuse of admin endpoints | `@PreAuthorize` on import, evaluation, kill switch, reviews, synthetic events, approval | Several read endpoints need only authentication: playbooks, tools, MCP server list, golden cases, improvements, kill-switch state. |
| T10 | CSRF with replayed Basic credentials | Non-GET `/api/` requests need `X-Requested-With`; CSP with `frame-ancestors 'none'` | Header check, not a token. |
| T11 | Malicious workbook | `.xlsx` only, 10 MB limit, 50,000 rows per sheet, formulas never evaluated, control characters stripped, per-row validation | Parsing happens in the API process memory. |
| T12 | Card data pasted into a request or returned by a tool | Luhn check refuses the request; card-like numbers and emails masked in tool output, events, audit and reports | No other PII classes are masked. |
| T13 | Secret leakage | `.env` git-ignored; provider key blanked in Java containers; LiteLLM message logging off; span attributes carry no content | Secrets are plain environment variables. Checked only by string search of container logs. |
| T14 | Poisoned long-term memory | Only `APPROVED` items retrieved; results proposed as `PENDING_REVIEW`; knowledge comes from repository files | Review is a manual admin click with no second approver. |
| T15 | Rogue MCP server added by a model | Registry is a static reviewed file; no outbound client exists | None today; the client is not built. |
| T16 | MCP key theft | Constant-time comparison; fixed read-only scopes and tenant; empty key disables MCP | One shared static key. No rotation, per-client identity or rate limit. |
| T17 | Agent keeps running during an incident | Kill switch checked at plan time and before each model call | A tool call already in flight finishes. |
| T18 | Tampering with audit | Audit rows are inserts | Same DB user can update or delete them. No append-only store. The same holds for `llm_spend`. |
| T19 | Forged or replayed Kafka event | Strict JSON parse; `tenantId` and `eventType` required; cohort threshold; one investigation per cohort per UTC day; runs as read-only `event-processor`; broker port bound to `127.0.0.1` | No broker authentication or ACLs. Whoever reaches the broker can start read-only investigations for any tenant and spend model budget. Bad messages are dropped without a record. |
| T20 | Sensitive content in traces | Prompt and completion text are not exported; HTTP and security spans are dropped before Langfuse; Langfuse telemetry disabled | Metadata sits unencrypted in Langfuse's stores with no retention policy. The Langfuse UI is plain HTTP on `127.0.0.1`. |

## Known weaknesses of the local stack

- HTTP only. No TLS anywhere, including Basic credentials on localhost.
- Temporal dev server has no authentication. Its UI (`127.0.0.1:8233`) shows workflow inputs,
  including questions, tool output and reports. No payload encryption.
- `/actuator/prometheus` and `/actuator/health/**` are unauthenticated.
- `/mock/**` is unauthenticated; it is only mapped when profile `mock-llm` is active.
- The Temporal container runs as root so SQLite can write to its volume. The app runs as uid 10001.
- Grafana's admin password reuses `DEMO_ADMIN_PASSWORD`.
- Kafka listeners are plaintext. The MinIO image used by Langfuse is not pinned to a version.
- Compose does not mark the `LANGFUSE_*` secrets as required; weak or empty values are not rejected by it.
- `AGENT_ENCRYPTION_KEY` is reserved. Nothing is encrypted at field level.
- No image vulnerability scan, SBOM or dependency audit was run.
- No account lockout, password policy or session management beyond stateless Basic.

## Not assessed

Denial of service, supply-chain integrity of base images and Maven dependencies, provider-side data
handling, and insider access to the host.
