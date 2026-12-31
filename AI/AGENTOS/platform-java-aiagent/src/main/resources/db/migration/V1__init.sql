-- Oracle simulator + agent state. Monetary values are NUMERIC, never floating point.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE import_batches (
  batch_id              UUID PRIMARY KEY,
  tenant_id             TEXT NOT NULL,
  file_name             TEXT NOT NULL,
  file_sha256           TEXT NOT NULL,
  status                TEXT NOT NULL CHECK (status IN ('COMPLETED','DUPLICATE','REJECTED')),
  transactions_inserted INT NOT NULL DEFAULT 0,
  transactions_updated  INT NOT NULL DEFAULT 0,
  events_inserted       INT NOT NULL DEFAULT 0,
  events_updated        INT NOT NULL DEFAULT 0,
  unchanged_rows        INT NOT NULL DEFAULT 0,
  invalid_rows          INT NOT NULL DEFAULT 0,
  orphan_events         INT NOT NULL DEFAULT 0,
  errors                JSONB NOT NULL DEFAULT '[]',
  imported_by           TEXT NOT NULL,
  created_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_import_batches_tenant ON import_batches (tenant_id, created_at DESC);
CREATE INDEX idx_import_batches_sha ON import_batches (tenant_id, file_sha256);

CREATE TABLE transactions (
  transaction_id             TEXT PRIMARY KEY,
  tenant_id                  TEXT NOT NULL,
  original_transaction_id    TEXT,
  root_transaction_id        TEXT,
  correlation_id             TEXT,
  merchant_id                TEXT NOT NULL,
  merchant_name              TEXT NOT NULL,
  acquirer_id                TEXT NOT NULL,
  payment_rail               TEXT NOT NULL,
  amount                     NUMERIC(18,2) NOT NULL CHECK (amount >= 0),
  currency                   CHAR(3) NOT NULL,
  transaction_status         TEXT NOT NULL,
  created_at                 TIMESTAMPTZ NOT NULL,
  source_system              TEXT NOT NULL,
  customer_reference_masked  TEXT,
  import_batch_id            UUID REFERENCES import_batches
);
CREATE INDEX idx_txn_tenant_created ON transactions (tenant_id, created_at DESC);
CREATE INDEX idx_txn_acquirer ON transactions (tenant_id, acquirer_id);
CREATE INDEX idx_txn_merchant ON transactions (tenant_id, merchant_id);
CREATE INDEX idx_txn_correlation ON transactions (correlation_id);
CREATE INDEX idx_txn_status ON transactions (tenant_id, transaction_status);

-- No FK to transactions on purpose: the source of truth contains orphan events and the agent must see them.
CREATE TABLE transaction_events (
  event_id            TEXT PRIMARY KEY,
  tenant_id           TEXT NOT NULL,
  transaction_id      TEXT NOT NULL,
  event_type          TEXT NOT NULL,
  event_status        TEXT NOT NULL,
  event_timestamp     TIMESTAMPTZ NOT NULL,
  ingestion_timestamp TIMESTAMPTZ NOT NULL,
  amount              NUMERIC(18,2),
  currency            CHAR(3),
  response_code       TEXT,
  source_system       TEXT NOT NULL,
  correlation_id      TEXT,
  description         TEXT,
  import_batch_id     UUID REFERENCES import_batches
);
CREATE INDEX idx_evt_txn_ts ON transaction_events (transaction_id, event_timestamp);
CREATE INDEX idx_evt_type_ts ON transaction_events (tenant_id, event_type, event_timestamp);
CREATE INDEX idx_evt_correlation ON transaction_events (correlation_id);

CREATE TABLE related_transactions (
  transaction_id         TEXT NOT NULL,
  related_transaction_id TEXT NOT NULL,
  relation_type          TEXT NOT NULL CHECK (relation_type IN ('ORIGINAL','ROOT','CORRELATION')),
  PRIMARY KEY (transaction_id, related_transaction_id, relation_type)
);
CREATE INDEX idx_related_reverse ON related_transactions (related_transaction_id);

CREATE TABLE lifecycle_rules (
  rule_id     TEXT PRIMARY KEY,
  from_stage  TEXT NOT NULL,
  to_stage    TEXT NOT NULL,
  sla_hours   INT NOT NULL CHECK (sla_hours > 0),
  severity    TEXT NOT NULL,
  version     INT NOT NULL DEFAULT 1,
  enabled     BOOLEAN NOT NULL DEFAULT TRUE,
  description TEXT NOT NULL
);
INSERT INTO lifecycle_rules (rule_id, from_stage, to_stage, sla_hours, severity, description) VALUES
 ('LR-CAPTURE',    'AUTHORIZATION', 'CAPTURE',    24, 'MEDIUM', 'An approved authorization must be captured within 24h'),
 ('LR-CLEARING',   'CAPTURE',       'CLEARING',   48, 'HIGH',   'A successful capture must clear within 48h'),
 ('LR-SETTLEMENT', 'CLEARING',      'SETTLEMENT', 72, 'HIGH',   'A cleared transaction must settle within 72h'),
 ('LR-INGESTION',  'EVENT',         'INGESTION',   6, 'LOW',    'An event must be ingested within 6h of occurring');

CREATE TABLE investigation_requests (
  investigation_id UUID PRIMARY KEY,
  tenant_id        TEXT NOT NULL,
  user_id          TEXT NOT NULL,
  session_id       TEXT NOT NULL,
  mode             TEXT NOT NULL CHECK (mode IN ('USER','PROACTIVE','EVAL')),
  question         TEXT NOT NULL,
  transaction_refs JSONB NOT NULL DEFAULT '[]',
  idempotency_key  TEXT NOT NULL,
  workflow_id      TEXT NOT NULL,
  task_queue       TEXT NOT NULL,
  status           TEXT NOT NULL,
  playbook_id      TEXT,
  playbook_version TEXT,
  playbook_reason  TEXT,
  trace_id         TEXT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  started_at       TIMESTAMPTZ,
  completed_at     TIMESTAMPTZ,
  UNIQUE (tenant_id, idempotency_key)
);
CREATE INDEX idx_inv_tenant_created ON investigation_requests (tenant_id, created_at DESC);

CREATE TABLE investigation_results (
  investigation_id  UUID PRIMARY KEY REFERENCES investigation_requests,
  outcome           TEXT NOT NULL,
  report            JSONB NOT NULL,
  tool_calls        INT NOT NULL DEFAULT 0,
  llm_calls         INT NOT NULL DEFAULT 0,
  prompt_tokens     INT NOT NULL DEFAULT 0,
  completion_tokens INT NOT NULL DEFAULT 0,
  cost_usd          NUMERIC(12,6) NOT NULL DEFAULT 0,
  model_alias       TEXT,
  model_version     TEXT,
  prompt_version    TEXT,
  eval_score        NUMERIC(5,4),
  eval_detail       JSONB,
  feedback_rating   INT CHECK (feedback_rating IN (-1, 1)),
  feedback_comment  TEXT,
  feedback_by       TEXT,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Progress log: workers append, the API tails it for SSE. seq doubles as the SSE event id for reconnect.
CREATE TABLE investigation_events (
  seq              BIGSERIAL PRIMARY KEY,
  investigation_id UUID NOT NULL REFERENCES investigation_requests,
  type             TEXT NOT NULL,
  payload          JSONB NOT NULL DEFAULT '{}',
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_inv_events ON investigation_events (investigation_id, seq);

CREATE TABLE tool_audit (
  id               BIGSERIAL PRIMARY KEY,
  investigation_id UUID,
  tenant_id        TEXT NOT NULL,
  user_id          TEXT NOT NULL,
  tool_id          TEXT NOT NULL,
  tool_version     TEXT,
  source           TEXT NOT NULL,
  arguments        JSONB,
  outcome          TEXT NOT NULL,
  detail           TEXT,
  result_bytes     INT,
  duration_ms      BIGINT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_tool_audit_inv ON tool_audit (investigation_id);

CREATE TABLE session_messages (
  id         BIGSERIAL PRIMARY KEY,
  tenant_id  TEXT NOT NULL,
  user_id    TEXT NOT NULL,
  session_id TEXT NOT NULL,
  role       TEXT NOT NULL,
  content    TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_session_messages ON session_messages (tenant_id, user_id, session_id, id);

CREATE TABLE memory_items (
  id             UUID PRIMARY KEY,
  tenant_id      TEXT NOT NULL,
  memory_type    TEXT NOT NULL CHECK (memory_type IN ('SEMANTIC','EPISODIC')),
  title          TEXT NOT NULL,
  content        TEXT NOT NULL,
  source         TEXT NOT NULL,
  source_ref     TEXT NOT NULL,
  classification TEXT NOT NULL DEFAULT 'INTERNAL',
  required_scope TEXT NOT NULL DEFAULT 'knowledge:read',
  status         TEXT NOT NULL CHECK (status IN ('APPROVED','PENDING_REVIEW','REJECTED','DELETED')),
  reviewed_by    TEXT,
  embedding      vector(256) NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, source, source_ref)
);

CREATE TABLE eval_runs (
  run_id       UUID PRIMARY KEY,
  tenant_id    TEXT NOT NULL,
  status       TEXT NOT NULL,
  model_alias  TEXT,
  total        INT NOT NULL DEFAULT 0,
  passed       INT NOT NULL DEFAULT 0,
  scores       JSONB NOT NULL DEFAULT '{}',
  started_by   TEXT NOT NULL,
  started_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  completed_at TIMESTAMPTZ
);
CREATE TABLE eval_results (
  run_id           UUID NOT NULL REFERENCES eval_runs,
  case_id          TEXT NOT NULL,
  investigation_id UUID,
  passed           BOOLEAN NOT NULL,
  score            NUMERIC(5,4) NOT NULL,
  scores           JSONB NOT NULL,
  failures         JSONB NOT NULL DEFAULT '[]',
  latency_ms       BIGINT,
  tool_calls       INT,
  cost_usd         NUMERIC(12,6),
  PRIMARY KEY (run_id, case_id)
);

CREATE TABLE improvement_candidates (
  id          UUID PRIMARY KEY,
  tenant_id   TEXT NOT NULL,
  source      TEXT NOT NULL,
  source_ref  TEXT NOT NULL,
  category    TEXT NOT NULL,
  description TEXT NOT NULL,
  proposal    TEXT NOT NULL,
  status      TEXT NOT NULL DEFAULT 'PROPOSED' CHECK (status IN ('PROPOSED','APPROVED','REJECTED')),
  reviewed_by TEXT,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (source, source_ref, category)
);

CREATE TABLE proactive_signals (
  signal_key       TEXT PRIMARY KEY,
  tenant_id        TEXT NOT NULL,
  signal_type      TEXT NOT NULL,
  cohort           JSONB NOT NULL,
  investigation_id UUID,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE app_settings (
  key        TEXT PRIMARY KEY,
  value      TEXT NOT NULL,
  updated_by TEXT,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO app_settings (key, value) VALUES ('kill_switch', 'false');
