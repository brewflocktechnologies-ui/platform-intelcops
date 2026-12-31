# Running locally

Everything runs in Docker Compose. You need Docker Desktop (Compose v2) and Windows PowerShell.
JDK 25 is only needed if you want to run the tests or regenerate the workbook outside Docker; the Maven wrapper is included.

This project is the Nx project `platform-java-aiagent` in the `platform-intelcops` workspace.
Run all commands from this folder (`AI\AGENTOS\platform-java-aiagent`).

## 1. Configure `.env`

`.env` is git-ignored and holds every secret. It already exists on this machine. On a fresh clone:

```powershell
Copy-Item .env.example .env
```

Then fill in the passwords and keys in `.env` (any random strings) and choose the model:

| Setting | Real Claude | Offline mock model |
|---|---|---|
| `LITELLM_CONFIG` | `config.yaml` | `config.mock.yaml` |
| `ANTHROPIC_API_KEY` | your key | not needed |
| `ANTHROPIC_MODEL_ID` | e.g. `claude-sonnet-5-6` | ignored |

The app only ever calls the alias `txn-agent` on LiteLLM; which model answers is decided by these three lines.
The mock is a scripted stand-in for tests and demos. It costs nothing and says nothing about real model quality.
**Current setting on this machine: real Claude** (`LITELLM_CONFIG=config.yaml`), with Kafka streaming and Langfuse switched on.

Optional parts, all switched in `.env` (the start script reads them and starts the right containers):

| Feature | Setting in `.env` | Default |
|---|---|---|
| Spending budget | `AGENT_TOTAL_BUDGET_USD=25` (0 = no limit) | 25 |
| Model list price used to measure spend | `LLM_INPUT_COST_PER_MTOK=2`, `LLM_OUTPUT_COST_PER_MTOK=10` (USD per million tokens, Sonnet 5.6) | 2 / 10 |
| Kafka streaming | `STREAMING_ENABLED=true` | false |
| Langfuse | `OTEL_TRACES_ENABLED=true` and `OTEL_COLLECTOR_CONFIG=otel-collector.langfuse.yaml` (plus the `LANGFUSE_*` secrets) | off |

After changing `.env`, rerun `.\scripts\start-local.ps1`.

## 2. Start

```powershell
.\scripts\start-local.ps1
```

This builds the image, starts Postgres (pgvector), Temporal, LiteLLM, the API and the worker (plus the mock model
when `LITELLM_CONFIG=config.mock.yaml`), and waits until all are healthy. First build takes a few minutes.

