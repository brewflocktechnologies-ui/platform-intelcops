# Project state

Updated: 2027-01-01
Project: Autonomous Transaction Intelligence Platform — Transaction Investigation Agent
Requirement: Plane work item INTELCOPS-21 (summary in `initprompt.md`)
Location: `AI/AGENTOS/platform-java-aiagent` in the platform-intelcops Nx workspace, Nx project
`platform-java-aiagent`. It is no longer a separate git repository. Nothing is committed to the outer repository yet.

## Current state in one paragraph

A working local build. It starts with Docker Compose, imports a synthetic transaction workbook,
runs read-only investigations as Temporal workflows, and shows them in a browser dashboard.
It was verified first with an offline mock model behind LiteLLM and then, the same day, against
**Claude (`claude-sonnet-5-6`)** through LiteLLM. It is a demonstration build and is not ready for
production. No human has reviewed it. Later the same day three things were added: a Kafka consumer
for proactive events, Langfuse tracing, and a total model-spend budget.

## Stack

Java 25, Spring Boot 4.2.1, Spring AI 2.1.1, Temporal Java SDK 1.42.0, Apache POI 6.0.1,
springdoc 3.3.1. Containers: `pgvector/pgvector:1.0.0-pg19`, `temporalio/temporal:1.11.0`
(dev server), `litellm/litellm:v1.116.0`, `eclipse-temurin:25`. Optional profiles: `apache/kafka:4.2.0`;
Langfuse 4.108.0 with `postgres:17`, ClickHouse 26.3.87.14, `redis:7` and an unpinned MinIO image.
The build stays Maven; Nx targets wrap it. `pom.xml` and `compose.yaml` are authoritative.

## Phase status

| # | Phase | Status |
|---|-------|--------|
| 0 | Discovery and architecture | partial |
| 1 | Runnable local foundation | done |
| 2 | Oracle simulator and dashboard | done |
| 3 | Claude agent through LiteLLM | done — one passing real-model run |
| 4 | Delegation and playbooks | done |
| 5 | Durable autonomy | done |
| 6 | MCP and extensibility | partial — no outbound client |
| 7 | Evaluations, guardrails and observability | partial — Langfuse gets metadata only; no LLM judge |
| 8 | Memory and knowledge | partial — hashed embeddings |
| 9 | Proactive investigation | done — HTTP synthetic events and a Kafka consumer |
| 10 | Independent reviews and certification evidence | not-started |

Machine-readable copy: `progress/status.json`. Static view: `lighthouse.html`.

## Verified on 2027-01-01

With the mock model (`LITELLM_CONFIG=config.mock.yaml`):

- Unit tests and `EndToEndIT` (10 tests, Testcontainers) pass.
- Compose stack: 6 services healthy.
- `scripts\verify-local.ps1 -Evals`: all checks pass, golden suite 23/23.
- Worker restart mid-investigation completes (uses `MOCK_LLM_DELAY_MS`, passed to `mock-llm` by Compose).
- Approval gate and cancellation work. Dashboard works in a browser, including the live SSE feed.

With Claude (`LITELLM_CONFIG=config.yaml`, `ANTHROPIC_MODEL_ID=claude-sonnet-5-6`):

- `scripts\verify-local.ps1`: all checks pass.
- Golden suite: first run 19/23, second run 23/23 after two changes
  (`report_submit` requires `evidenceRefs` and forbids computed amounts; the scorer no longer
  requires cited events when a case names no transactions).
- **Caveat:** one passing run of a non-deterministic model on 23 cases. Not a statistical quality claim.

Observability profile: collector, Prometheus and Grafana start; Prometheus `up` = 1 for
`agent-api` and `agent-worker`. Traces at the collector were not inspected. No dashboards ship.

Added later the same day, each checked against Claude with `scripts\verify-local.ps1` (all checks pass):

- Nx: `nx run platform-java-aiagent:test` ran successfully. Targets: build, test, e2e, docker-build, serve, verify.
- Kafka (profile `streaming`, `STREAMING_ENABLED=true`): a `CAPTURE_DELAY` event on topic
  `txn.exception-events` started a background investigation; a below-threshold event was `IGNORED`.
