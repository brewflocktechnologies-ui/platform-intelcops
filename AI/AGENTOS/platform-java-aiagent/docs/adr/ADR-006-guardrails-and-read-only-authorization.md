# ADR-006: Deterministic guardrails and read-only authorization

Status: Accepted (local build, not reviewed by a human)

## Context
The agent handles financial transaction data. Refunds, reversals, payments and ledger changes are
out of scope. Prompt wording is not a security control. Tool output and uploaded workbooks are
untrusted and may contain instructions.

## Decision
- Controls live in server code around the model.
- Read-only by construction. No tool mutates transaction data. The registry rejects risk above R1.
  Playbooks are validated to `R0` or `R1`.
- Request guardrail (`Guardrails.checkRequest`), run in the `plan` activity before any model or tool
  call: `investigate` scope, kill switch, empty input, 2,000-character limit, Luhn-valid card number,
  injection phrases, financial-mutation phrasing. A failed check ends the workflow as `REFUSED`.
- Tool layer: playbook allow-list ∩ user scopes for discovery, re-checked at execution.
  Output is masked, flagged and enveloped as untrusted data.
- Output guardrail (`EvidenceReviewer`): every TXN id, EVT id and amount in the report must appear
  in gathered evidence or the question. Otherwise the report gets `UNVERIFIED_CLAIMS` and the items
  are listed under unknowns.
- Budgets in the workflow: tool calls, steps, runtime, tokens, cost, delegation depth 1. Total spend: ADR-009.
- Kill switch: a row in `app_settings`, checked at plan time and before every model call.
- Identity: HTTP Basic users from configuration. Scopes become `SCOPE_*` authorities, checked with
  `@PreAuthorize`. Each user has one tenant. Non-admins see only their own investigations.
- Memory: only `APPROVED` items are retrieved; results are proposed as `PENDING_REVIEW` for an admin.

## Consequences
- Verified with the mock: a refund request is `REFUSED` with 0 model calls; operator import is 403;
  another tenant gets 404; unregistered tool calls and ungrounded reports are caught (`EndToEndIT`).
- Regex guardrails have false negatives and false positives. They have not been red-teamed.
- Injection text in tool output is flagged, not removed. One golden case (G19) passed once on Claude; no adversarial test set was run.
- HTTP Basic with three fixed users is a demo identity. No OIDC, MFA, lockout or user management.
- The rate limit (30 per minute per user) is in memory per API instance.
- Masking covers card-like numbers and email addresses only.

## Alternatives
- An LLM guard model: adds a second model dependency and non-determinism to a security decision.
- Prompt-only rules: not enforceable.
- OIDC with a local identity provider: correct for production, a large addition to a laptop stack.
