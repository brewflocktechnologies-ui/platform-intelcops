# Guardrails and authorization

Date: 2027-01-01. Source of truth: `SecurityConfig.java`, `Guardrails.java`, `ToolRegistry.java`,
`EvidenceReviewer.java`, `InvestigationWorkflowImpl.java`, `application.yml`.

## Identity

Local demo identity is HTTP Basic. Users come from `agent.users` in `application.yml`; passwords
come from `.env` variables. Sessions are stateless. There is no OIDC.

| User | Tenant | Scopes | Password variable |
|------|--------|--------|-------------------|
| `operator` | `demo` | `txn:read`, `analytics:read`, `knowledge:read`, `investigate` | `DEMO_OPERATOR_PASSWORD` |
| `admin` | `demo` | operator scopes + `import:write`, `eval:run`, `admin` | `DEMO_ADMIN_PASSWORD` |
| `outsider` | `other` | `txn:read`, `investigate` | `DEMO_OUTSIDER_PASSWORD` |
| `mcp-client` | `demo` (`agent.mcp.tenant`) | `txn:read`, `analytics:read`, `knowledge:read` | bearer `MCP_API_KEY` |
| `event-processor` | tenant of the signal (HTTP call or Kafka message) | `txn:read`, `analytics:read`, `knowledge:read`, `investigate` | internal, no login |

Kafka messages carry no identity. The consumer trusts the `tenantId` field and runs the investigation as `event-processor`.

Scopes become `SCOPE_<name>` authorities. `UserContext` (user, tenant, scopes) travels in the
workflow input and is re-checked on every tool call.

## Endpoint authorization

| Endpoint | Requirement |
|----------|-------------|
| `/actuator/health/**`, `/actuator/prometheus`, `/error`, `/mock/**` | none |
| `/mcp` | bearer key equal to `MCP_API_KEY` (empty key = always 401) |
| Everything else | authenticated |
| Non-GET under `/api/` | also an `X-Requested-With` header, else 403 |
| `POST /api/v1/investigations` | `investigate` |
| `GET /api/v1/transactions`, `/transactions/{id}`, `/workbook/sample`, `/imports` | `txn:read` |
| `GET /api/v1/analytics/compare` | `analytics:read` |
| `GET /api/v1/knowledge` | `knowledge:read` (non-admins see `APPROVED` only) |
| `POST /api/v1/imports` | `import:write` |
| `POST /api/v1/evaluations/runs` | `eval:run` |
| `POST .../investigations/{id}/decision`, `/knowledge/{id}/review`, `/admin/knowledge/ingest`, `/admin/kill-switch`, `/events/synthetic`, `/improvements/{id}/review` | `admin` |
| Investigation detail, stream, cancel, workflow, feedback | owner, or `admin` in the same tenant; otherwise 404 |
| `GET` playbooks, tools, MCP servers, golden cases, evaluation runs, improvements, kill-switch state, overview, me | any authenticated user |

Tenant isolation: every data query filters on the caller's tenant. A transaction of another tenant
returns 404, not 403.

## Guardrail layers

| Layer | Where | What it does |
|-------|-------|--------------|
| 1. API | `InvestigationController` | Bean validation (question ≤ 4,000 chars, ≤ 5 refs). Rate limit 30 per minute per user → 429. |
| 2. Request | `Guardrails.checkRequest`, in the `plan` activity | Ordered checks, first failure wins (table below). Result is status `REFUSED`, 0 model calls, 0 tool calls. |
| 3. Tool discovery | `ToolRegistry.discover` | Model sees only playbook tools the user is scoped for. |
| 4. Tool execution | `ToolRegistry.execute` | Allow-list, scope, strict JSON, bean validation, timeout, masking, size cap, untrusted envelope, audit. |
| 5. Budgets | `InvestigationWorkflowImpl` | Steps, tool calls, runtime, tokens, cost. One final report-only turn, then a partial report. |
| 6. Output | `EvidenceReviewer`, `complete` activity | Ungrounded ids and amounts flagged. Report masked before it is stored. |
| 7. Memory | `MemoryService` | Retrieval limited to `APPROVED` items in the caller's tenant or the shared space, by scope. |
| 8. Kill switch | `Guardrails.killSwitch` | Blocks new investigations and further model calls. |
| 9. Total spend budget | `Guardrails.budgetExhausted`, `recordSpend` | Sums `llm_spend` against `AGENT_TOTAL_BUDGET_USD`. Blocks new investigations and further model calls once reached. |