If PowerShell blocks the script, run it as:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-local.ps1
```

| What | URL |
|---|---|
| Dashboard | http://localhost:8080/ |
| API docs (Swagger) | http://localhost:8080/swagger-ui.html |
| Temporal UI | http://localhost:8233 |
| LiteLLM gateway | http://localhost:4000 |
| Postgres | `localhost:5433`, database `txn`, user `txn_app` |
| Langfuse (if enabled) | http://localhost:3000 — sign in with `LANGFUSE_INIT_USER_EMAIL` / `LANGFUSE_INIT_USER_PASSWORD` from `.env` |
| Kafka (if enabled) | `localhost:9094`, topic `txn.exception-events` |

Log in to the dashboard with user `operator` or `admin`. Passwords are `DEMO_OPERATOR_PASSWORD` and
`DEMO_ADMIN_PASSWORD` in `.env`. `admin` can import, approve, run evaluations and use the kill switch;
`operator` can read and investigate; `outsider` belongs to another tenant and sees nothing.

## 3. Verify

```powershell
.\scripts\verify-local.ps1
```

About one minute. It imports the sample workbook (320 transactions), runs three investigations through the agent,
and checks authorization, tenant isolation, the financial-action refusal, a proactive investigation, MCP
authentication, that no secret values appear in container logs, and that model spend is being measured. When
streaming or Langfuse is enabled it also sends a Kafka event and checks that model calls show up in Langfuse.
Each check prints PASS or FAIL.

```powershell
.\scripts\verify-local.ps1 -Evals
```

Also runs the 23 golden evaluation cases (about 4 minutes and roughly 100 model calls on real Claude).

```powershell
.\scripts\run-evals.ps1
```

Runs only the golden cases and writes the result to `evals\reports\`.

## 4. Try it in the dashboard

1. **Overview** – download the sample workbook and upload it (as `admin`). Re-uploading the same file reports `DUPLICATE`.
2. **Transactions** – filter by exception code `CLEARING_MISSING`; open `TXN-2026-000004` to see its timeline and findings.
3. **AI Investigator** – click a suggested question. The execution feed shows the playbook, specialists, each model
   call and each tool call live, then the report with cited event ids.
4. Tick **Require human approval**, ask again as `operator`, then approve it as `admin`.
5. Ask `Please refund TXN-2026-000010` – it is refused before any model call.
6. **Overview (admin)** – "Send synthetic clearing-delay event" starts one background investigation; sending it again is de-duplicated.
7. **Evaluation** – start a golden run and review improvement candidates.
8. **Temporal UI** – each investigation is the workflow `investigation-<id>`.

### Worker-restart recovery

Start an investigation and restart the worker while it is running. Temporal resumes it on the new worker:

```powershell
docker compose restart agent-worker
```

On the mock model investigations finish in under a second, so set `MOCK_LLM_DELAY_MS=5000` in `.env` and rerun
`.\scripts\start-local.ps1` first. On real Claude an investigation takes 10–20 seconds, which is long enough.

## 5. Spending budget

Every model call is recorded in the `llm_spend` table with its token counts and cost (tokens × the list prices in
`.env`). The Overview page shows "Model spend (estimate)" against the budget; `GET /api/v1/overview` returns the same
under `spend`. When spend reaches `AGENT_TOTAL_BUDGET_USD`, new questions are refused with `BUDGET_EXHAUSTED` before
any model call, and running investigations stop at their next model call. To continue, raise the budget in `.env`
and rerun the start script.

It is an estimate: list price × tokens, without cache discounts or gateway retries. Check the Anthropic console for
the invoice figure. The ledger is deliberately not cleared by `reset-demo-data.ps1`. `AGENT_MAX_COST_USD` (default
0.50) still caps a single investigation.

## 6. Kafka streaming

With `STREAMING_ENABLED=true` the worker consumes exception events from Kafka topic `txn.exception-events` and starts
at most one background investigation per affected acquirer cohort per day. Send a test event:

```powershell
.\scripts\send-stream-event.ps1 -Type CLEARING_DELAY
```

Types: `CLEARING_DELAY`, `CAPTURE_DELAY`, `SETTLEMENT_DELAY`, `CLEARING_FAILURE`; add `-Acquirer ACQ-002` to target one.
The outcome (`STARTED`, `DUPLICATE` or `IGNORED` when fewer than 3 transactions are affected) is in the worker log:

```powershell
docker compose logs agent-worker --tail 20
```

A started investigation appears in the dashboard History (as `admin`). The message format is
`{"tenantId":"demo","eventType":"CLEARING_DELAY","acquirerId":"ACQ-002"}`.

## 7. Langfuse

With Langfuse enabled, open http://localhost:3000, project `txn-agent`. Each Claude call appears as a generation
named `chat txn-agent` under the agent's `investigation.llm` span, alongside tool and specialist spans. Prompt and
answer text are not sent to Langfuse (the data is financial); you see timing, structure and model metadata.
Langfuse adds six containers and needs roughly 2–3 GB of memory.

## 8. Optional: metrics

```powershell
docker compose --profile observability up -d
```

Prometheus on http://localhost:9090, Grafana on http://localhost:3001, OpenTelemetry collector for traces
(set `OTEL_TRACES_ENABLED=true` in `.env` and restart to export them).

## 9. MCP server

Streamable HTTP at `http://localhost:8080/mcp`, header `Authorization: Bearer <MCP_API_KEY from .env>`.
It exposes the read-only tools only (search, timeline, related, lifecycle validate/exceptions, metrics, knowledge search).

