# Deployment

Date: 2027-01-01. The only deployment that exists is Docker Compose on one machine
(`compose.yaml`, project name `txn-agent`). There are no Kubernetes or Helm manifests.
The folder is Nx project `platform-java-aiagent`; `project.json` has targets `build`, `test`, `e2e`,
`docker-build`, `serve` and `verify` (Windows commands). Only `test` was run through Nx.

## Services

| Service | Image | Profile | Host port (127.0.0.1) | Healthcheck |
|---------|-------|---------|-----------------------|-------------|
| `postgres` | `pgvector/pgvector:1.0.0-pg19` | default | `POSTGRES_PORT` (5433) | `pg_isready` |
| `temporal` | `temporalio/temporal:1.11.0` (`server start-dev`) | default | `TEMPORAL_UI_PORT` (8233, UI) | `temporal operator cluster health` |
| `litellm` | `litellm/litellm:v1.116.0` | default | `LITELLM_PORT` (4000) | `/health/liveliness` |
| `agent-api` | `txn-agent:0.1.0`, Spring profile `api` | default | `API_PORT` (8080) | `/actuator/health/readiness` |
| `agent-worker` | `txn-agent:0.1.0`, Spring profile `worker` | default | none | `/actuator/health/readiness` |
| `mock-llm` | `txn-agent:0.1.0`, Spring profile `mock-llm` | `testing` | none | `/actuator/health/readiness` |
| `otel-collector` | `otel/opentelemetry-collector-contrib:0.141.0` | `observability`, `langfuse` | none | none |
| `prometheus` | `prom/prometheus:v3.8.1` | `observability` | 9090 | none |
| `grafana` | `grafana/grafana:12.3.1` | `observability` | 3001 | none |
| `kafka` | `apache/kafka:4.2.0` (single node, KRaft) | `streaming` | `KAFKA_PORT` (9094) | `kafka-broker-api-versions.sh` |
| `langfuse-web` | `langfuse/langfuse:4.108.0` | `langfuse` | `LANGFUSE_PORT` (3000) | none |
| `langfuse-worker` | `langfuse/langfuse-worker:4.108.0` | `langfuse` | none | none |
| `langfuse-postgres` | `postgres:17` | `langfuse` | none | `pg_isready` |
| `langfuse-clickhouse` | `clickhouse/clickhouse-server:26.3.87.14` | `langfuse` | none | `/ping` |
| `langfuse-redis` | `redis:7` | `langfuse` | none | `redis-cli ping` |
| `langfuse-minio` | `cgr.dev/chainguard/minio` (not pinned; no version tags published) | `langfuse` | none | `mc ready` |

Named volumes: `postgres-data`, `temporal-data`, `prometheus-data`, `grafana-data`, `kafka-data` and five `langfuse-*` volumes.
Network: `txn-agent-net`. Memory limits: app containers 768M, postgres and temporal 512M, litellm 1G.

## Compose profiles

| Goal | Setting | Command |
|------|---------|---------|
| Real Claude | `LITELLM_CONFIG=config.yaml`, `ANTHROPIC_API_KEY` set | `docker compose up --build -d` |
| Offline mock | `LITELLM_CONFIG=config.mock.yaml` | `docker compose --profile testing up --build -d` |
| Add observability | `OTEL_TRACES_ENABLED=true` for traces | `docker compose --profile observability up -d` |
| Kafka events | `STREAMING_ENABLED=true` | `docker compose --profile streaming up -d` |
| Langfuse traces | `OTEL_TRACES_ENABLED=true`, `OTEL_COLLECTOR_CONFIG=otel-collector.langfuse.yaml`, the `LANGFUSE_*` values | `docker compose --profile langfuse up -d` |

`scripts\start-local.ps1` adds `--profile testing` automatically when `LITELLM_CONFIG` is
`config.mock.yaml`, `streaming` when `STREAMING_ENABLED=true` and `langfuse` when
`OTEL_COLLECTOR_CONFIG=otel-collector.langfuse.yaml`. It validates the Compose file and waits up to 5 minutes for every service to be healthy.

