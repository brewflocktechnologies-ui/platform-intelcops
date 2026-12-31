# Original requirement — summary

Source: Plane work item **INTELCOPS-21**. The full text is long (29 parts). This is a summary for
anyone resuming the work. Where this summary and the work item differ, the work item is right.
For what was actually built, read `PROJECT_STATE.md`.

## Goal
Build, from an empty directory, an "Autonomous Transaction Intelligence Platform" whose main agent
is a **Transaction Investigation Agent**: a specialist that reconstructs transaction lifecycles,
retrieves evidence, correlates related records, finds exceptions and writes verifiable reports.
It must run on a developer laptop with Docker Compose and be demonstrable in a browser.

## Modes
- A. User-initiated investigation of a transaction reference or question.
- B. Natural-language transaction intelligence with real records and metrics.
- C. Proactive investigation triggered by a synthetic event processor or a future Kafka consumer.

## Autonomy
Bounded, not unrestricted. Levels L1 assisted, L2 autonomous read-only, L3 proactive,
L4 supervised non-financial actions. **No autonomous financial mutations.** Refunds, reversals,
payments and ledger changes are out of scope.

## Required building blocks
- Java and Spring Boot application.
- Claude reached **only through LiteLLM**; models and providers configurable.
- Oracle simulated with Excel and PostgreSQL; an adapter boundary for a future real Oracle.
  No Oracle installation; no claim that PostgreSQL is Oracle-compatible.
- Agent orchestration, delegation to specialists, configurable investigation playbooks.
- Extensible Java tool registry and MCP integration.
- Temporal durable workflow execution.
- Memory and RAG.
- Guardrails and authorization.
- Agent evaluations and a continuous-improvement loop.
- Langfuse and OpenTelemetry observability.
- A simple, professional HTML/CSS/JavaScript dashboard.
- Complete local Docker Compose deployment; cloud-native production foundations (Kubernetes, Helm).

## Process rules in the requirement
- Research current stable versions before building; record a decision matrix and ADRs.
- Work in phases 0–10, verify each before the next.
- Never claim a build or container was verified when it was not.
- Keep recovery files so work can resume: `initprompt.md`, `PROJECT_STATE.md`,
  `docs/implementation-plan.md`, `docs/implementation-log.md`, `progress/status.json`,
  `progress/events.jsonl`, `lighthouse.html`.
- Tests and quality gates, including load tests with k6 or similar.

## The 15 factors to document
1 Codebase and modular boundaries. 2 Explicit dependencies. 3 Externalized configuration.
4 Attached backing services. 5 Build/release/run separation. 6 Stateless processes.
7 Port binding. 8 Concurrency and scaling. 9 Disposability. 10 Dev/prod parity.
11 Structured logs. 12 Admin and maintenance processes. 13 API-first contracts.
14 AI observability and evaluation. 15 Security, governance and audit.

## Final demonstration expected
Create `.env`, start with Compose, import the workbook, investigate a transaction, run an analytics
question, trigger a proactive investigation, run evaluations, and show recovery after a worker restart.

## Status pointer
Built; verified with an offline mock model and once against Claude. It lives at
`AI/AGENTOS/platform-java-aiagent` as Nx project `platform-java-aiagent`. Langfuse and Kafka exist as
optional Compose profiles with known ceilings. Helm, CI, load tests and OIDC are not implemented. See `PROJECT_STATE.md` and `docs/production-readiness/gap-register.md`.
