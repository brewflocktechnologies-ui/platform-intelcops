# Response code dictionary

Synthetic dictionary used by the simulator.

## Approval codes
00 means approved or completed successfully.

## Decline codes
05 means do not honour: the issuer declined without a specific reason. 51 means insufficient funds. 54 means expired instrument. 61 means the amount limit was exceeded. A decline is a normal outcome, not a lifecycle exception.

## Processing failure codes
91 means the issuer or switch was inoperative; a clearing failure with 91 is usually transient and the clearing file is normally resubmitted in the next cycle. 96 means system malfunction. 94 means duplicate transmission, which usually accompanies duplicate event records.
