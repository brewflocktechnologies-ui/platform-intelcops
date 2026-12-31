# Runbook (local stack)

Date: 2027-01-01. For the Docker Compose deployment on a Windows developer machine.
Scripts run on Windows PowerShell 5.1 and PowerShell 7. Run them from the project root
(`AI/AGENTOS/platform-java-aiagent`). `nx run platform-java-aiagent:serve` and `:verify` call the same scripts.

## Prerequisites

Docker Desktop running. `.env` present (`Copy-Item .env.example .env`, then fill it in).
For the offline mock set `LITELLM_CONFIG=config.mock.yaml`.

## Scripts

| Task | Command | What it does |
|------|---------|--------------|
| Start | `.\scripts\start-local.ps1` | Validates Compose, builds, starts, waits up to 5 min for all services to be healthy, prints URLs. Warns when the real route is selected without `ANTHROPIC_API_KEY`. |
| Verify | `.\scripts\verify-local.ps1` | End-to-end checks, PASS/FAIL per line, exit 1 on any failure. About a minute. |
| Verify + evals | `.\scripts\verify-local.ps1 -Evals` | Adds the golden suite. |
| Verify + recovery | `.\scripts\verify-local.ps1 -Recovery` | Restarts `agent-worker` mid-investigation. Needs `MOCK_LLM_DELAY_MS` ≥ 3000 or a real model. |
| Evals only | `.\scripts\run-evals.ps1` | One golden run, report in `evals\reports\`. Exit 1 if a case fails. |
| Reset data | `.\scripts\reset-demo-data.ps1` | Truncates imported transactions, investigations, audit, evaluation runs, signals and episodic memory, then re-imports a fresh sample workbook. Asks you to type `RESET`; `-Yes` skips the prompt. Volumes are kept. |
| New workbook file | `.\scripts\generate-workbook.ps1` | Regenerates `sample-data\transactions.xlsx` with Maven (needs a local JDK 25). |
| Send a Kafka event | `.\scripts\send-stream-event.ps1 -Type CAPTURE_DELAY` | Publishes one JSON event to `txn.exception-events` through the `kafka` container. Options `-Acquirer`, `-Tenant`. Needs profile `streaming`. Result is in the `agent-worker` log ("Stream event"). |
| Stop | `.\scripts\stop-local.ps1` | `docker compose stop` for all profiles. Volumes are kept. |

What `verify-local.ps1` checks: services healthy; health UP and anonymous API call 401; sample
workbook download; import idempotent (`DUPLICATE` on re-upload); operator import 403; transaction
count and a known missing-clearing case; other tenant 404; three investigations; refund request
`REFUSED` with 0 model calls; proactive signal and de-duplication; MCP 401 without and 200 with the
key; no configured secret value in container logs; the overview has a `spend` section with at least
one model call. With `STREAMING_ENABLED=true` it also sends a Kafka event and waits for the worker
to log it. With the Langfuse collector config it also waits for a GENERATION observation in Langfuse.

Reset keeps the semantic knowledge base, lifecycle rules, the kill-switch setting and the spend
ledger `llm_spend` (money already spent stays counted). It does not touch Temporal history.

## Kill switch

Stops new investigations and further model calls. Stored in `app_settings`, so it survives restarts.

```powershell
# engage (use the admin password from .env; the header is required on non-GET calls)
curl.exe -u "admin:<DEMO_ADMIN_PASSWORD>" -H "X-Requested-With: runbook" -X POST "http://localhost:8080/api/v1/admin/kill-switch?engaged=true"
# check
curl.exe -u "admin:<DEMO_ADMIN_PASSWORD>" "http://localhost:8080/api/v1/admin/kill-switch"
# release
curl.exe -u "admin:<DEMO_ADMIN_PASSWORD>" -H "X-Requested-With: runbook" -X POST "http://localhost:8080/api/v1/admin/kill-switch?engaged=false"
```

Effect: new requests finish as `REFUSED` / `KILL_SWITCH`. A running investigation fails at its next
model call with outcome `KILL_SWITCH`. A tool call already running completes. If the API is down,
set it in the database:

```powershell
docker compose exec -T postgres psql -U txn_app -d txn -c "UPDATE app_settings SET value='true' WHERE key='kill_switch'"
```

To stop one investigation: `POST /api/v1/investigations/{id}/cancel`, or terminate the workflow
`investigation-<id>` in the Temporal UI.

## Where to look

| Need | Where |
|------|-------|
| Application logs | `docker compose logs -f agent-api` / `agent-worker`. JSON (ECS format) on stdout. No log files. |
| Gateway logs | `docker compose logs litellm`. Prompt logging is off. |
| Workflow history, retries, pending activities | Temporal UI `http://localhost:8233`, workflow id `investigation-<id>` or `evaluation-<runId>` |
| Step-by-step events of one investigation | `GET /api/v1/investigations/{id}` → `events`, or table `investigation_events` |
| Tool calls and denials | Same response → `toolAudit`, or table `tool_audit` |
| Import errors | `GET /api/v1/imports`, or table `import_batches.errors` |
| Model spend against the budget | Dashboard Overview tile "Model spend (estimate)", `GET /api/v1/overview` → `spend`, or table `llm_spend` |
| Model calls as traces (profile `langfuse`) | Langfuse `http://localhost:3000`, project `txn-agent`. Metadata and timing only. |
| Kafka consumer activity (profile `streaming`) | `docker compose logs agent-worker --tail 20`, lines with "Stream event" |
| Health | `http://localhost:8080/actuator/health` |
| Metrics | `http://localhost:8080/actuator/prometheus` |
| SQL access | `docker compose exec postgres psql -U txn_app -d txn` |

