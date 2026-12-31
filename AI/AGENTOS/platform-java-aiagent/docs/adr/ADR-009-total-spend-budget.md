# ADR-009: Total model-spend budget measured in the application

Status: Accepted (local build, not reviewed by a human)

## Context
The owner asked for a configurable budget of USD 25 and for spending on the agent to be measured.
Until then token prices defaulted to 0, so the per-investigation cost limit never triggered and
nothing added up spend across investigations and evaluation runs. LiteLLM runs without a database,
so it keeps no spend log or budget of its own.

## Decision
- Migration `V2__llm_spend.sql` adds table `llm_spend`: one row per model call with investigation id,
  model alias, prompt tokens, completion tokens and `cost_usd`.
- Cost = tokens × `LLM_INPUT_COST_PER_MTOK` / `LLM_OUTPUT_COST_PER_MTOK`. `.env.example` sets 2 and 10
  (USD per million tokens, list price of the configured model). `Guardrails.recordSpend` writes the row.
- `AGENT_TOTAL_BUDGET_USD` (default 25, 0 = no limit) is compared with the sum of the ledger.
- `Guardrails.checkRequest` refuses with `BUDGET_EXHAUSTED` right after the kill-switch check, before
  any model call. The `llmStep` activity checks again before each call and fails as non-retryable `POLICY`.
- `GET /api/v1/overview` returns a `spend` section. The dashboard Overview shows "Model spend (estimate)".
- The ledger has no foreign key and `reset-demo-data.ps1` does not clear it: spent money stays spent.

## Consequences
- Verified on 2027-01-01: with the budget at 0.50 and 0.61 spent, a request was `REFUSED` /
  `BUDGET_EXHAUSTED` with 0 model calls. The budget was put back to 25.
- Measured so far: about USD 0.68 over 31 calls. Calls made before the ledger existed are not counted.
- The per-investigation limit `AGENT_MAX_COST_USD` is now effective, because prices are no longer 0.
- The figure is an estimate. It ignores cache discounts and gateway retries. It is not an invoice.
- Calls already in flight finish, so the total can end slightly above the budget.
- From the code, an investigation stopped mid-run by the budget ends `FAILED` / `ACTIVITY_FAILED`,
  because the workflow maps only `KILL_SWITCH` to its own outcome. That path was not exercised.
- Changing the budget means editing `.env` and recreating the app containers. No automated test covers it.

## Alternatives
- LiteLLM virtual keys with budgets: enforced at the gateway and closer to real cost, but needs a
  LiteLLM database and key management.
- Reading spend from the provider's usage reports: exact, but late and outside the request path.
- A counter in memory: lost on restart and wrong with more than one replica.
