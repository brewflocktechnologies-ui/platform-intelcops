# ADR-004: PostgreSQL with pgvector as Oracle simulator, agent store and memory

Status: Accepted (local build, not reviewed by a human)

## Context
The transaction source of truth is Oracle in the target environment. The requirement forbids
needing an Oracle installation and forbids claiming PostgreSQL is Oracle-compatible. The agent also
needs its own state (requests, results, events, audit, evaluation) and a vector store for memory.

## Decision
- One PostgreSQL database (`pgvector/pgvector:1.0.0-pg19`), schema in one Flyway migration
  (`V1__init.sql`, 16 tables).
- Simulator tables: `transactions`, `transaction_events`, `related_transactions`, `lifecycle_rules`,
  `import_batches`. Data arrives from an `.xlsx` workbook (`WorkbookImporter`), validated row by row.
  A deterministic generator produces 320 sample transactions (`WorkbookGenerator`, seed 42).
- Import is idempotent: a file whose SHA-256 was already imported for the tenant returns `DUPLICATE`;
  rows are upserted by id and never cross tenants.
- All reads go through `TransactionDataPort`. `PostgresTransactionAdapter` is the only
  implementation. Tools call `TransactionService`, never SQL. Every read takes a tenant id.
- Money is `NUMERIC(18,2)` and `BigDecimal`.
- Lifecycle conclusions are computed in Java by `LifecycleEngine` from events and SLA rules
  (capture 24 h, clearing 48 h, settlement 72 h, ingestion 6 h). No model is involved.
- Memory: `memory_items.embedding vector(256)`, cosine distance (`<=>`). Embeddings are a
  feature-hashed bag of words computed in Java. Only `APPROVED` items are retrieved.

## Consequences
- One container to run and back up. Read models are JSON assembled in SQL.
- The simulator proves the port, not Oracle. No Oracle SQL, driver or data type has been tested.
  An Oracle adapter does not exist.
- Tenant isolation is a `WHERE tenant_id = ?` in application SQL. There is no row-level security.
  `transaction_id` and `event_id` are globally unique primary keys, not per tenant.
- Simulator data and agent state share one database and one database user.
- There is no vector index; search is a sequential scan. Fine for tens of items.
- Retrieval is lexical. Paraphrases that share no words will not match.
- Findings are computed per request over at most 20,000 transactions.

## Alternatives
- Oracle XE container: heavy, licence terms, and the requirement says no.
- Separate vector database: one more service for a small knowledge base.
- A real embedding model behind LiteLLM: better recall, needs a second model route and key.
