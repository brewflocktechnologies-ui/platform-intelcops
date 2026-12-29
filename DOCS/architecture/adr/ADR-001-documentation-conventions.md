# ADR-001: Documentation conventions

| Field | Value |
|---|---|
| Status | Approved |
| Date | 2026-12-29 |
| Author | Engineering orchestrator (Claude Code) |
| Approver | Product owner, 2026-12-29 |
| Serves | Inception document section 14.1 (GitHub holds specs and ADRs), section 19 step 4 |
| Plane item | None yet |
| Supersedes | None |

## Context

The repository had no agreed place, name format or status lifecycle for ADRs, specifications and research. `CLAUDE.md` requires ADRs and specifications before implementation and traceability between them, so a convention is needed before the first architecture decision is recorded.

## Decision

Adopt the layout, naming, numbering, status lifecycle, traceability fields and diagram format described in [`DOCS/README.md`](../../README.md), with the templates in [`DOCS/templates/`](../../templates/).

`DOCS/README.md` is the single description of the convention. This ADR records only that the convention was chosen.

## Alternatives considered

| Alternative | Why not chosen |
|---|---|
| Keep ADRs and specifications inside each Nx project | No projects exist yet, and the first decisions span several projects. Project-local documents can be added later for project-local decisions. |
| A dedicated ADR tool or documentation site | Adds a dependency and a build step with no present need. Plain Markdown renders on GitHub. |
| Four-digit numbering | Three digits match the identifiers already used in discussion (`ADR-002`) and allow 999 records. |

## Consequences

- All documents are plain Markdown reviewed through pull requests.
- There is no automated check of links, numbering or status yet. Add one when CI exists.
- Playbooks and a decision log have no location yet. Decide when the first one is written.

## Open points

- Plane work item identifier format, to be added to the header fields once Plane conventions are agreed.