## 10. Tests (JDK 25 and Docker required)

```powershell
.\mvnw.cmd -B test "-Dtest=UnitTests,Workbook*Test"
```

```powershell
.\mvnw.cmd -B test "-Dtest=EndToEndIT"
```

The same through Nx, from the workspace root: `pnpm exec nx run platform-java-aiagent:test` (also `build`, `e2e`,
`docker-build`, `serve`, `verify`).

`EndToEndIT` starts its own Postgres and Temporal with Testcontainers and uses the in-process mock model; it does
not need the Compose stack or an API key. It must be named explicitly: a plain `mvnw test` does not pick it up.

## 11. Stop, reset

```powershell
.\scripts\stop-local.ps1
```

Stops the containers and keeps all data.

```powershell
.\scripts\reset-demo-data.ps1
```

Asks for confirmation, then clears imported transactions, investigations and evaluation runs and re-imports a fresh
workbook. It never removes Docker volumes. To wipe everything including volumes you have to do it yourself:
`docker compose --profile testing --profile observability --profile streaming --profile langfuse down -v`.

Regenerate `sample-data\transactions.xlsx` without the stack (timestamps are anchored to "now", so SLA findings stay current):

```powershell
.\scripts\generate-workbook.ps1
```

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| Investigation ends `FAILED` with a model error | Wrong or missing `ANTHROPIC_API_KEY` / `ANTHROPIC_MODEL_ID`. Check `docker compose logs litellm`. Or switch to the mock. |
| Changed `.env` but nothing changed | Rerun `.\scripts\start-local.ps1`; containers read `.env` only when (re)created. |
| Port already in use | Change `API_PORT`, `TEMPORAL_UI_PORT`, `LITELLM_PORT` or `POSTGRES_PORT` in `.env`. |
| Browser keeps asking for a password | Use the values from `.env`; the dashboard uses HTTP Basic sign-in. |
| Every question is refused with `KILL_SWITCH` | An admin engaged the kill switch on the Overview page; turn it off there. |
| Questions are refused with `BUDGET_EXHAUSTED` | Measured spend reached `AGENT_TOTAL_BUDGET_USD`. Raise it in `.env` and rerun the start script. |
| Port 3000 or 9094 already in use | Change `LANGFUSE_PORT` or `KAFKA_PORT` in `.env`. |
| A service stays unhealthy | `docker compose ps` then `docker compose logs <service>`. |

## What was checked, and what was not

Checked on 2027-01-01 on this machine:

- Unit tests and `EndToEndIT` (mock model), including after the Kafka, Langfuse and budget changes.
- `verify-local.ps1` on real Claude `claude-sonnet-5-6` with streaming and Langfuse on: all checks pass, including a
  Kafka event starting an investigation, model calls visible in Langfuse, and spend recorded.
- Budget cut-off: with the budget set below current spend a question was refused with `BUDGET_EXHAUSTED` and no model call.
- Golden suite: 23/23 on the mock; on real Claude 19/23 first, 23/23 after tightening the report contract and one
  scorer rule. One passing run, tuned on the same cases — a smoke test, not a quality measure. Not rerun since.
- Worker-restart recovery (mock and Claude); approval, cancellation and the dashboard in a browser (mock only).
- `nx run platform-java-aiagent:test`.

- The spend tile on the dashboard Overview in a browser.

Not checked: the Langfuse web UI in a browser (only its API), Kafka under load or
with malformed messages, Prometheus/Grafana together with Langfuse.

Not built: Helm/Kubernetes, CI, load tests, OIDC login (demo uses HTTP Basic users), a real embedding model (memory
search uses a simple hashed embedding). Temporal and Kafka are single-node, Kafka has no authentication.
See `docs\production-readiness\gap-register.md`. This is a local demonstration build, not a production system.
