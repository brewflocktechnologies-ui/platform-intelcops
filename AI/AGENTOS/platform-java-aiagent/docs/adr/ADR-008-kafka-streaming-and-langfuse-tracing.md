# ADR-008: Kafka streaming and Langfuse tracing as optional profiles

Status: Accepted (local build, not reviewed by a human)

## Context
The requirement names a future Kafka consumer for proactive investigations and Langfuse for LLM
observability. The first pass had neither: events came in over HTTP and traces went to a collector
that only logged them. The owner asked for both. The default stack should stay small, and
investigation prompts contain financial data.

## Decision
- Both are Compose profiles, off by default. `scripts\start-local.ps1` adds them from `.env`.
- `streaming`: one `apache/kafka:4.2.0` node in KRaft mode. With `STREAMING_ENABLED=true` the worker's
  `StreamConsumer` reads topic `txn.exception-events` (JSON `tenantId`, `eventType`, `acquirerId`)
  and calls `ProactiveService.onEvent`. Detection and per-cohort-per-day de-duplication stay there.
- Malformed messages are logged and skipped. Database or Temporal failures propagate and are retried.
- `langfuse`: Langfuse 4.108.0 (web, worker) with `postgres:17`, ClickHouse, `redis:7` and MinIO.
  Headless init creates organisation and project `txn-agent`, API keys and the first user from `.env`.
- The app does not know Langfuse. `OTEL_COLLECTOR_CONFIG=otel-collector.langfuse.yaml` makes the
  collector forward traces to `/api/public/otel` with the project keys, dropping HTTP and security spans.
- Prompt and completion text are not exported. Langfuse telemetry is disabled.

## Consequences
- Verified on 2027-01-01 against Claude: a `CAPTURE_DELAY` event started a background investigation
  and a below-threshold event was `IGNORED`; Langfuse's API returned GENERATION observations named
  `chat txn-agent`, one per model call.
- Kafka is plaintext with no authentication or ACLs. `tenantId` is trusted from the message.
  No dead-letter topic, one partition, no schema registry, no automated consumer test.
- Langfuse shows metadata and timing only. Each model call is its own small trace under an
  `investigation.llm` span, not one trace per investigation. No scores, datasets or prompt management.
- The Langfuse UI was not opened in a browser. The MinIO image is not pinned (no version tags published).
- Seven more containers and ten more secret values in `.env` when both profiles are on.

## Alternatives
- Keep HTTP-only events: no broker to run, but does not show the streaming path that was asked for.
- Langfuse SDK in the Java app: richer traces, but couples the app to Langfuse and to its keys.
- Export prompts and completions: more useful traces; rejected while the data is financial.
- A managed broker or Langfuse Cloud: less to run, but data leaves the machine.
