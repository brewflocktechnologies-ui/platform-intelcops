# SPEC-NNN: Title

| Field | Value |
|---|---|
| Status | Draft / Proposed / Approved / Superseded by SPEC-NNN / Rejected |
| Date | YYYY-MM-DD |
| Author | |
| Approver | Pending: name or role. When approved: name and date |
| Serves | Product decision IDs (PD-NNN), inception document sections, Epic |
| Plane item | |
| Depends on | ADRs and specifications that must be Approved first |
| Affected Nx projects | |

## Problem and outcome

Who has the problem, what the problem is, and what is true when it is solved.

## Scope

What this specification covers.

## Non-goals

What it deliberately does not cover, and where that is handled instead.

## Terms

Only terms a reader could misread. Use each term with one meaning throughout.

## Requirements

Number every requirement so that tests and pull requests can refer to it.

### Functional

| ID | Requirement |
|---|---|
| FR-1 | |

### Non-functional

| ID | Requirement | Measure |
|---|---|---|
| NFR-1 | | |

## Business rules and invariants

Rules that must hold whatever the configuration or feature-flag state. Name the component that enforces each one.

## Behaviour

Main flows, alternative flows, and failure flows. Include state diagrams or sequence diagrams (Mermaid) where they are clearer than prose.

## Data

Entities, ownership, tenant scoping, retention and classification. For database changes, state the migration approach.

## Interfaces and contracts

Synchronous APIs and asynchronous events this work adds or changes: owner, consumers, versioning and compatibility.

## Security, privacy and tenant isolation

Authentication, authorization, tenant context, audit events, personal data handled, abuse cases, and external AI data policy (PD-004) effects.

## Observability

Traces, metrics, logs and audit records required. What must never be logged.

## Edge cases

Concurrency, duplicates, retries, partial failure, ordering, limits.

## Acceptance criteria

Each criterion is testable and names the requirement it covers.

| ID | Covers | Given / When / Then |
|---|---|---|
| AC-1 | FR-1 | |

## Test approach

Test levels required. Tenant-isolation and authorization tests where applicable.

## Risks and open questions

| ID | Risk or question | Owner | Needed before |
|---|---|---|---|

## Definition of Ready check

- [ ] Problem and outcome are clear.
- [ ] Scope and non-goals are stated.
- [ ] Acceptance criteria are testable.
- [ ] Architecture contracts and dependencies are identified.
- [ ] Target Nx project and ownership are known.
- [ ] Risks and security implications are understood.
- [ ] This specification is Approved.
