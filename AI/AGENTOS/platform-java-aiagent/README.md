# Autonomous Transaction Intelligence Platform

A Transaction Investigation Agent: it answers questions about payment transactions (authorization → capture →
clearing → settlement), finds lifecycle exceptions, and explains them with cited evidence. Built for Plane work
item INTELCOPS-21. It is a **local demonstration build**, read-only by design: the agent can never move money.

**To run it, read [localrun.md](localrun.md).**

## What is inside

| Part | How |
|---|---|
| Language / framework | Java 25, Spring Boot 4, Spring AI 2 |
| Model access | Claude, only through a LiteLLM gateway alias (`txn-agent`); an offline mock model for tests |
| Durable execution | Temporal workflows; every model call and tool call is an activity, so a restarted worker resumes |
| Data | PostgreSQL + pgvector as the transaction system of record ("Oracle simulator"), Flyway migrations, Excel import (Apache POI) |
| Agent | 7 YAML playbooks, 10 audited read-only tools, 4 specialist sub-tasks, deterministic evidence review |
| Safety | Guardrails before any model call, scopes and tenant isolation, kill switch, budgets, optional human approval |
| Interfaces | REST API + SSE, vanilla HTML/CSS/JS dashboard, MCP server (read-only tools) |
| Quality | 23 golden evaluation cases with gates, improvement candidates from failures and feedback |
| Streaming | Optional Kafka consumer that turns exception events into proactive investigations |
| Cost control | Every model call recorded; configurable total budget (default 25 USD) and per-investigation cap |
| Tracing | OpenTelemetry; optional self-hosted Langfuse for model-call traces |
| Ops | Docker Compose (core plus `testing`, `observability`, `streaming`, `langfuse` profiles), PowerShell scripts |
| Workspace | Nx project `platform-java-aiagent` (targets `build`, `test`, `e2e`, `docker-build`, `serve`, `verify`); native build is Maven |

## Where things are

- `src/main/java/com/intelcops/txnagent/` – code, one package per concern
- `playbooks/`, `evals/golden/`, `sample-data/`, `config/` – behaviour that is data, not code
- `infra/` – LiteLLM and observability configuration
- `scripts/` – start, verify, stop, reset, evaluations
- `docs/` – architecture, ADRs, security, evaluation, deployment, operations, gap register, OpenAPI (`docs/api/openapi.json`)
- `PROJECT_STATE.md`, `progress/`, `lighthouse.html` – current state

## Status

Verified locally with the mock model and with real Claude; see the last section of [localrun.md](localrun.md)
and `docs/production-readiness/gap-register.md` for what is not built (Helm, CI, OIDC, load tests).
