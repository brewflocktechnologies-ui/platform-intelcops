# Production gap register

Date: 2027-01-01. This project is a local demonstration build. It is not ready for production.
Everything below is a known gap between what was asked (Plane INTELCOPS-21) or what production
needs, and what exists.

Severity: **H** blocks any production use. **M** must be fixed before real users or real data.
**L** limits quality or convenience.

## A. Verification status

Resolved or qualified on 2027-01-01 (real model, then Kafka, Langfuse, the spend budget and the Nx move):

| ID | Was | Now | Evidence |
|----|-----|-----|----------|
| V1 | No real Claude call ever made | **Resolved.** Route app → LiteLLM alias `txn-agent` → Anthropic (`claude-sonnet-5-6`) works; `scripts\verify-local.ps1` passed all checks on it | `infra/litellm/config.yaml` |
| V2 | Golden score existed for the mock only | **Qualified.** Claude: 19/23, then 23/23 after two changes. One passing run of a non-deterministic model on 23 cases; not a statistical quality claim | `evals\reports\run-c6a8a6c9-*.json`, `run-c06ff83a-*.json` |
| V3 | Prompt and tool schema untested on a real model | **Qualified.** Worked after `report_submit` was changed to require `evidenceRefs` and forbid computed amounts | `LlmGateway.java` |
| N1 | Langfuse not implemented | **Implemented with ceilings** (profile `langfuse`). GENERATION observations named `chat txn-agent` were read back through Langfuse's API. Ceilings: F1–F6 | `compose.yaml`, `infra/observability/otel-collector.langfuse.yaml` |
| N2 | Kafka not implemented | **Implemented with ceilings** (profile `streaming`). A `CAPTURE_DELAY` event was consumed and started an investigation; a below-threshold event was `IGNORED`. Ceilings: K1–K5 | `StreamConsumer.java` |
| S14 | Cost budget inert while prices were 0 | **Resolved.** `.env.example` sets 2 and 10 USD per million tokens, so `AGENT_MAX_COST_USD` is effective. A total budget was added (B1–B5). A price of 0 still disables cost tracking | `.env.example`, `Guardrails.java` |
| — | Nested git repository conflicted with `nxworkspace.md` | **Resolved.** The folder is Nx project `platform-java-aiagent` in the outer workspace. Remaining: X1 | `project.json` |
| V5 | `observability` profile not verified | **Qualified.** Collector, Prometheus and Grafana start; Prometheus `up` = 1 for `agent-api` and `agent-worker`. Traces at the collector not inspected; no dashboards shipped | `compose.yaml` |

Still open:

| ID | Gap | Sev | Evidence | Closes when |
|----|-----|-----|----------|-------------|
| V4 | Prompt-injection resistance of the real model: only golden G19 passed, once. No adversarial test set. | H | `evals/golden/golden-cases.yaml` | Adversarial set run against the real model |
| V6 | Scaling `agent-worker` or `agent-api` beyond one replica was not tested. | M | — | Multi-replica run with concurrent investigations |
| V7 | No human has reviewed the code, ADRs or these documents. | H | ADR status lines | Review recorded |
| V8 | Real-model quality rests on a single passing run. No repetition, variance or trend. | M | Two run reports | Several unchanged runs recorded |
| V9 | The schema and the scorer were changed after failures on the same 23 cases, so the suite is partly tuned to itself. | M | `LlmGateway.java`, `EvaluationService.java` | New cases added that the changes were not made for |
| V10 | Approval, cancellation and the browser dashboard check were done with the mock only. Worker restart was later repeated on real Claude (`verify-local.ps1 -Recovery` passed). | L | `scripts/verify-local.ps1 -Recovery` | Repeated on the real route |
| V11 | Traces were confirmed only through the `langfuse` profile (Langfuse API). The collector log of the plain `observability` profile was not inspected. | L | `infra/observability/otel-collector.yaml` | Collector log shows spans with `OTEL_TRACES_ENABLED=true` |

## B. Not implemented

