# Implementation plan

Date: 2027-01-01. Phases follow the requirement (Plane INTELCOPS-21, Part 25). This file records
what was actually done in each, not what was hoped for. Status values: done, partial, not-started.
The same data is in `progress/status.json`.

## Phase summary

| # | Phase | Status | Delivered | Left out |
|---|-------|--------|-----------|----------|
| 0 | Discovery and architecture | partial | Versions pinned and proven by a working build; decision matrix; 9 ADRs | No recorded review of external sources; ADRs not human-reviewed |
| 1 | Runnable local foundation | done | Spring Boot app, Maven wrapper, Dockerfile, Compose, PostgreSQL, LiteLLM, Temporal dev server, healthchecks, `.env.example`; Nx project `platform-java-aiagent` in the outer workspace | Commit to the outer repository |
| 2 | Oracle simulator and dashboard | done | Workbook generator and importer, schema, query APIs, lifecycle engine, static dashboard | Oracle adapter |
| 3 | Claude agent through LiteLLM | done | Gateway alias, `LlmGateway`, bounded tool loop, structured report tool; verified against Claude (`verify-local.ps1`, golden 23/23 on the second run) | Repeated runs; upstream model id not recorded per investigation |
| 4 | Delegation and playbooks | done | 7 YAML playbooks, deterministic selection, 4 specialists under a contract, evidence reviewer | LLM specialists, LLM intent classifier |
| 5 | Durable autonomy | done | Temporal workflow, retries, budgets, approval signal, cancellation, 4 task queues, idempotency | Replay tests; production Temporal |
| 6 | MCP and extensibility | partial | Tool registry (10 tools), MCP server at `/mcp` with 7 tools, external-server registry file | Outbound MCP client |
| 7 | Evaluations, guardrails and observability | partial | Guardrail layers, kill switch, golden suite (23 cases), improvement candidates, OTel spans, Prometheus metrics, Langfuse profile (metadata only), total spend budget | LLM judge; dashboards; one trace per investigation |
| 8 | Memory and knowledge | partial | Session memory, knowledge ingestion, pgvector search, reviewed episodic memory | Real embedding model |
| 9 | Proactive investigation | done | Synthetic event endpoint, cohort threshold, daily de-duplication, background queue, Kafka consumer (profile `streaming`) | Broker auth, dead-letter topic, consumer test |
| 10 | Independent reviews and certification evidence | not-started | — | Human review, load tests, security testing, scans |
| — | Documentation and progress tracking | partial | This `docs/` tree, `PROJECT_STATE.md`, `initprompt.md`, `progress/`, `lighthouse.html` | Several documents named in the requirement (see gap register, section D) |

## Phase detail

### Phase 1 — foundation
- One image, three roles by Spring profile (`api`, `worker`, `mock-llm`).
- Compose: `postgres`, `temporal`, `litellm`, `agent-api`, `agent-worker`; profile `testing` adds
  `mock-llm`; `observability` adds collector, Prometheus, Grafana; `streaming` adds Kafka; `langfuse`
  adds the collector plus Langfuse and its four stores.
- Flyway migrations `V1__init.sql` and `V2__llm_spend.sql` run on start.
- Nx targets (`project.json`) wrap Maven, Compose and the scripts. Windows commands only.
- Scripts: `start-local`, `stop-local`, `verify-local`, `reset-demo-data`, `run-evals`, `generate-workbook`, `send-stream-event`.

### Phase 2 — simulator and dashboard
- `WorkbookGenerator`: 320 synthetic transactions, seed 42, with pinned scenario transactions that the golden cases reference.
- `WorkbookImporter`: header and row validation, SHA-256 idempotency, tenant-safe upsert.
- `LifecycleEngine`: stage status and findings from events and four SLA rules.
- Dashboard views: Overview, Transactions, AI Investigator, History, Knowledge & Playbooks, Evaluation.

### Phase 3 — agent
- App → LiteLLM alias `txn-agent` → Anthropic (config) or mock (config.mock).
- Tool definitions shown to the model; execution outside the model client.
- Final answer through the `report_submit` tool; plain-text answers are accepted with a warning.

### Phase 4 — delegation and playbooks
- Playbooks: transaction, authorization, capture-clearing, settlement, reversal-refund,
  duplicate-event, anomaly.
- Specialists: transaction-research, lifecycle-analysis, transaction-correlation,
  exception-analysis. Evidence review runs at completion. Depth 1.

### Phase 5 — durability
- Budgets enforced in workflow code; one report-only turn on exhaustion; partial report fallback.
- Approval gate with a 30-minute timer; cancellation recorded in a detached scope.

### Phase 6 — tools and MCP
- `AgentTool` beans with spec, validation and audit. Risk above R1 refused at start-up.
- MCP server over Streamable HTTP with bearer-key auth and fixed read-only scopes.

### Phase 7 — guardrails and evaluation
- Request, tool, budget and output guardrails. Kill switch in the database.
- Golden workflow on its own queue; 12 metrics, 7 gates; candidates on failure or negative feedback.
- Total spend budget: ledger `llm_spend`, refusal `BUDGET_EXHAUSTED` (ADR-009). Langfuse via the collector (ADR-008).

### Phase 8 — memory
- 24-hour session memory, 12 turns. Markdown knowledge split by `##` sections.
- Hashed 256-dim vectors in pgvector. Only approved items retrieved.

### Phase 9 — proactive
- `CLEARING_DELAY`, `CAPTURE_DELAY`, `SETTLEMENT_DELAY`, `CLEARING_FAILURE` map to finding codes.
- At least 3 affected transactions per acquirer cohort; one investigation per cohort per UTC day.
- Two entry points to the same service: `POST /api/v1/events/synthetic` and Kafka topic `txn.exception-events`.

## Verification approach used

1. Unit tests: lifecycle, guardrails, evidence review, playbooks, architecture rules, workbook.
2. `EndToEndIT`: one JVM against Testcontainers PostgreSQL and Temporal, mock model, 10 tests.
3. `scripts\verify-local.ps1 -Evals` against the running Compose stack, first with the mock model, then with Claude.
4. Manual: worker restart, approval, cancellation, dashboard in a browser.
5. Live checks on Claude for Kafka, Langfuse and the spend budget; `nx run platform-java-aiagent:test`.

Results are in `implementation-log.md`.

## Next phases, in order

1. Repeat the real-model golden run several times and add cases the schema was not tuned on.
2. Phase 10: human review, CI, scans, replay and load tests.
3. Identity, TLS and secrets.
4. Production Temporal, orchestration manifests, backups.
5. Oracle adapter, real embeddings, hardening of the Kafka consumer and the Langfuse setup.

Details and evidence: `production-readiness/gap-register.md`.