- Langfuse (profile `langfuse`): GENERATION observations named `chat txn-agent`, one per Claude call,
  were read back through Langfuse's API. Prompt and completion text are not captured.
- Spend budget: with the budget at 0.50 and 0.61 already spent, a request was `REFUSED`
  `BUDGET_EXHAUSTED` with 0 model calls. Restored to 25. Measured so far: about USD 0.68 over 31 calls
  (list-price estimate; calls before the ledger existed, including two golden runs, are not counted).

## Not verified or not built

Repeated real-model runs and adversarial tests. Helm/Kubernetes. Performance tests.
Workflow replay tests. OIDC. A real embedding model. LLM-judge evaluation. CI. Image scan and SBOM.
Backups. Oracle adapter. The Temporal dev server is single-node with no HA.
Kafka is plaintext with no auth and trusts `tenantId` from the message; the consumer has no automated
test. The Langfuse UI was not opened in a browser. Spend is an estimate, not an invoice.
Small known issues: investigations record the alias `txn-agent` as model version, not the upstream
id; Claude sometimes sends an out-of-range `lastHours`, which the registry rejects and the model retries.
Full list: `docs/production-readiness/gap-register.md`.

## How to resume

1. Read `initprompt.md`, then this file, then `docs/implementation-plan.md` and `docs/implementation-log.md`.
2. Check the machine: Docker Desktop running; `.env` present (copy from `.env.example`). Work in
   `AI/AGENTOS/platform-java-aiagent`; commits go to the outer repository and need the owner's approval.
3. Start: `.\scripts\start-local.ps1`
4. Confirm the baseline: `.\scripts\verify-local.ps1 -Evals`
5. If the baseline fails, use `docs/operations/runbook.md` before changing code.
6. Pick the next step below. Update `progress/status.json`, append to `progress/events.jsonl`,
   and add a dated entry to `docs/implementation-log.md` when something is verified.

Rules for whoever resumes:

- Do not record something as verified unless it was run and seen to pass.
- Keep the agent read-only. No financial mutations.
- Do not put secret values in files or logs. Refer to `.env` variable names.
- Human approval is needed for architecture changes; ADRs are still unreviewed.

## Where things are

| Need | Location |
|------|----------|
| Architecture | `docs/architecture/overview.md` |
| Decisions | `docs/adr/` (9 ADRs), `docs/research/` |
| Security | `docs/security/` |
| Evaluation | `docs/evaluation/evaluation.md`, `evals/golden/golden-cases.yaml` |
| Run and operate | `docs/deployment/deployment.md`, `docs/operations/runbook.md`, `scripts/` |
| Gaps | `docs/production-readiness/` |
| Code | `src/main/java/com/intelcops/txnagent/` |
| Playbooks | `playbooks/*.yaml` |
| Config | `src/main/resources/application.yml`, `.env.example`, `infra/`, `project.json` (Nx targets) |

## Next steps, in order

1. **Repeat the real-model golden run** several times without changes and record each result.
   Add cases the schema was not tuned on, and adversarial injection cases.
2. **Human review** of the ADRs, threat model and guardrails.
3. **CI**: build, unit tests, `EndToEndIT`, image scan, SBOM. Bind `EndToEndIT` to a Maven phase.
4. **Workflow replay tests** using `temporal-testing`.
5. **Identity and transport**: OIDC resource server, TLS, per-client MCP credentials, secret manager.
6. **Production Temporal** with payload encryption; orchestration manifests; backups.
7. **Data**: Oracle adapter behind `TransactionDataPort`; row-level tenant isolation.
8. **Quality of retrieval and tracing**: real embedding model; one Langfuse trace per investigation.
9. **Harden the Kafka consumer**: broker auth and ACLs, tenant check, dead-letter topic, an automated test.
10. Load tests.

## Open questions for the owner

- Is USD 25 the right total budget, and should spend be reconciled with the provider invoice?
- May prompt and completion text ever be sent to Langfuse, or must it stay metadata only?
- Is keeping Maven acceptable, given that `nxworkspace.md` names Gradle as its Java example?
- Which identity provider will issue tokens, and what are the real scopes?
- What is the read path to Oracle: replica, query service or export?
