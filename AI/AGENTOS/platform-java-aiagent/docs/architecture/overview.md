# Architecture overview

Date: 2027-01-01. Describes the code as built. Decisions are in `../adr/`.

## Components

```mermaid
flowchart LR
  B[Browser dashboard] -->|HTTP Basic, REST, SSE| API
  M[MCP client] -->|Bearer key, /mcp| API
  subgraph image[txn-agent image]
    API[agent-api<br/>profile api]
    W[agent-worker<br/>profile worker]
    MOCK[mock-llm<br/>profile mock-llm]
  end
  API -->|start, signal, query, cancel| T[Temporal dev server]
  W -->|poll 4 task queues| T
  API --> PG[(PostgreSQL + pgvector)]
  W --> PG
  W -->|alias txn-agent| L[LiteLLM]
  L -->|config.yaml| A[Anthropic API]
  L -->|config.mock.yaml| MOCK
  API -. OTLP traces .-> O[otel-collector]
  W -. OTLP traces .-> O
  P[Prometheus] -. scrape .-> API
  P -. scrape .-> W
  G[Grafana] -.-> P
  O -. OTLP, project keys .-> LF[Langfuse<br/>+ Postgres, ClickHouse, Redis, MinIO]
  K[Kafka<br/>txn.exception-events] -. events .-> W
```

Dotted lines need optional Compose profiles: `observability` (collector, Prometheus, Grafana), `langfuse` (collector, Langfuse and its stores), `streaming` (Kafka). `mock-llm` needs `testing`.

| Package | Responsibility |
|---------|----------------|
| `api` | REST controllers, SSE stream, error mapping |
| `config` | `AppProperties`, security filter chain, `UserContext` |
| `domain` | Records, `LifecycleEngine`, `TransactionService`, `TransactionDataPort`. No framework code. |
| `persistence` | `PostgresTransactionAdapter`, `InvestigationStore` |
| `excel` | Workbook generator and importer |
| `playbook` | YAML playbooks, validation, selection |
| `tools` | `AgentTool`, `CoreTools` (10 tools), `ToolRegistry` |
| `guardrails` | Request checks, masking, kill switch, rate limit, spend ledger and total budget |
| `memory` | Session turns, semantic and episodic items, hashed embeddings |
| `agent` | `LlmGateway` (only model caller), `InvestigationService` |
| `delegation` | Deterministic specialists, `EvidenceReviewer` |
| `workflows` | Investigation and knowledge workflows, activities, worker wiring |
| `evaluation` | Golden suite workflow, scoring, improvement candidates |
| `proactive` | Synthetic event or Kafka message (`StreamConsumer`) to background investigation |
| `mcp` | MCP tool publication, external server registry |
| `mock` | Scripted OpenAI-compatible model |

## Request flow of an investigation

```mermaid
sequenceDiagram
  participant U as Browser
  participant API as agent-api
  participant T as Temporal
  participant W as agent-worker
  participant DB as PostgreSQL
  participant L as LiteLLM
  U->>API: POST /api/v1/investigations
  API->>API: scope check, rate limit
  API->>DB: insert request (idempotency key)
  API->>T: start workflow investigation-{id}
  API-->>U: 202 investigationId
  U->>API: GET .../stream (SSE)
  T->>W: workflow task
  W->>DB: plan: guardrails, playbook, tool discovery, knowledge, session turns
  opt requireApproval
    W->>DB: status AWAITING_APPROVAL
    API->>T: signal decide(approved, by)
  end
  W->>DB: specialists call tools via registry (audited)
  loop until report or budget exhausted
    W->>L: llmStep (alias txn-agent, tool definitions)
    L-->>W: tool calls or report_submit
    W->>DB: executeTool via registry (authz, validate, mask, audit)
  end
  W->>DB: complete: evidence review, mask, score, persist, propose memory
  API->>DB: tail investigation_events every 400 ms
  API-->>U: SSE events, then completed
```

Steps in words:

1. `InvestigationController.start` checks the `investigate` scope and the per-user rate limit.
2. `InvestigationService` extracts up to five `TXN-yyyy-nnnnnn` references, builds the budget from
   configuration, inserts the request row and starts the workflow. Returns 202.
3. `plan` activity: request guardrails. A refusal ends here with status `REFUSED` and no model call.
   Otherwise it selects a playbook, intersects its tools with the user's scopes, retrieves up to
   three approved knowledge items and recent session turns, and builds the messages.
