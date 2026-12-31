-- One row per model call: the spend ledger behind the total budget (AGENT_TOTAL_BUDGET_USD).
-- Deliberately has no foreign key and is not cleared by reset-demo-data: money already spent stays spent.
CREATE TABLE llm_spend (
  id                BIGSERIAL PRIMARY KEY,
  occurred_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  investigation_id  UUID,
  model             TEXT NOT NULL,
  prompt_tokens     INT NOT NULL,
  completion_tokens INT NOT NULL,
  cost_usd          NUMERIC(12,6) NOT NULL
);
