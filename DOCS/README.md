# Platform Intelcops documentation

> **Status of this layout:** Approved in [ADR-001](architecture/adr/ADR-001-documentation-conventions.md) by the product owner on 2026-12-29.

## Layout

| Location | Contents |
|---|---|
| `product/` | Product inception baseline, approved product decisions, later product documents |
| `architecture/adr/` | Architecture decision records, one decision per file |
| `specs/` | Specifications: what will be built, with testable acceptance criteria |
| `research/` | Technical research notes that inform ADRs and specifications |
| `templates/` | Templates for ADRs, specifications and research notes |

Playbooks (inception document section 14.3) and a decision log are not created yet. Add `playbooks/` when the first playbook is written.

## Which document do I write?

| Question being answered | Document |
|---|---|
| What options exist, and what does the evidence say? | Research note |
| Which option do we choose, and why? | ADR |
| What exactly will be built, and how do we know it is done? | Specification |

A research note never decides. An ADR decides one thing. A specification does not re-argue decisions; it links to the ADRs it depends on.

## Naming and numbering

| Type | File name | Example |
|---|---|---|
| ADR | `ADR-NNN-short-title.md` | `ADR-002-system-context-and-container-architecture.md` |
| Specification | `SPEC-NNN-short-title.md` | `SPEC-001-tenant-governance.md` |
| Research note | `RES-NNN-short-title.md` | `RES-001-identity-provider-options.md` |

- Numbers are three digits, assigned in order, and never reused.
- Titles are lowercase kebab-case.
- Copy the matching file from `templates/` and keep its header fields.

## Status lifecycle

| Status | Meaning |
|---|---|
| Draft | Being written; not ready for review |
| Proposed | Ready for review; **not** a constraint yet |
| Approved | Explicitly approved by the product owner or chief architect; a binding constraint |
| Superseded | Replaced by a later document, which is named in the header |
| Rejected | Reviewed and not adopted; kept for the record |

Rules:

- Only a human approver changes a status to Approved. AI agents never self-approve.
- The header records who approved and when.
- An Approved document is not edited in substance. Write a new document that supersedes it.
- The status vocabulary of the product inception document (Approved, Baseline recommendation, Open) applies to product decisions and is kept as is.

## Traceability

Each ADR and specification header links to:

- the product requirement or approved decision it serves (for example `PD-004`, or an inception document section);
- the Plane work item, once Plane conventions are agreed;
- related ADRs and specifications;
- the affected Nx projects, once they exist.

Pull requests link back to the specification and ADRs they implement.

## Diagrams

Diagrams are written as Mermaid inside the Markdown file, so that they are versioned and reviewed with the text.

## ADR index

| ADR | Title | Status |
|---|---|---|
| [ADR-001](architecture/adr/ADR-001-documentation-conventions.md) | Documentation conventions | Approved |
| [ADR-002](architecture/adr/ADR-002-system-context-and-container-architecture.md) | System context and container architecture | Approved |

## Specification index

| Specification | Title | Status |
|---|---|---|
| [SPEC-001](specs/SPEC-001-tenant-governance.md) | Tenant governance | Draft |

## Research index

None yet.
