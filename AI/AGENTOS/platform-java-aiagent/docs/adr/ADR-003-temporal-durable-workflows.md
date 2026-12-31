# ADR-003: Temporal for durable investigations

Status: Accepted (local build, not reviewed by a human)

## Context
An investigation is a multi-step loop: plan, delegate, call the model, run tools, review, persist.
It can wait up to 30 minutes for human approval. A worker restart must not lose it. Each tool call
must be retried, timed out and audited on its own.

## Decision
- One investigation is one Temporal workflow, id `investigation-<uuid>` (`InvestigationWorkflowImpl`).
  Duplicate ids are rejected.
- All I/O is in activities (`InvestigationActivities`): `plan`, `runSpecialist`, `llmStep`,
  `executeTool`, `parseReport`, `emit`, `setStatus`, `complete`.
- Two activity stubs. Quick: 30 s start-to-close, 4 attempts. Model: 150 s, 3 attempts,
  failure type `POLICY` is not retried (kill switch, total budget).
- Budgets are enforced in workflow code: steps, tool calls, runtime, tokens, cost. On exhaustion the
  model gets one report-only turn; if it still gives no report, a partial report is built from
  specialist findings.
- Approval is a signal (`decide`) awaited with a 30-minute timer. Cancellation is caught and the
  final state is written in a detached scope. Stage is exposed by a query (`stage`).
- Four task queues: `txn-interactive`, `txn-background`, `txn-knowledge`, `txn-evaluation`.
- Workflow execution timeout: `AGENT_MAX_RUNTIME` × 3 plus 5 minutes, or plus 35 with approval.
- `complete` and the request insert are idempotent (`ON CONFLICT`), so retries are safe.
- Locally the engine is the Temporal dev server: one container, SQLite on a named volume.

## Consequences
- Verified (mock model): a worker restart mid-investigation completes; approval and
  cancellation work.
- The conversation, tool output and report pass through Temporal history in plain form.
  No payload codec is configured.
- Workflow code has one `Workflow.getVersion` marker (`delegation-phases`). There are no replay
  tests, so a non-deterministic change would only show up at runtime.
- The dev server is single-node with no HA, no auth and no TLS. It is not a production engine.
- Activities are at-least-once. `tool_audit` and `investigation_events` can hold duplicates after a retry.

## Alternatives
- Database status table plus `@Async`: no timers, signals or replay; restart loses in-flight work.
- A message queue with hand-written sagas: more code for the same guarantees.
- Model-framework agent loop in one HTTP request: not durable, no per-tool retry.