Verified on 2027-01-01: the mock topology (six services healthy); the real-Claude route
(`verify-local.ps1` all checks, golden suite 23/23 on the second run); the `observability` profile
to this extent: collector, Prometheus and Grafana start, and Prometheus shows `up` = 1 for
`agent-api` and `agent-worker`. No dashboards ship. Also verified on Claude: profile `streaming` (one
event consumed, investigation started) and profile `langfuse` (GENERATION observations read back
through Langfuse's API; its UI was not opened). On first start Langfuse creates organisation and
project `txn-agent`, the API keys and the first user from `.env`. Its telemetry is disabled.

## Image

`Dockerfile` is a two-stage build. Stage one compiles with the Maven wrapper on
`eclipse-temurin:25-jdk-noble` and skips tests. Stage two is `eclipse-temurin:25-jre-noble`, user
uid 10001, with the jar plus `playbooks/`, `config/`, `sample-data/knowledge/` and `evals/golden/`.
No secrets are baked in. The JVM is PID 1 and gets SIGTERM; `stop_grace_period` is 40 s.

Changing a playbook, golden case or knowledge file needs an image rebuild.

## Configuration

Copy `.env.example` to `.env`. `.env` is git-ignored. Compose refuses to start without
`LITELLM_MASTER_KEY` and `APP_DB_PASSWORD`. `DEMO_ADMIN_PASSWORD` is also marked required (Grafana service).

| Variable | Purpose | Example default |
|----------|---------|-----------------|
| `ANTHROPIC_API_KEY` | Provider key. Seen by `litellm` only. | empty |
| `ANTHROPIC_MODEL_ID` | Model behind the alias `txn-agent` | `claude-sonnet-5-6` |
| `LLM_INPUT_COST_PER_MTOK`, `LLM_OUTPUT_COST_PER_MTOK` | USD per million tokens (list price) for the cost budgets and the spend ledger. 0 disables cost tracking. | 2, 10 |
| `LITELLM_MASTER_KEY` | Key the Java services present to LiteLLM. Must start with `sk-`. | placeholder |
| `LITELLM_SALT_KEY` | Reserved. Unused without a LiteLLM database. | empty |
| `LITELLM_CONFIG` | `config.yaml` or `config.mock.yaml` | `config.yaml` |
| `APP_DB_PASSWORD` | PostgreSQL password for `txn_app` | placeholder |
| `TEMPORAL_DB_PASSWORD` | Reserved. The dev server uses SQLite. | empty |
| `AGENT_ENCRYPTION_KEY` | Reserved. No feature uses it. | empty |
| `MCP_API_KEY` | Bearer key for `/mcp`. Empty disables MCP. | placeholder |
| `DEMO_OPERATOR_PASSWORD`, `DEMO_ADMIN_PASSWORD`, `DEMO_OUTSIDER_PASSWORD` | Dashboard users | placeholders |
| `AGENT_MAX_TOOL_CALLS`, `AGENT_MAX_ITERATIONS`, `AGENT_MAX_RUNTIME`, `AGENT_MAX_TOKENS`, `AGENT_MAX_COST_USD` | Investigation budgets | 12, 8, 180s, 60000, 0.50 |
| `API_PORT`, `TEMPORAL_UI_PORT`, `LITELLM_PORT`, `POSTGRES_PORT` | Host ports | 8080, 8233, 4000, 5433 |
| `MOCK_LLM_DELAY_MS` | Delay per mock model call, for the worker-restart demo. Passed to the `mock-llm` service by Compose. | 0 |
| `OTEL_TRACES_ENABLED` | Export OTLP traces to the collector | false |
| `AGENT_TOTAL_BUDGET_USD` | Total USD for model calls, investigations and evaluation runs together. 0 = no limit. | 25 |
| `STREAMING_ENABLED`, `KAFKA_PORT` | Turn the Kafka consumer on in the worker; host port of the broker | false, 9094 |
| `OTEL_COLLECTOR_CONFIG` | Collector config file: `otel-collector.yaml` or `otel-collector.langfuse.yaml` | `otel-collector.yaml` |
| `LANGFUSE_PORT` | Host port of the Langfuse UI | 3000 |
| `LANGFUSE_PUBLIC_KEY`, `LANGFUSE_SECRET_KEY` | Project API keys; created in Langfuse at first start and used by the collector | empty |
| `LANGFUSE_INIT_USER_EMAIL`, `LANGFUSE_INIT_USER_PASSWORD` | First Langfuse user | example address, empty |
| `LANGFUSE_NEXTAUTH_SECRET`, `LANGFUSE_SALT`, `LANGFUSE_ENCRYPTION_KEY` | Langfuse internal secrets; the encryption key must be 64 hex characters | empty |
| `LANGFUSE_DB_PASSWORD`, `LANGFUSE_CLICKHOUSE_PASSWORD`, `LANGFUSE_REDIS_PASSWORD`, `LANGFUSE_MINIO_PASSWORD` | Passwords of Langfuse's stores | empty |

Set by Compose, not `.env`: `APP_DB_URL`, `APP_DB_USER`, `TEMPORAL_TARGET`, `LLM_BASE_URL`,
`LITELLM_API_KEY`, `SPRING_PROFILES_ACTIVE`, `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`,
`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, `KAFKA_BOOTSTRAP_SERVERS`.

Further knobs read by `application.yml` with defaults: `PORT`, `APP_DB_POOL`, `LLM_MODEL_ALIAS`,
`LLM_TIMEOUT`, `LLM_MAX_RETRIES`, `LLM_MAX_TOKENS`, `AGENT_MAX_PARALLEL_TASKS`,
`AGENT_MAX_RESULT_BYTES`, `AGENT_MAX_RECORDS`, `AGENT_RATE_LIMIT_PER_MINUTE`, `TEMPORAL_NAMESPACE`,
`PLAYBOOKS_DIR`, `KNOWLEDGE_DIR`, `GOLDEN_DIR`, `MCP_SERVERS_FILE`.

## URLs after start

| What | URL |
|------|-----|
| Dashboard | `http://localhost:8080/` |
| OpenAPI UI | `http://localhost:8080/swagger-ui.html` |
| MCP endpoint | `http://localhost:8080/mcp` |
| Temporal UI | `http://localhost:8233` |
| LiteLLM | `http://localhost:4000` |
| Prometheus, Grafana (profile `observability`) | `http://localhost:9090`, `http://localhost:3001` |
| Langfuse (profile `langfuse`) | `http://localhost:3000` |
| Kafka (profile `streaming`) | `localhost:9094`, topic `txn.exception-events` |

## Scaling notes

- `agent-worker` has no published port, so `docker compose up -d --scale agent-worker=2` is possible
  in principle. It was not tested.
- `agent-api` holds the rate-limit counters in memory and one SSE poller per open stream.
- Flyway runs in every app container at start. Concurrent first starts were not tested.

## What a real deployment would still need

None of this exists in the repository.

| Area | Needed |
|------|--------|
| Orchestration | Kubernetes manifests or a Helm chart, probes, resource requests, autoscaling |
| Temporal | A real cluster or Temporal Cloud, persistent store, namespace, mTLS, payload encryption |
| Identity | OIDC resource server in place of HTTP Basic; per-client MCP auth |
| Transport | TLS at the edge and between services |
| Secrets | A secret manager; rotation; LiteLLM virtual keys with a database |
| Data | Oracle adapter behind `TransactionDataPort`; managed PostgreSQL; backups and restore tests; row-level security |
| Model | Repeated real-model evaluation runs; the upstream model id recorded per investigation; a real embedding model; fallback route |
| Observability | A managed or backed-up Langfuse, a decision on prompt capture, dashboards, alerts, log shipping |
| Supply chain | CI pipeline, image scan, SBOM, dependency audit, signed images |
| Quality | Load tests, workflow replay tests, security testing |
| Events | A real broker with TLS, authentication and ACLs; a tenant check; a dead-letter topic; a schema registry |

Full list with evidence: `../production-readiness/gap-register.md`.