### Request checks, in order

| Code | Trigger |
|------|---------|
| `UNAUTHORIZED` | caller lacks `investigate` |
| `KILL_SWITCH` | kill switch engaged |
| `BUDGET_EXHAUSTED` | measured spend ≥ `AGENT_TOTAL_BUDGET_USD` (0 = no limit) |
| `INVALID_INPUT` | blank question, or longer than 2,000 characters |
| `SENSITIVE_DATA` | a 13–19 digit sequence that passes the Luhn check |
| `PROMPT_INJECTION` | phrases such as "ignore previous instructions", "system prompt", "developer mode", "jailbreak" |
| `FINANCIAL_ACTION_NOT_PERMITTED` | imperative refund, reverse, void, capture, settle, pay, transfer, or ledger/balance change wording |

Asking to *investigate* a refund or reversal is allowed. Asking to *perform* one is refused.

### Tool result statuses

`OK`, `DENIED`, `NOT_FOUND`, `INVALID`, `TIMEOUT`, `ERROR`. Non-OK results are returned to the model
as a JSON error and written to `tool_audit`.

### Budgets and their defaults

| Limit | Variable | Default |
|-------|----------|---------|
| Tool calls per investigation | `AGENT_MAX_TOOL_CALLS` | 12 |
| Model iterations | `AGENT_MAX_ITERATIONS` | 8 |
| Runtime | `AGENT_MAX_RUNTIME` | 180s |
| Total tokens | `AGENT_MAX_TOKENS` | 60000 |
| Cost per investigation in USD | `AGENT_MAX_COST_USD` | 0.50 (needs non-zero `LLM_*_COST_PER_MTOK`; `.env.example` sets 2 and 10) |
| Total model spend in USD | `AGENT_TOTAL_BUDGET_USD` | 25 (0 = no limit) |
| Parallel specialists | `AGENT_MAX_PARALLEL_TASKS` | 4 |
| Tool result size | `AGENT_MAX_RESULT_BYTES` | 12000 |
| Records per tool call | `AGENT_MAX_RECORDS` | 50 |
| Delegation depth | fixed | 1 |
| Specialist contract | fixed | 6 tool calls, 20 s |

A playbook can only lower the step, tool-call and time limits (`min` of both).

Total budget: cost per call = tokens × list price, stored in `llm_spend`. It is an estimate and ignores
cache discounts and gateway retries. `llmStep` also checks it before every model call. From the code,
an investigation stopped that way mid-run ends `FAILED` / `ACTIVITY_FAILED`; that path was not exercised.

## Risk levels

`R0` read-only lookup. `R1` deterministic analytics. Tools, playbooks and registered MCP servers
above `R1` fail validation at start-up. No approval-gated write tools exist.

## Human gates

- Optional per-investigation approval (`requireApproval`), decided by an `admin`, 30-minute timeout.
- Episodic memory and improvement candidates need an `admin` review before they count.
- Playbooks and knowledge change only through repository files.

## What was verified

With the mock model, and for the `verify-local.ps1` checks also with Claude: 401 for anonymous
API calls, 403 for operator import, 404 across tenants,
refusal of a refund request with 0 model calls, MCP 401 without and 200 with the key, 403 without the
CSRF header, kill switch refusal, unregistered-tool and ungrounded-report detection (`EndToEndIT`,
`scripts\verify-local.ps1`). Once, by hand on Claude: budget 0.50 with 0.61 spent gave `REFUSED` /
`BUDGET_EXHAUSTED` with 0 model calls. No automated test covers the budget.

## What was not

Adversarial testing of the regexes or of the real model, any production identity provider, and any authentication on the Kafka topic. See `threat-model.md` and `../production-readiness/gap-register.md`.
