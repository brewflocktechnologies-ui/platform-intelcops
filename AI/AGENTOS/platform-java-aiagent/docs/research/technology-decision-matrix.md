# Technology decision matrix

Date: 2027-01-01. Versions are copied from `pom.xml`, `compose.yaml`, `Dockerfile` and
`.mvn/wrapper/maven-wrapper.properties`. If this table and those files disagree, the files are right.

"Rejected" means not chosen for this local build. It is not a verdict on the alternative.

## Application

| Component | Choice | Version | Why | Alternative rejected |
|-----------|--------|---------|-----|----------------------|
| Language / runtime | Java | 25 (`java.version`) | Requirement. Virtual threads are enabled (`spring.threads.virtual.enabled`). | Kotlin: not asked for. |
| Framework | Spring Boot | 4.2.1 (parent POM) | Security, JDBC, actuator, Flyway and OTel starters in one BOM. | Quarkus / Micronaut: Spring AI needs Spring. |
| Model client | Spring AI OpenAI starter | 2.1.1 (BOM) | LiteLLM speaks the OpenAI wire format. The app stays provider-neutral. | Anthropic SDK in the app: would bypass the gateway rule. |
| MCP server | Spring AI MCP server (WebMVC, Streamable HTTP, sync) | 2.1.1 (BOM) | Same framework, reuses the tool registry. | Hand-written JSON-RPC endpoint. |
| Durable execution | Temporal Java SDK | 1.42.0 | Retries, timers, signals, cancellation and replay after a worker restart. | Spring `@Async` + status table: loses in-flight work on restart. |
| Persistence access | Spring `JdbcClient` | Boot-managed | Parameterised SQL, JSON read models built by PostgreSQL. | JPA/Hibernate: more mapping code than the 17 tables justify. |
| Migrations | Flyway (+ PostgreSQL module) | Boot-managed | Two files (`V1__init.sql`, `V2__llm_spend.sql`), applied on start. | Liquibase: no advantage here. |
| Excel | Apache POI `poi-ooxml` | 6.0.1 | Reads and writes `.xlsx`; formulas are not evaluated. | CSV import: requirement names Excel. |
| API docs | springdoc-openapi | 3.3.1 | Swagger UI at `/swagger-ui.html`. | Hand-written OpenAPI file. |
| Metrics | Micrometer Prometheus registry | Boot-managed | `/actuator/prometheus`. | OTLP metrics: export is disabled in `application.yml`. |
| Tracing | Spring Boot OpenTelemetry starter | Boot-managed | OTLP traces, off unless `OTEL_TRACES_ENABLED=true`. | Langfuse SDK in the app: the collector forwards OTLP to Langfuse instead. |
| Dashboard | Static HTML + CSS + ES modules | n/a | Served by the API from `src/main/resources/static`. No build step. | React/Vite: a Node toolchain for six views. |
| Build | Maven Wrapper | wrapper 3.4.0, Maven 3.9.16 | No host Maven needed; the Docker build uses it too. | Gradle, which `nxworkspace.md` names as its Java example: Maven was kept and wrapped by Nx `run-commands` targets. Not reviewed. |
| Workspace | Nx project `platform-java-aiagent` | `project.json` | Part of the outer platform-intelcops repository, tags `domain:ai`, `area:agentos`, `language:java`. | Separate nested git repository: removed. |
| Stream client | `spring-boot-starter-kafka` | Boot-managed | `@KafkaListener` in the worker, on only when `STREAMING_ENABLED=true`. | Kafka Streams: nothing to aggregate. |

## Tests

| Component | Choice | Version | Why | Alternative rejected |
|-----------|--------|---------|-----|----------------------|
| Unit / integration | JUnit via `spring-boot-starter-test` | Boot-managed | Standard. | — |
| Containers in tests | Testcontainers | 2.0.5 (Boot-managed, not pinned in `pom.xml`) | Real pgvector and a real Temporal dev server in `EndToEndIT`. | H2 / Temporal test environment only: would not test pgvector SQL or real task queues. |
| Architecture rules | ArchUnit | 1.5.1 | Domain purity and workflow determinism as a test. | Convention only. |
| Temporal test kit | `temporal-testing` | 1.42.0 | On the test classpath. No replay test uses it yet. | — |