| ID | Gap | Sev | Evidence | What exists instead |
|----|-----|-----|----------|---------------------|
| N3 | Helm chart / Kubernetes manifests | H | No such files | Docker Compose only |
| N4 | k6 or any performance test | M | No load-test assets | None |
| N5 | Temporal workflow replay tests | M | `temporal-testing` on the classpath, unused | One `Workflow.getVersion` marker; behaviour checked end to end only |
| N6 | OIDC / SSO | H | `SecurityConfig.java` | Three HTTP Basic demo users from configuration |
| N7 | Real embedding model | M | `MemoryService.vector` | 256-dim feature-hashed bag-of-words; lexical recall |
| N8 | LLM-judge evaluation | L | `EvaluationService.java` | Deterministic scoring only |
| N9 | CI pipeline | H | No workflow files | Nx targets wrap tests and scripts; they are still run by hand |
| N10 | Image vulnerability scan, SBOM, dependency audit | H | None run | Pinned image tags, not digests |
| N11 | Backups and restore procedure | H | No scripts | Named Docker volumes |
| N12 | Oracle adapter | H | Only `PostgresTransactionAdapter` implements `TransactionDataPort` | PostgreSQL simulator fed from Excel |
| N13 | Outbound MCP client | L | `McpServers.java` loads and lists only | A validated registry file with one disabled example |
| N14 | LLM specialists and LLM intent classifier | L | `Specialists.java`, `PlaybookRegistry.select` | Deterministic Java specialists; keyword playbook selection |
| N15 | Supervised non-financial actions (autonomy level L4) | L | All tools are R0/R1 | Read-only investigations with an optional approval gate |
| N16 | Model fallback route | L | Commented example in `config.yaml` | Single deployment behind the alias |
| N17 | Field-level encryption | M | `AGENT_ENCRYPTION_KEY` reserved, unused | Reports stored as plain JSONB |

## C. Local-only shortcuts

| ID | Gap | Sev | Evidence |
|----|-----|-----|----------|
| S1 | Temporal dev server: single node, SQLite, no HA, no auth, no TLS, runs as root | H | `compose.yaml` `temporal` service |
| S2 | Workflow payloads (questions, tool output, reports) unencrypted in Temporal history and visible in its UI | M | No payload codec in `TemporalConfig.java` |
| S3 | No TLS anywhere; Basic credentials over HTTP on localhost | H | `compose.yaml` |
| S4 | Secrets are plain environment variables from `.env` | H | `compose.yaml` `env_file` |
| S5 | LiteLLM master key used as the application key; no virtual keys, budgets or spend log at the gateway (the app keeps its own `llm_spend` ledger) | M | `compose.yaml` `LITELLM_API_KEY` |
| S6 | MCP protected by one shared static bearer key | M | `SecurityConfig.McpApiKeyFilter` |
| S7 | Tenant isolation in application SQL only; one database user; no row-level security | H | `PostgresTransactionAdapter.java` |
| S8 | Rate limit held in memory per API instance | M | `Guardrails.tryAcquire` |
| S9 | SSE implemented by polling PostgreSQL every 400 ms per stream | L | `InvestigationController.stream` |
| S10 | Lifecycle findings recomputed in memory per request, capped at 20,000 transactions | M | `TransactionService.SCAN_LIMIT` |
| S11 | No vector index on `memory_items` | L | `V1__init.sql` |
| S12 | `/actuator/prometheus` and `/actuator/health/**` unauthenticated | M | `SecurityConfig.filterChain` |
| S13 | Audit rows can be altered by the application's database user | M | `tool_audit` has no write protection |
| S15 | Playbooks, knowledge and golden cases are baked into the image | L | `Dockerfile` |
| S16 | Guardrail regexes are English-only and not adversarially tested | M | `Guardrails.java` |
| S17 | `EndToEndIT` is not bound to a Maven phase (no failsafe plugin in `pom.xml`); it has to be selected explicitly | L | `pom.xml` build section |
| S18 | Without the `langfuse` profile the collector only logs spans; no Grafana dashboards or alerts shipped | M | `infra/observability/otel-collector.yaml` |
| S19 | Model version stored on investigations is the alias `txn-agent`: LiteLLM returns the alias as the model name. The upstream id is only in `.env` and LiteLLM config | L | `InvestigationActivitiesImpl.complete` |
| S20 | Claude sometimes sends `lastHours` of 0 or above 8760 to analytics tools; the registry rejects it as `INVALID` and the model retries. Costs a turn and lowers the non-gating `toolArguments` score | L | `CoreTools.java` input constraints |

