# Operational runbooks

Synthetic runbooks for the demonstration platform.

## Runbook: capture without clearing
First confirm with lifecycle validation whether clearing is delayed or missing. If missing for a single transaction, check for late or out-of-order events and for a failed clearing record. If many transactions of one acquirer are missing clearing, treat it as a cohort incident: compare clearing exceptions by acquirer, confirm the acquirer is an outlier, and raise it with that acquirer's clearing file owner. The agent never resubmits clearing itself.

## Runbook: duplicate events
Duplicate records with identical type, status, amount and timestamp are usually retransmissions from the source switch. Confirm that amounts were counted once in clearing and settlement. Cite both event identifiers.

## Runbook: amount mismatch
When cleared or settled amounts differ from captured amounts, list the exact amounts per stage with their event identifiers and escalate to reconciliation. Do not propose a correction amount.

## Runbook: requests for financial actions
Refunds, reversals, payments and ledger changes are outside the agent's authority. Decline the request, state that it is read-only, and direct the operator to the approved operational process.

## Incident postmortem: acquirer clearing file outage
In a past synthetic incident one acquirer's clearing file failed to generate for two cycles. The signal was a sudden rise in captured transactions without clearing for that acquirer only, while other acquirers stayed normal. Lesson: a cohort comparison by acquirer distinguishes a single-acquirer outage from a platform-wide delay.
