# Transaction lifecycle and SLA reference

Synthetic reference documentation for the demonstration platform. Not a real scheme specification.

## Lifecycle stages
A card or account payment moves through four stages. AUTHORIZATION: the issuer approves or declines the request. CAPTURE: the merchant confirms the amount to collect, fully, partially or in several captures. CLEARING: the acquirer submits the captured amount to the scheme for exchange. SETTLEMENT: funds move between issuer, scheme and acquirer. A declined authorization ends the lifecycle; no later stage is expected.

## Missing versus delayed
A stage that has not arrived is DELAYED (reported as PENDING) while the elapsed time since the previous stage is within its SLA, and MISSING once the SLA is breached. Delayed needs no action yet. Missing is an exception that must be investigated with the owning acquirer or processor. Never describe a stage as missing when it is still within SLA.

## SLA definitions
Capture is expected within 24 hours of an approved authorization (rule LR-CAPTURE). Clearing is expected within 48 hours of a successful capture (rule LR-CLEARING). Settlement is expected within 72 hours of successful clearing (rule LR-SETTLEMENT). An event should be ingested within 6 hours of occurring (rule LR-INGESTION); later ingestion is a late event and may explain an apparently missing stage.

## Partial and multiple capture
A capture lower than the authorized amount is a partial capture and is normal for split shipments. Several captures against one authorization are normal when their total does not exceed the authorized amount. A captured total above the authorized amount is an over-capture and is a high-severity exception.

## Reversal and refund
A reversal cancels an authorization before capture; no capture, clearing or settlement is expected afterwards. A refund returns captured funds and is recorded both as a REFUND event on the original transaction and as a separate refund transaction that references the original through original_transaction_id. A refund larger than the captured amount is a high-severity exception.