4. Optional approval: the workflow waits up to 30 minutes for an admin's `decide` signal.
5. Delegation, depth 1: `transaction-research` runs first, then `lifecycle-analysis`,
   `transaction-correlation` and `exception-analysis` in parallel batches. Each gets a
   `DelegationContract` (6 tool calls, 20 s). Their findings become a brief for the model.
6. Tool loop: one model turn per `llmStep`. Tool calls run as separate `executeTool` activities.
   Limits are the smaller of the configured budget and the playbook's. Each model call adds a row
   to `llm_spend`; `llmStep` refuses to call the model once the total budget is used up.
7. `complete` activity: evidence review, masking, runtime score, persistence, session memory, and
   a `PENDING_REVIEW` episodic memory proposal when the report is fully grounded.
8. The browser follows `investigation_events` over SSE and can resume with `Last-Event-ID`.

Final statuses: `COMPLETED`, `REFUSED`, `REJECTED`, `CANCELLED`, `FAILED`. The `outcome` field says
why, for example `MAX_TOOL_CALLS`, `KILL_SWITCH` or `BUDGET_EXHAUSTED`.

## Task queues

| Queue | Used for | Workflows registered |
|-------|----------|----------------------|
| `txn-interactive` | User investigations (default) | Investigation |
| `txn-background` | `background: true` requests and proactive investigations | Investigation |
| `txn-evaluation` | Golden runs and their child investigations | Evaluation, Investigation |
| `txn-knowledge` | Knowledge ingestion, started once per worker start | Knowledge |

All four are polled by every `agent-worker` replica (`TemporalConfig.Workers`).

## Data model summary

One schema, two migrations in `src/main/resources/db/migration/`: `V1__init.sql`, `V2__llm_spend.sql`.

| Group | Tables | Notes |
|-------|--------|-------|
| Oracle simulator | `import_batches`, `transactions`, `transaction_events`, `related_transactions`, `lifecycle_rules` | Amounts `NUMERIC(18,2)`. Four SLA rules seeded. Relations: ORIGINAL, ROOT, CORRELATION. |
| Investigations | `investigation_requests`, `investigation_results`, `investigation_events` | Unique `(tenant_id, idempotency_key)`. Modes USER, PROACTIVE, EVAL. Events feed SSE. |
| Audit | `tool_audit` | One row per tool call: user, tenant, tool, version, source, masked arguments, outcome, duration. |
| Memory | `session_messages`, `memory_items` | Session TTL 24 h, 12 turns. `embedding vector(256)`. Status APPROVED, PENDING_REVIEW, REJECTED, DELETED. |
| Evaluation | `eval_runs`, `eval_results`, `improvement_candidates` | Per-case scores as JSONB. Candidates PROPOSED, APPROVED, REJECTED. |
| Proactive | `proactive_signals` | Key = tenant, finding, cohort, UTC date. De-duplicates signals. |
| Settings | `app_settings` | Holds `kill_switch`. |
| Spend | `llm_spend` | One row per model call: time, investigation id (no foreign key), model alias, prompt and completion tokens, `cost_usd NUMERIC(12,6)`. Not cleared by the reset script. |

## External interfaces

| Interface | Path | Auth |
|-----------|------|------|
| Dashboard | `/` | HTTP Basic |
| REST API | `/api/v1/**` | HTTP Basic, scopes, `X-Requested-With` on non-GET |
| OpenAPI UI | `/swagger-ui.html` | HTTP Basic |
| MCP (Streamable HTTP) | `/mcp` | Bearer `MCP_API_KEY` |
| Health, metrics | `/actuator/health/**`, `/actuator/prometheus` | None |
| Kafka topic (profile `streaming`) | `txn.exception-events`, JSON `tenantId`, `eventType`, `acquirerId` | None, plaintext |
| Langfuse UI (profile `langfuse`) | `http://localhost:3000` | Langfuse login |

## Limits of this description

Nx project `platform-java-aiagent` at `AI/AGENTOS/platform-java-aiagent`. Both model routes were exercised on 2027-01-01: the mock and Claude (one passing golden run).
Stored model version is the alias `txn-agent`. Kafka and Langfuse ceilings: `../adr/ADR-008-kafka-streaming-and-langfuse-tracing.md`.
See `../production-readiness/gap-register.md`.