## C2. Ceilings of the features added later on 2027-01-01

| ID | Gap | Sev | Evidence |
|----|-----|-----|----------|
| K1 | Kafka listeners are plaintext; no authentication, no ACLs | M | `compose.yaml` `kafka` service |
| K2 | `tenantId` is trusted from the message; any producer that reaches the broker can start a read-only investigation for any tenant | H | `StreamConsumer.java` |
| K3 | Invalid messages are logged and skipped; no dead-letter topic | M | `StreamConsumer.onMessage` |
| K4 | Single node, one partition, replication 1; no schema registry | M | `compose.yaml`, `StreamConsumer.exceptionEventsTopic` |
| K5 | No automated test for the consumer; only the live check in `verify-local.ps1` | M | `src/test` |
| F1 | Prompt and completion text are not captured in Langfuse; span metadata and timing only (deliberate: financial data) | L | `application.yml`, collector config |
| F2 | Each model call is its own small trace under an `investigation.llm` span; there is no single trace per investigation | L | `InvestigationActivitiesImpl.observe` |
| F3 | No Langfuse scores, datasets or prompt management wired | L | — |
| F4 | The Langfuse UI was not opened in a browser; checked through `/api/public/v2/observations` only | L | `scripts/verify-local.ps1` |
| F5 | `cgr.dev/chainguard/minio` is not pinned (it publishes no version tags); Langfuse secrets are not marked required in Compose | M | `compose.yaml` |
| F6 | Langfuse's Postgres, ClickHouse, Redis and MinIO are single containers with no backup or retention policy | M | `compose.yaml` |
| B1 | Spend is a list-price estimate from token counts; it ignores cache discounts and gateway retries | L | `Guardrails.recordSpend` |
| B2 | The budget is checked before a call and recorded after it; calls in flight finish, so the total can overshoot | L | `InvestigationActivitiesImpl.llmStep` |
| B3 | Fixed in code: a mid-run budget stop is now reported as `FAILED` / `BUDGET_EXHAUSTED` (was `ACTIVITY_FAILED`). The mapping was not exercised live; only the request-level refusal was. | L | `InvestigationWorkflowImpl` | A live run stopped mid-investigation by the budget |
| B4 | Calls made before the ledger existed are not counted; the ledger stores the alias as model; changing the budget needs the app containers recreated | L | `V2__llm_spend.sql`, `application.yml` |
| B5 | No automated test of the budget refusal; verified live once | M | `UnitTests.java` stubs `budgetExhausted` |
| X1 | Nothing is committed to the outer repository yet; Nx targets are Windows-only (`mvnw.cmd`, PowerShell); only `test` was run through Nx; Maven was kept although `nxworkspace.md` names Gradle as its Java example | L | `project.json` |

The spend ledger is not cleared by `reset-demo-data.ps1`. That is by design, not a gap.

## D. Documentation gaps against the requirement

The requirement lists more documents than this build produced. Present: research (2), ADRs (9),
architecture overview, security (2), evaluation, deployment, runbook, this register, the 15-factor
table, implementation plan and log. Not written as separate files: component, agent-execution,
data, Temporal, MCP and deployment architecture documents; data classification; golden-dataset and
evaluation-results documents; Kubernetes, secrets and backup documents; a readiness report.
Two code comments point at files that do not exist: `docs/security/authorization.md`
(`SecurityConfig.java`) and `docs/architecture/data-architecture.md` (`TransactionDataPort.java`).

## Order of work suggested

1. V8, V9, V4: repeat the real-model suite, add untuned and adversarial cases.
2. V7: human review of architecture and security decisions.
3. N9, N10: CI with tests, scan and SBOM.
4. N6, S3, S4, S6: identity, transport and secrets.
5. S1, S2, N3, N11: real Temporal, orchestration, backups. K1–K3 before any shared broker.
6. N12: Oracle adapter, with S7 addressed at the data layer.
