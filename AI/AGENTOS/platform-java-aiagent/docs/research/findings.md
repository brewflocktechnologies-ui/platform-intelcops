# Research findings

Date: 2027-01-01. Scope: what the build settled on and what was learned while making it run.
Versions are the ones pinned in `pom.xml`, `compose.yaml` and `Dockerfile`. Those files win over this document.

## 1. What was asked

A local-first Transaction Investigation Agent in Java: Claude through LiteLLM, Temporal for durable
execution, an Oracle simulator fed from Excel, playbooks, tools, MCP, guardrails, memory, evaluations
and a dashboard. Read-only. No financial mutations. Full text: Plane work item INTELCOPS-21
(summary in `initprompt.md`).

## 2. Findings that shaped the design

| # | Finding | Consequence in the code |
|---|---------|-------------------------|
| 1 | LiteLLM exposes an OpenAI-compatible API. | The app uses Spring AI's OpenAI starter against `LLM_BASE_URL` and only knows the alias `txn-agent` (`LlmGateway.java`). No Anthropic SDK in the app. |
| 2 | Spring AI can execute tools itself inside the chat call. | Not used. Tool definitions are passed for the model to see; execution is a separate Temporal activity (`LlmGateway.definitionOnly`, `InvestigationActivitiesImpl.executeTool`). Each tool call is authorized, audited and retried on its own. |
| 3 | Temporal workflow code must be deterministic. | The workflow only calls activities and `Workflow.*` APIs. An ArchUnit rule forbids Spring, JDBC and Spring AI in `*WorkflowImpl` classes (`UnitTests.architectureBoundariesHold`). |
| 4 | The Temporal CLI image ships a single-binary dev server. | `temporalio/temporal` with `server start-dev` and a SQLite file on a volume. One container instead of a cluster. Not HA. |
| 5 | pgvector runs inside the same PostgreSQL as relational data. | One database for the simulator, agent state and vector memory. `memory_items.embedding` is `vector(256)`. |
| 6 | An embedding model would add a second provider or a second paid call path. | A feature-hashed bag-of-words vector is computed in Java (`MemoryService.vector`). Lexical recall only. |
| 7 | The JRE runtime image has no curl or wget. | Container healthcheck uses bash `/dev/tcp` against `/actuator/health/readiness` (`compose.yaml`). |
| 8 | Browsers replay HTTP Basic credentials on cross-site requests. | CSRF token support is off; every non-GET request to `/api/` must carry an `X-Requested-With` header (`SecurityConfig.CustomHeaderCsrfFilter`). |
| 9 | SSE and MCP streaming continue on async dispatches. | `DispatcherType.ASYNC` and `ERROR` are permitted in the filter chain so an already authorized stream is not re-challenged. |
| 10 | Wire function names may not contain dots. | Tool ids such as `transaction.details` go to the model as `transaction_details` (`AgentTool.Spec.wireName`). |
| 11 | Floating point loses money precision in JSON round-trips. | `NUMERIC(18,2)` in SQL, `BigDecimal` in Java, and `USE_BIG_DECIMAL_FOR_FLOATS` where specialists parse tool output. |
| 12 | A model cannot be trusted to grade its own grounding. | `EvidenceReviewer` checks every TXN id, EVT id and amount in the report against tool output with regexes. Golden scoring is deterministic too. |
| 13 | No Anthropic key was available for the first build pass, and tests must run offline. | A scripted mock model (`MockLlmController`, profile `mock-llm`) sits behind LiteLLM via `infra/litellm/config.mock.yaml`. It exercises the full path but is not a model. |
| 14 | With Claude, the first golden run was 19/23: two reports cited no event ids, two contained an amount the model had computed itself. | `report_submit` now requires `evidenceRefs` and says to quote amounts exactly and never add, subtract or total them. The scorer no longer demands cited events when a case names no transactions. Second run: 23/23. |
| 15 | LiteLLM returns the alias as the model name. | Investigations record `txn-agent` as the model version; the upstream id is only in `.env` and LiteLLM config. |
| 16 | Claude sometimes sends `lastHours` of 0 or above 8760 to analytics tools. | The registry returns `INVALID` and the model retries. It lowers the `toolArguments` score; that metric is not a gate. |
| 17 | Langfuse accepts OTLP traces at `/api/public/otel` with HTTP Basic (public key, secret key). | No Langfuse SDK in the app. The collector forwards with `otel-collector.langfuse.yaml` and drops HTTP and security spans. Prompt and completion text are not exported. |
| 18 | Self-hosted Langfuse needs Postgres, ClickHouse, Redis and an S3 store. | Six more containers behind profile `langfuse`: Langfuse 4.108.0 web and worker, `postgres:17`, ClickHouse 26.3.87.14, `redis:7`, MinIO. The MinIO image publishes no version tags, so it is not pinned. |
| 19 | Kafka 4 runs as one node in KRaft mode. | One `apache/kafka:4.2.0` container behind profile `streaming`; `StreamConsumer` forwards to `ProactiveService.onEvent`, which already de-duplicates. |
| 20 | Token prices were needed for any cost limit to work. | `.env.example` sets 2 and 10 USD per million tokens (Sonnet 5.6 list price, taken from the Anthropic pricing page by the builder; not re-checked for this document). Ledger `llm_spend` and `AGENT_TOTAL_BUDGET_USD`. |
| 21 | `nxworkspace.md` names Gradle as the example toolchain for Java. | Maven was kept. Nx `run-commands` targets wrap `mvnw.cmd`, Compose and the scripts. A note, not a reviewed decision. |

## 3. Things deliberately not built

- Langfuse and Kafka were not in the first pass. Both were added later on 2027-01-01 as optional
  Compose profiles, with ceilings (ADR-008). Still not built:
- Helm and Kubernetes manifests.
- An LLM-backed intent classifier. Playbook selection is keyword scoring (`PlaybookRegistry.select`).
- LLM specialists. The specialists are deterministic Java that call tools under a contract (`Specialists.java`).
- An LLM judge for evaluation.
- OIDC. Identity is three configured HTTP Basic demo users.

## 4. Simplifications marked in code

These carry a `ponytail:` comment naming the ceiling.

| Where | Simplification | Ceiling |
|-------|----------------|---------|
| `Guardrails.tryAcquire` | In-memory rate limit | Per API instance, not shared across replicas |
| `InvestigationController.stream` | SSE tails PostgreSQL every 400 ms | One poller per open stream |
| `MemoryService.recentTurns` | Clip and drop old turns | No summarisation |
| `MemoryService.vector` | Hashed bag-of-words | Lexical, not semantic |
| `PlaybookRegistry.select` | Keyword scoring | Ambiguous intents fall to a default |
| `TransactionService` | Findings computed in memory per request | 20,000 transactions scanned at most |
| `WorkbookImporter` | Whole workbook held in memory | Bounded by the 10 MB upload limit |
| `StreamConsumer.onMessage` | Topic trusted for `tenantId`; bad messages skipped | Needs producer ACLs and a dead-letter topic before any shared broker |
| `Guardrails.recordSpend` | List-price estimate from token counts | Ignores cache discounts and gateway retries; calls in flight finish |

## 5. Open questions

- How stable the real-model golden result is. One passing run exists; variance across runs is unknown.
- Whether the keyword playbook selector holds up on real operator phrasing.
- Whether tool descriptions should state the `lastHours` range more plainly to avoid rejected calls.

See `technology-decision-matrix.md` for the component table and `../production-readiness/gap-register.md` for gaps.