## Common failures

| Symptom | Likely cause | Action |
|---------|--------------|--------|
| `.env not found` | No `.env` | Copy `.env.example` and fill it in. |
| Compose: `set LITELLM_MASTER_KEY in .env` (or `APP_DB_PASSWORD`) | Required variable empty | Set it. The master key must start with `sk-`. |
| `Not healthy after 5 minutes` | Slow first build, port in use, or a crash loop | `docker compose ps`, then logs of the named service. Change `API_PORT` / `POSTGRES_PORT` on conflict. |
| Investigations end `FAILED` / `ACTIVITY_FAILED` | Model call failed: no provider key, wrong model id, gateway down, or mock config without the `mock-llm` container | Check `docker compose logs litellm`. For the mock, start with `--profile testing` (the start script does this). For Claude, set `ANTHROPIC_API_KEY` and `ANTHROPIC_MODEL_ID`. |
| Requests end `REFUSED` / `BUDGET_EXHAUSTED`; Overview tile shows `EXHAUSTED` | Measured spend reached `AGENT_TOTAL_BUDGET_USD` | Check `spend` in the overview. Raise `AGENT_TOTAL_BUDGET_USD` in `.env` (0 = no limit) and run `.\scripts\start-local.ps1` so the app containers are recreated. Do not delete ledger rows to make room. |
| `send-stream-event.ps1`: "Could not publish" | Profile `streaming` not running | Set `STREAMING_ENABLED=true`, run `start-local.ps1`. |
| Kafka event published, nothing happens | Consumer off, or the message was skipped as invalid, or the result was `IGNORED` / `DUPLICATE` | Worker log: "Stream event ... -> STATUS" or "Skipping invalid stream event". Skipped messages are not kept anywhere. |
| No traces in Langfuse | `OTEL_TRACES_ENABLED` false, wrong `OTEL_COLLECTOR_CONFIG`, or project keys differ from the ones Langfuse was first started with | Check the three settings; `docker compose logs otel-collector`. |
| Overview shows gateway `DOWN` | `litellm` not reachable from `agent-api` | `docker compose ps litellm`; restart it. |
| HTTP 503 "Workflow engine unavailable" on start of an investigation | `temporal` down | `docker compose restart temporal`; the request row is marked `FAILED`. |
| Investigation stays `QUEUED` | No worker polling | `docker compose ps agent-worker`; check its logs for start-up errors. |
| HTTP 403 with no body on POST | Missing `X-Requested-With` header | Add any value for that header. |
| HTTP 403 on import or evaluation | User lacks `import:write` / `eval:run` | Use `admin`. |
| HTTP 429 | More than 30 investigation requests per minute for one user | Wait, or raise `AGENT_RATE_LIMIT_PER_MINUTE`. |
| HTTP 422 on import | Workbook rejected | Read `errors` in the response: sheet, row, column, reason. |
| `/mcp` returns 401 | Missing or wrong bearer key, or `MCP_API_KEY` empty | Send `Authorization: Bearer <MCP_API_KEY>`. |
| Golden cases fail on a database with other data | Cases expect the seed-42 sample workbook | `.\scripts\reset-demo-data.ps1`, then re-run. |
| Recovery check says the investigation "was already ... before the restart" | Mock answers too fast | Set `MOCK_LLM_DELAY_MS=3000` and restart. |
| Application refuses to start: "Invalid playbook" | A playbook YAML failed validation | Fix the file named in the log; rebuild the image. |
| Awaiting approval never ends | No admin decision | `POST /api/v1/investigations/{id}/decision?approved=true` as `admin`; it times out as `REJECTED` after 30 minutes. |

## Restart behaviour

- `agent-worker` restart: in-flight activities are retried by Temporal; the workflow resumes.
  Verified with the mock model and `MOCK_LLM_DELAY_MS`, which Compose passes to `mock-llm`.
- `agent-api` restart: open SSE streams drop; the browser reconnects with `Last-Event-ID`.
- `temporal` restart: state is in the `temporal-data` volume (SQLite).
- `docker compose down -v` deletes all volumes: transactions, investigations and workflow history.
  No script does this.

## Not covered

There are no backups, alerts, on-call procedures or upgrade procedures. This runbook is for a
developer laptop only.