## Containers

| Service | Image | Tag | Why | Alternative rejected |
|---------|-------|-----|-----|----------------------|
| Database + vectors | `pgvector/pgvector` | `1.0.0-pg19` | One engine for simulator, agent state and memory. | Separate vector store; a real Oracle (explicitly not required). |
| Workflow engine | `temporalio/temporal` | `1.11.0`, `server start-dev` | Single binary with bundled UI. | Multi-service Temporal cluster: heavy for a laptop. Needed for production. |
| Model gateway | `litellm/litellm` | `v1.116.0` | Alias routing, retries, key isolation. Runs without a database. | Direct provider call. |
| App build stage | `eclipse-temurin` | `25-jdk-noble` | Matches the Java version. | — |
| App runtime | `eclipse-temurin` | `25-jre-noble` | JRE only, non-root user 10001. | Distroless: no bash for the healthcheck. |
| Trace collector (profile `observability`) | `otel/opentelemetry-collector-contrib` | `0.141.0` | Receives OTLP; `debug` exporter, plus an exporter to Langfuse with `otel-collector.langfuse.yaml`. | App exporting straight to Langfuse: no place to drop HTTP spans. |
| Metrics store (profile `observability`) | `prom/prometheus` | `v3.8.1` | Scrapes `agent-api` and `agent-worker`. | — |
| Dashboards (profile `observability`) | `grafana/grafana` | `12.3.1` | Prometheus datasource provisioned. No dashboards shipped. | — |
| Event broker (profile `streaming`) | `apache/kafka` | `4.2.0` | Single node, KRaft, plaintext. | Redpanda or a managed broker: not needed locally. |
| LLM traces (profile `langfuse`) | `langfuse/langfuse`, `langfuse/langfuse-worker` | `4.108.0` | Named in the requirement; headless init from `.env`. | Collector logging only. |
| Langfuse stores (profile `langfuse`) | `postgres`, `clickhouse/clickhouse-server`, `redis`, `cgr.dev/chainguard/minio` | `17`, `26.3.87.14`, `7`, not pinned | Required by Langfuse. The MinIO image publishes no version tags. | Reusing the app's PostgreSQL: keeps Langfuse data apart. |

## Design choices that are not products

| Concern | Choice | Why | Alternative rejected |
|---------|--------|-----|----------------------|
| Deployable shape | One image, roles by Spring profile (`api`, `worker`, `mock-llm`) | One build, independent scaling. ADR-001. | Separate services per role. |
| Model routing | Alias `txn-agent` resolved in LiteLLM config | Model change is config, not code. ADR-002. | Model id in Java. |
| Tool execution | Registry + one Temporal activity per call | Per-call authz, validation, audit, retry. ADR-005. | Framework-executed tool callbacks. |
| Playbook selection | Keyword scoring over approved YAML | Deterministic and testable offline. | LLM classifier. |
| Specialists | Deterministic Java under a `DelegationContract` | Bounded tools, budget and deadline; no model cost. | Nested LLM agents. |
| Embeddings | 256-dim hashed bag-of-words | Works offline with no second model. | Embedding model behind LiteLLM. |
| Evaluation | Deterministic checks, 7 gating metrics | Money and lifecycle correctness are not opinions. ADR-007. | LLM judge. |
| Identity | HTTP Basic users from config, scopes as authorities | Enough to prove scope and tenant checks locally. ADR-006. | OIDC provider container. |
| Proactive trigger | HTTP synthetic-event endpoint and a Kafka consumer | Both call `ProactiveService.onEvent`; the broker is optional. ADR-008. | Broker only: the default stack would need Kafka. |
| Spend control | Ledger table `llm_spend` and `AGENT_TOTAL_BUDGET_USD` in the app | Works without a LiteLLM database. ADR-009. | LiteLLM budgets and spend logs: need a gateway database. |

## Verification status

Built and run on 2027-01-01 with both routes: the mock model and Claude (`claude-sonnet-5-6`)
through `infra/litellm/config.yaml`. The `observability` profile starts and Prometheus scrapes both
app services. Later the same day, on Claude: the `streaming` profile consumed an event, the `langfuse`
profile showed model calls through Langfuse's API, and the total budget refused a request. Open items:
`../production-readiness/gap-register.md`.
