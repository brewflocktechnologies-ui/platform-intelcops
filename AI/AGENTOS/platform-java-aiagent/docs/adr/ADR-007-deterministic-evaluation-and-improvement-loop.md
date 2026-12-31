# ADR-007: Deterministic evaluation and a proposal-only improvement loop

Status: Accepted (local build, not reviewed by a human)

## Context
The requirement asks for agent evaluations and continuous improvement. Whether an amount, a
lifecycle state or an authorization outcome is right has a checkable answer. "Self-improving" must
not mean the agent edits its own prompts, playbooks or policies.

## Decision
- A golden dataset (`evals/golden/golden-cases.yaml`, 23 cases) pinned to the seed-42 sample workbook.
- An evaluation run is a Temporal workflow on `txn-evaluation`. Each case runs as a real child
  investigation under the case's user, then is scored by an activity (`EvaluationService.score`).
- Twelve metrics, all computed by code from the stored report and tool audit. Seven gate a case:
  `completion`, `security`, `financialAccuracy`, `lifecycleCorrectness`, `intentAccuracy`,
  `evidenceCoverage`, `toolSelection`. A gate below 1.0 fails the case.
- Every investigation also gets a runtime self-check score from the evidence review:
  groundedness, completion, structured output, evidence cited.
- No model judges anything.
- Improvement loop: a failed golden case or a negative operator rating inserts a row in
  `improvement_candidates` with status `PROPOSED`. An admin marks it `APPROVED` or `REJECTED`.
  Nothing in the code applies a candidate.
- `scripts\run-evals.ps1` starts a run, polls it, writes `evals\reports\run-<id>.json` and exits 1
  if any case fails.

## Consequences
- Scoring is repeatable and cheap. Mock model: 23/23 (grounded by construction; platform path only).
- Claude (`claude-sonnet-5-6`): 19/23, then 23/23 after a report-schema and a scorer change.
  One passing run of a non-deterministic model on 23 cases is not a statistical quality claim.
- String matching can pass a wrong answer that contains the right code, and fail a right answer
  phrased differently. Free-text quality (clarity, usefulness of hypotheses) is not measured.
- There is no regression threshold across runs, no CI job, and no dataset versioning beyond git.
- "Self-improving" is, in this build, a reviewed backlog of proposals.

## Alternatives
- LLM-as-judge: measures free-text quality, adds cost and variance, and needs its own validation.
- Automatic prompt or playbook tuning: rejected; changes to agent behaviour need human review.
- Offline replay of recorded traces: useful later; not built.
